#include "pb_panorama.h"
#include "pb_png_tiles.h"
#include <opencv2/calib3d.hpp>
#include <opencv2/features2d.hpp>
#include <opencv2/stitching/detail/blenders.hpp>
#include <opencv2/stitching/detail/exposure_compensate.hpp>
#include <opencv2/stitching/detail/seam_finders.hpp>
#include <opencv2/stitching/detail/warpers.hpp>
#include <numeric>

namespace pbstitch::detail {
namespace {
using namespace cv;
struct Features {
    std::vector<KeyPoint> keys;
    Mat desc;
};
struct LinkData {
    int i, j;
    std::vector<Point2d> a,b;
    double weight;
};
void poll(const CancelFn& cancel) {
    if (cancel && cancel()) throw std::runtime_error(kErrCancelled);
}
double median(std::vector<double> a) {
    auto m=a.begin()+a.size()/2;
    std::nth_element(a.begin(),m,a.end());
    return *m;
}
Mat smallImage(const FrameSource& src, int i, Size size, const CancelFn& cancel) {
    auto dim=src.dimensions(i);
    Mat out(size,CV_8UC3);
    for (int y=0;y<size.height;y+=64) {
        poll(cancel);
        int end=std::min(size.height,y+64);
        int top=cvRound(double(y)*dim.height/size.height);
        int bottom=cvRound(double(end)*dim.height/size.height);
        auto band=src.region(i,{0,top,dim.width,bottom-top});
        Mat small;
        resize(Mat(band.height,band.width,CV_8UC4,band.argb.data()),small,
               Size(size.width,end-y),0,0,INTER_AREA);
        cvtColor(small,out.rowRange(y,end),COLOR_BGRA2BGR);
    }
    return out;
}
Features detect(const Mat& im) {
    Mat gray;
    cvtColor(im,gray,COLOR_BGR2GRAY);
    Features ft;
    SIFT::create(6500,3,.012)->detectAndCompute(gray,noArray(),ft.keys,ft.desc);
    for(int k=0;k<ft.desc.rows;k++) {
        auto row=ft.desc.row(k);
        normalize(row,row,1,0,NORM_L1);
        sqrt(row,row);
    }
    return ft;
}
LinkData match(const Features& a,const Features& b,int i,int j,Size size) {
    LinkData link{i,j,{},{},0};
    if (a.desc.rows<12 || b.desc.rows<12) return link;
    std::vector<std::vector<DMatch>> candidates;
    BFMatcher(NORM_L2).knnMatch(a.desc,b.desc,candidates,2);
    std::vector<Point2f> p,q;
    for(auto& pair:candidates) if(pair.size()==2 && pair[0].distance<.73*pair[1].distance) {
        p.push_back(a.keys[pair[0].queryIdx].pt);
        q.push_back(b.keys[pair[0].trainIdx].pt);
    }
    if(p.size()<12) return link;
    Mat mask;
    double edge=std::max(size.width,size.height);
    auto model=estimateAffinePartial2D(p,q,mask,RANSAC,.027*edge);
    if(model.empty() || countNonZero(mask)<std::max(12,int(.25*p.size()))) return link;
    Point2d center(size.width*.5,size.height*.5);
    std::vector<double> shift;
    for(int k=0;k<mask.rows;k++) if(mask.at<uchar>(k)) {
        link.a.push_back(Point2d(p[k])-center);
        link.b.push_back(Point2d(q[k])-center);
        shift.push_back(norm(p[k]-q[k]));
    }
    link.weight=median(shift)/edge+2./std::sqrt(link.a.size());
    return link;
}
Mat rotation(const LinkData& l,double f,double edge,double& cost) {
    Mat R=Mat::eye(3,3,CV_64F);
    std::vector<double> err(l.a.size(),0);
    for(double t:{.025,.017,.011,.007,.005,.004,.004}) {
        Matx33d cov=Matx33d::zeros();
        for(size_t k=0;k<err.size();k++) {
            Vec3d a(l.a[k].x,l.a[k].y,f),b(l.b[k].x,l.b[k].y,f);
            double v=err[k]/(t*edge);
            cov+=b*a.t()*(1./(norm(a)*norm(b)*(1+v*v)));
        }
        SVD s{Mat(cov)};
        R=s.u*s.vt;
        if(determinant(R)<0) { s.u.col(2)*=-1; R=s.u*s.vt; }
        Matx33d m=R;
        for(size_t k=0;k<err.size();k++) {
            Vec3d a(l.a[k].x,l.a[k].y,f),b(l.b[k].x,l.b[k].y,f);
            err[k]=f*norm(m*(a/norm(a))-b/norm(b));
        }
    }
    cost=median(err);
    return R;
}
struct View {
    Mat R, seam, gain;
    Rect area;
    Point low;
};
void sample(const FrameSource& src,int index,const View& v,Rect box,double f,double scale,
            Mat& image,Mat& valid,Mat& use) {
    auto d=src.dimensions(index);
    Mat transposed=v.R.t(); Matx33f inv=transposed;
    Mat mx(box.size(),CV_32F,Scalar(-1)),my=mx.clone(),sx=mx.clone(),sy=mx.clone();
    int x0=d.width,y0=d.height,x1=-1,y1=-1;
    valid=Mat::zeros(box.size(),CV_8U);
    for(int x=0;x<box.width;x++) {
        double angle=(box.x+x)/f;
        Vec3f base=inv*Vec3f(std::sin(angle),0,std::cos(angle));
        Vec3f dy=inv*Vec3f(0,1./f,0);
        for(int y=0;y<box.height;y++) {
            auto p=base+dy*float(box.y+y);
            if(p[2]<=0) continue;
            float u=f*p[0]/p[2]+d.width*.5, w=f*p[1]/p[2]+d.height*.5;
            if(u<-.5f || w<-.5f || u>=d.width-.5f || w>=d.height-.5f) continue;
            mx.at<float>(y,x)=u; my.at<float>(y,x)=w;
            sx.at<float>(y,x)=(box.x+x)*scale-v.low.x;
            sy.at<float>(y,x)=(box.y+y)*scale-v.low.y;
            valid.at<uchar>(y,x)=255;
            x0=std::min(x0,int(u)); y0=std::min(y0,int(w));
            x1=std::max(x1,int(u)); y1=std::max(y1,int(w));
        }
    }
    if(x1<0) return;
    int width=std::min(d.width,x1+2)-x0,height=std::min(d.height,y1+2)-y0;
    if(int64_t(width)*height>32000000) throw std::runtime_error(kErrBudgetExceeded);
    auto data=src.region(index,{x0,y0,width,height});
    Mat bgra, gain;
    remap(Mat(height,width,CV_8UC4,data.argb.data()),bgra,mx-x0,my-y0,INTER_LINEAR,BORDER_REPLICATE);
    cvtColor(bgra,image,COLOR_BGRA2BGR);
    remap(v.seam,use,sx,sy,INTER_NEAREST,BORDER_REPLICATE);
    bitwise_and(use,valid,use);
    remap(v.gain,gain,sx,sy,INTER_LINEAR,BORDER_REPLICATE);
    for(int y=0;y<image.rows;y++) {
        auto line=image.ptr<Vec3b>(y);
        for(int x=0;x<image.cols;x++) line[x]*=gain.at<float>(y,x);
    }
}
}

StitchResult panorama(const FrameSource& src,const StitchConfig& cfg,const std::string& path,
                      const ProgressFn& progress,const CancelFn& cancel) {
    int n=int(src.count());
    auto d=src.dimensions(0);
    int edge=std::max(d.width,d.height);
    double factor=std::min(1.,double(cfg.workingLongEdge)/edge);
    Size sz(cvRound(d.width*factor),cvRound(d.height*factor));
    if(n<2 || n>8 || std::min(sz.width,sz.height)<32) throw std::runtime_error(kErrFrameInvalid);
    std::vector<Features> features;
    std::vector<Mat> thumbs;
    for(int i=0;i<n;i++) {
        auto dim=src.dimensions(i);
        if(dim.width!=d.width || dim.height!=d.height) throw std::runtime_error(kErrFrameInvalid);
        thumbs.push_back(smallImage(src,i,sz,cancel));
        features.push_back(detect(thumbs.back()));
    }
    std::vector<LinkData> links;
    for(int i=0;i<n;i++) for(int j=i+1;j<n;j++) {
        poll(cancel);
        auto l=match(features[i],features[j],i,j,sz);
        if(l.weight>0) links.push_back(std::move(l));
    }
    features.clear();
    std::sort(links.begin(),links.end(),[](auto& a,auto& b){return a.weight<b.weight;});
    std::vector<int> group(n);
    std::iota(group.begin(),group.end(),0);
    std::vector<LinkData> tree;
    for(auto& l:links) if(group[l.i]!=group[l.j]) {
        int from=group[l.i],to=group[l.j];
        std::replace(group.begin(),group.end(),from,to);
        tree.push_back(std::move(l));
    }
    if(int(tree.size())!=n-1) throw std::runtime_error(kErrAlignFewMatches);
    double best=1e20,f=0;
    for(int k=0;k<24;k++){
        double candidate=edge*(.65+.02*k);
        double total=.004*std::abs(candidate-.82*edge)*factor;
        for(auto& l:tree) {
            double error; rotation(l,candidate*factor,edge*factor,error);total+=error;
        }
        if(total<best){best=total;f=candidate;}
    }
    StitchResult result;
    auto& diag=result.diagnostics;
    diag.workingWidth=sz.width;diag.workingHeight=sz.height;
    std::vector<Mat> rotations(n);
    rotations[0]=Mat::eye(3,3,CV_64F);
    for(int step=1;step<n;step++) for(auto& l:tree) {
        if(rotations[l.i].empty()==rotations[l.j].empty()) continue;
        double error;
        Mat r=rotation(l,f*factor,edge*factor,error);
        if(error>.03*edge*factor) throw std::runtime_error(kErrAlignLowInliers);
        if(rotations[l.i].empty()) rotations[l.i]=rotations[l.j]*r;
        else rotations[l.j]=rotations[l.i]*r.t();
        AlignStats stats{};stats.inliers=stats.matches=int(l.a.size());stats.trusted=true;
        diag.pairs.push_back(stats);
    }
    int center=0;
    auto distance=[&](int k){
        double total=0;for(auto& r:rotations)total+=norm(r-rotations[k]);return total;
    };
    for(int i=1;i<n;i++)if(distance(i)<distance(center))center=i;
    Mat origin=rotations[center].t();
    std::vector<View> views(n);
    Mat K=(Mat_<float>(3,3)<<f,0,d.width*.5,0,f,d.height*.5,0,0,1);
    cv::detail::CylindricalWarper full(f);
    double sc=std::min(factor,900./edge);
    cv::detail::CylindricalWarper small(f*sc);
    Mat ksmall=K*sc;ksmall.at<float>(2,2)=1;
    Rect canvas;
    std::vector<Point> corners;
    std::vector<UMat> images(n),masks(n);
    for(int i=0;i<n;i++){
        poll(cancel);
        auto& v=views[i];
        Mat rel=origin*rotations[i]; rel.convertTo(v.R,CV_32F);
        v.area=full.warpRoi({d.width,d.height},K,v.R);
        canvas|=v.area;
        Mat pic;resize(thumbs[i],pic,Size(cvRound(d.width*sc),cvRound(d.height*sc)),0,0,INTER_AREA);
        v.low=small.warp(pic,ksmall,v.R,INTER_LINEAR,BORDER_REFLECT,images[i]);
        small.warp(Mat(pic.size(),CV_8U,Scalar(255)),ksmall,v.R,INTER_NEAREST,BORDER_CONSTANT,masks[i]);
        corners.push_back(v.low);
    }
    thumbs.clear();
    if(canvas.width>65535 || canvas.height>65535 || int64_t(canvas.width)*canvas.height>cfg.maxOutputPixels)
        throw std::runtime_error(kErrBudgetExceeded);
    cv::detail::BlocksGainCompensator comp(64,64);
    static_cast<cv::detail::ExposureCompensator&>(comp).feed(corners,images,masks);
    std::vector<Mat> gains;
    comp.getMatGains(gains);
    for(int i=0;i<n;i++){
        comp.apply(i,corners[i],images[i],masks[i]);
        images[i].convertTo(images[i],CV_32F);
        resize(gains[i],views[i].gain,images[i].size(),0,0,INTER_LINEAR);
        views[i].gain.convertTo(views[i].gain,CV_32F);
    }
    cv::detail::GraphCutSeamFinder finder("COST_COLOR_GRAD");
    finder.find(images,corners,masks);
    for(int i=0;i<n;i++){
        int radius=std::max(1,cvRound(cfg.featherMinPx*sc));
        dilate(masks[i],views[i].seam,Mat(),Point(-1,-1),radius);
    }
    images.clear();
    diag.canvas={canvas.width,canvas.height,double(-canvas.x),double(-canvas.y),true,-1};
    for(auto& v:views){
        Point2f c(d.width*.5f,d.height*.5f),p=full.warpPoint(c,K,v.R);
        auto dx=full.warpPoint(c+Point2f(1,0),K,v.R)-p,dy=full.warpPoint(c+Point2f(0,1),K,v.R)-p;
        diag.transforms.push_back({dx.x,dy.x,p.x-c.x*dx.x-c.y*dy.x,dx.y,dy.y,p.y-c.x*dx.y-c.y*dy.y});
    }
    PngTileWriter writer(path,canvas.width,canvas.height);
    constexpr int tile=768,pad=128;
    for(int y=0;y<canvas.height;y+=tile) for(int x=0;x<canvas.width;x+=tile) {
        poll(cancel);
        Rect inner(canvas.x+x,canvas.y+y,std::min(tile,canvas.width-x),std::min(tile,canvas.height-y));
        Rect box=canvas&Rect(inner.x-pad,inner.y-pad,inner.width+2*pad,inner.height+2*pad);
        cv::detail::MultiBandBlender blender(0,6);
        blender.prepare(Rect(0,0,box.width,box.height));
        Mat fallback=Mat::zeros(box.size(),CV_8UC3), coverage=Mat::zeros(box.size(),CV_8U);
        for(int i=0;i<n;i++){
            if((box&views[i].area).empty())continue;
            Mat image,valid,use;
            sample(src,i,views[i],box,f,sc,image,valid,use);
            if(image.empty())continue;
            image.copyTo(fallback,valid);
            bitwise_or(coverage,valid,coverage);
            if(countNonZero(use)) blender.feed(image,use,Point());
        }
        Mat blend,mask;
        blender.blend(blend,mask);
        blend.convertTo(blend,CV_8U);
        blend.copyTo(fallback,mask&coverage);
        Mat pixels;
        cvtColor(fallback(Rect(inner.tl()-box.tl(),inner.size())),pixels,COLOR_BGR2BGRA);
        writer.write({x,y,inner.width,inner.height,inner.width,pixels.ptr<uint32_t>()},cancel);
        if(progress) progress("blend",(double(y)*canvas.width+double(x)*inner.height)/(double(canvas.width)*canvas.height));
    }
    writer.finish(progress,cancel);
    return result;
}
}
