#include "gpu_pipeline.h"
#include "gpu_resources.h"
#include <algorithm>
#include <cmath>
#include <stdexcept>
#include <limits>

namespace pb::gpu {
std::vector<RenderStep> renderSteps(const std::vector<int>& faceEffects, int lutCount,
    bool warp, bool viewport, bool sharpen) {
    if (lutCount < 0) throw std::invalid_argument("Invalid LUT count");
    std::vector<RenderStep> steps{{RenderStage::Source, -1}};
    constexpr RenderStage portraitStages[] = {
        RenderStage::Skin, RenderStage::Blemish, RenderStage::Wrinkle, RenderStage::Details
    };
    for (size_t face = 0; face < faceEffects.size(); ++face) {
        if (faceEffects[face] < 0 || faceEffects[face] > 15)
            throw std::invalid_argument("Invalid portrait stage flags");
        for (int bit = 0; bit < 4; ++bit) {
            if (faceEffects[face] & (1 << bit))
                steps.push_back({portraitStages[bit], static_cast<int>(face)});
        }
    }
    steps.push_back({RenderStage::Tone, -1});
    if (!warp && sharpen) steps.push_back({RenderStage::Sharpen, -1});
    if (warp) steps.push_back({RenderStage::Warp, -1});
    for (int lut = 0; lut < lutCount; ++lut) steps.push_back({RenderStage::Lut, lut});
    if (warp && sharpen) steps.push_back({RenderStage::Sharpen, -1});
    if (viewport) steps.push_back({RenderStage::Viewport, -1});
    return steps;
}
PassValues& PassValues::integer(const std::string& name,int v) {
    names.push_back(name); types.push_back(0); counts.push_back(1); integers.push_back(v); return *this;
}
PassValues& PassValues::ivec2(const std::string& name,int x,int y) {
    names.push_back(name); types.push_back(1); counts.push_back(1); integers.insert(integers.end(),{x,y}); return *this;
}
PassValues& PassValues::scalar(const std::string& name,float v) {
    names.push_back(name); types.push_back(2); counts.push_back(1); floats.push_back(v); return *this;
}
PassValues& PassValues::vec3(const std::string& name,float x,float y,float z) {
    names.push_back(name); types.push_back(4); counts.push_back(1); floats.insert(floats.end(),{x,y,z}); return *this;
}
PassValues& PassValues::array(const std::string& name,const std::vector<float>& values) {
    names.push_back(name); types.push_back(7); counts.push_back(static_cast<int>(values.size()));
    floats.insert(floats.end(),values.begin(),values.end()); return *this;
}
PassValues& PassValues::vector(const std::string& name,const std::vector<float>& values) {
    if (values.size()<2 || values.size()>4) throw std::invalid_argument("Invalid uniform vector");
    names.push_back(name); types.push_back(static_cast<int>(values.size())+1); counts.push_back(1);
    floats.insert(floats.end(),values.begin(),values.end()); return *this;
}
PassValues& PassValues::array4(const std::string& name,const std::vector<float>& values) {
    if (values.empty() || values.size()%4) throw std::invalid_argument("Invalid uniform vec4 array");
    names.push_back(name); types.push_back(8); counts.push_back(static_cast<int>(values.size()/4));
    floats.insert(floats.end(),values.begin(),values.end()); return *this;
}
namespace {
constexpr int SATURATION=7,VIBRANCE=8,MONOCHROME=10,HIGHLIGHTS=11,SHADOWS=12,DEHAZE=14,
    CLARITY=15,VIGNETTE=16,DENOISE=17,LIGHT_LIFT=18;
class Scope {
    StageRuntime& runtime_;
    std::vector<Image> images_;
    std::vector<uint32_t> data_;
    int64_t keep_=0;
public:
    explicit Scope(StageRuntime& runtime):runtime_(runtime) { images_.reserve(48); data_.reserve(4); }
    ~Scope() {
        for (const auto& image:images_) if (image.id!=keep_) { try { runtime_.release(image); } catch (...) {} }
        for (auto texture:data_) { try { runtime_.deleteData(texture); } catch (...) {} }
    }
    Image acquire(int w,int h,ImageFormat format,const std::string& label) {
        runtime_.checkpoint();
        const auto image=runtime_.acquire(w,h,format,label); images_.push_back(image); return image;
    }
    uint32_t data(int w,int h,const std::vector<float>& rgba) {
        runtime_.checkpoint(); const auto texture=runtime_.dataTexture(w,h,rgba); data_.push_back(texture); return texture;
    }
    void track(const Image& image) { images_.push_back(image); }
    Image keep(const Image& result) { keep_=result.id; return result; }
};
Image guidedGain(StageRuntime& r,const Image& luma,int radius,float eps,const std::string& shader,const PassValues& values) {
    Scope scope(r); const int w=luma.width,h=luma.height;
    const auto input=scope.acquire(w,h,RG16F,"tone_gf_input"), horizontal=scope.acquire(w,h,RG16F,"tone_gf_h"),
        vertical=scope.acquire(w,h,RG16F,"tone_gf_v"), ab=scope.acquire(w,h,RG16F,"tone_gf_ab"),
        abH=scope.acquire(w,h,RG16F,"tone_gf_abh"),abV=scope.acquire(w,h,RG16F,"tone_gf_abv");
    r.pass("tone_gf_input",input,{{"uY",luma.texture}});
    r.pass("tone_box2",horizontal,{{"source",input.texture}},PassValues().integer("uDir",0).integer("uRadius",radius));
    r.pass("tone_box2",vertical,{{"source",horizontal.texture}},PassValues().integer("uDir",1).integer("uRadius",radius));
    r.pass("tone_gf_ab",ab,{{"uMeans",vertical.texture}},PassValues().scalar("uEps",eps));
    r.pass("tone_box2",abH,{{"source",ab.texture}},PassValues().integer("uDir",0).integer("uRadius",radius));
    r.pass("tone_box2",abV,{{"source",abH.texture}},PassValues().integer("uDir",1).integer("uRadius",radius));
    const auto gain=scope.acquire(w,h,R16F,"tone_gain");
    r.pass(shader,gain,{{"uAB",abV.texture},{"uY",luma.texture}},values);
    return scope.keep(gain);
}
struct Dehaze { Image plane; DehazePlan plan; };
std::optional<Dehaze> prepareDehaze(StageRuntime& r,const Image& source,double amount,bool floatSmall) {
    Scope scope(r); const int w=std::max(1,source.width/4),h=std::max(1,source.height/4);
    const auto small=scope.acquire(w,h,floatSmall?RGBA32F:RGBA16F,"tone_dehaze_small"),
        tx=scope.acquire(w,h,R16F,"tone_dehaze_tx"),tmp=scope.acquire(w,h,R16F,"tone_dehaze_tmp"),
        plane=scope.acquire(w,h,R16F,"tone_dehaze_t");
    r.pass("tone_dehaze_small",small,{{"source",source.texture}},PassValues().ivec2("uSmallSize",w,h));
    const auto plan=r.dehaze(small,amount/100.);
    if (!plan) return std::nullopt;
    r.pass("tone_dehaze_tx",tx,{{"uSmall",small.texture}},PassValues().vec3("uA",plan->aR,plan->aG,plan->aB).scalar("uOmega",plan->omega));
    const int radius=std::max(2,std::min(w,h)/60);
    r.pass("tone_dehaze_box",tmp,{{"uT",tx.texture}},PassValues().integer("uDir",0).integer("uRadius",radius).integer("uClamp",0));
    r.pass("tone_dehaze_box",plane,{{"uT",tmp.texture}},PassValues().integer("uDir",1).integer("uRadius",radius).integer("uClamp",1));
    return Dehaze{scope.keep(plane),*plan};
}
}
std::array<float,6> viewportInverse(const Image& source,const ViewportRequest& v) {
    if (source.width<=0 || source.height<=0 || v.baseWidth<=0 || v.baseHeight<=0 || v.width<=0 || v.height<=0 ||
        v.baseWidth>32768 || v.baseHeight>32768 || v.width>32768 || v.height>32768 || v.turns<0 || v.turns>3 ||
        !std::isfinite(v.left) || !std::isfinite(v.top) || !std::isfinite(v.right) || !std::isfinite(v.bottom) ||
        v.left<0 || v.top<0 || v.right>1 || v.bottom>1 || v.left>=v.right || v.top>=v.bottom)
        throw std::invalid_argument("Invalid viewport packet");
    const int rw=v.turns%2?v.baseHeight:v.baseWidth,rh=v.turns%2?v.baseWidth:v.baseHeight;
    auto aligned=[](double x) { const double n=std::round(x); return std::abs(x-n)<1e-7?n:x; };
    const int left=std::clamp(static_cast<int>(std::floor(aligned(v.left*rw))),0,rw-1);
    const int top=std::clamp(static_cast<int>(std::floor(aligned(v.top*rh))),0,rh-1);
    const int right=std::clamp(static_cast<int>(std::ceil(aligned(v.right*rw))),left+1,rw);
    const int bottom=std::clamp(static_cast<int>(std::ceil(aligned(v.bottom*rh))),top+1,rh);
    auto point=[&](double x,double y) {
        double u,w;
        switch (v.turns) {
            case 0:u=x;w=y;break;
            case 1:u=v.baseHeight-y;w=x;break;
            case 2:u=v.baseWidth-x;w=v.baseHeight-y;break;
            default:u=y;w=v.baseWidth-x;break;
        }
        if (v.flipH) u=rw-u;
        if (v.flipV) w=rh-w;
        return std::array<double,2>{(u-left)*v.width/(right-left),(w-top)*v.height/(bottom-top)};
    };
    const auto p0=point(0,0),pu=point(v.baseWidth,0),pv=point(0,v.baseHeight);
    const double a=(pu[0]-p0[0])/source.width,b=(pv[0]-p0[0])/source.height;
    const double c=(pu[1]-p0[1])/source.width,d=(pv[1]-p0[1])/source.height,det=a*d-b*c;
    if (det==0) throw std::invalid_argument("Viewport affine is singular");
    const double ia=d/det,ib=-b/det,ic=-c/det,id=a/det;
    return {static_cast<float>(ia),static_cast<float>(ib),static_cast<float>(ic),static_cast<float>(id),
        static_cast<float>(-(ia*p0[0]+ib*p0[1])),static_cast<float>(-(ic*p0[0]+id*p0[1]))};
}
Image executeViewport(StageRuntime& r,const Image& source,const ViewportRequest& viewport) {
    const auto inverse=viewportInverse(source,viewport);
    r.checkpoint(); r.linearFilter(source);
    Scope scope(r); const auto out=scope.acquire(viewport.width,viewport.height,RGBA8,"viewport");
    r.pass("viewport_apply",out,{{"source",source.texture}},PassValues()
        .vector("uInvA",{inverse[0],inverse[1],inverse[2],inverse[3]}).vector("uInvT",{inverse[4],inverse[5]})
        .vector("uSrcSize",{static_cast<float>(source.width),static_cast<float>(source.height)}));
    r.checkpoint(); return scope.keep(out);
}
Image executeLut(StageRuntime& r,const Image& source,uint32_t table,int size,double amount) {
    if (!std::isfinite(amount)) throw std::invalid_argument("Invalid LUT amount");
    if (amount<=0) return source;
    if (amount>1 || !table || size<2 || size>256) throw std::invalid_argument("Invalid LUT stage packet");
    Scope scope(r); const auto out=scope.acquire(source.width,source.height,RGBA8,"lut_apply");
    r.pass("lut_apply",out,{{"source",source.texture},{"uLut",table,0x806F}},
        PassValues().scalar("uAmount",static_cast<float>(amount)).integer("uSize",size));
    r.checkpoint(); return scope.keep(out);
}
Image executeWarp(StageRuntime& r,const Image& source,uint32_t atlas,int baseWidth,int baseHeight,const std::vector<WarpRegion>& regions) {
    if (!atlas || regions.empty() || regions.size()>8 || baseWidth<source.width || baseHeight<source.height ||
        baseWidth>32768 || baseHeight>32768 || source.width<=0 || source.height<=0)
        throw ResourceError("UNSUPPORTED","Invalid warp stage packet");
    std::vector<float> rect(32),dims(32);
    for (size_t i=0;i<regions.size();++i) {
        const auto& g=regions[i];
        if (!std::isfinite(g.left) || !std::isfinite(g.top) || !std::isfinite(g.width) || !std::isfinite(g.height) ||
            std::abs(g.left)>131072 || std::abs(g.top)>131072 || std::abs(g.left+g.width)>131072 || std::abs(g.top+g.height)>131072 ||
            g.width<1e-6 || g.height<1e-6 || g.width>131072 || g.height>131072 || g.columns<2 || g.columns>128 || g.rows<2 || g.rows>160)
            throw ResourceError("UNSUPPORTED","Invalid warp grid metadata");
        rect[i*4]=static_cast<float>(g.left); rect[i*4+1]=static_cast<float>(g.top);
        rect[i*4+2]=static_cast<float>(g.width); rect[i*4+3]=static_cast<float>(g.height);
        dims[i*4]=static_cast<float>(g.columns); dims[i*4+1]=static_cast<float>(g.rows);
        dims[i*4+2]=static_cast<float>(g.width/(g.columns-1)); dims[i*4+3]=static_cast<float>(g.height/(g.rows-1));
    }
    Scope scope(r); const auto out=scope.acquire(source.width,source.height,RGBA8,"warp_apply");
    r.pass("warp_apply",out,{{"source",source.texture},{"uAtlas",atlas}},PassValues().integer("uPeople",static_cast<int>(regions.size()))
        .array4("uRect[0]",rect).array4("uDims[0]",dims).vector("uScale",{
            static_cast<float>(double(baseWidth)/source.width),static_cast<float>(double(baseHeight)/source.height)}));
    r.checkpoint(); return scope.keep(out);
}
Image executeSourceUpload(StageRuntime& r,int width,int height,bool premultiplied,const std::string& label) {
    if (width<=0 || height<=0 || width>32768 || height>32768) throw std::invalid_argument("Invalid source upload dimensions");
    Scope scope(r); const auto out=scope.acquire(width,height,RGBA8,label);
    if (premultiplied) {
        const auto staging=scope.acquire(width,height,RGBA8,label+":premultiplied");
        r.uploadSource(staging);
        r.pass("upload_unpremultiply",out,{{"source",staging.texture}});
    } else r.uploadSource(out);
    r.checkpoint(); return scope.keep(out);
}
ProtectionGeometry protectionGeometry(const ProtectionRequest& request,const std::vector<float>& xyz) {
    if (request.width<=0 || request.height<=0 || request.width>32768 || request.height>32768 ||
        request.imageWidth<=0 || request.imageHeight<=0 || request.imageWidth>32768 || request.imageHeight>32768 ||
        std::abs(int64_t(request.roiX))>32768 || std::abs(int64_t(request.roiY))>32768 || xyz.size()%3 || xyz.size()>32768*3)
        throw std::invalid_argument("Invalid protection geometry packet");
    for (float value:xyz) if (!std::isfinite(value) || std::abs(value)>16) throw std::invalid_argument("Invalid protection landmark");
    ProtectionGeometry result{1,std::vector<float>(128),std::vector<float>(12),std::vector<float>(24)};
    const size_t points=xyz.size()/3;
    if (points<468) return result;
    constexpr int eyeL[]={33,160,158,133,153,144},eyeR[]={362,385,387,263,373,380};
    constexpr int browL[]={70,63,105,66,107,55,65,52,53,46},browR[]={336,296,334,293,300,276,283,282,295,285};
    constexpr int mouth[]={61,40,37,0,267,270,291,321,314,17,84,91};
    constexpr int oval[]={10,338,297,332,284,251,389,356,454,323,361,288,397,365,379,378,400,377,
        152,148,176,149,150,136,172,58,132,93,234,127,162,21,54,103,67,109};
    const int* regions[]={eyeL,eyeR,browL,browR,mouth};
    constexpr int sizes[]={6,6,10,10,12};
    std::vector<float> xs(points),ys(points);
    for (size_t i=0;i<points;++i) {
        xs[i]=xyz[i*3]*request.imageWidth-.5f-request.roiX;
        ys[i]=xyz[i*3+1]*request.imageHeight-.5f-request.roiY;
    }
    float faceLo=std::numeric_limits<float>::max(),faceHi=-std::numeric_limits<float>::max();
    for (int index:oval) { faceLo=std::min(faceLo,xs[index]); faceHi=std::max(faceHi,xs[index]); }
    result.radius=std::max(1,static_cast<int>(std::max(8.f,faceHi-faceLo)*2.f/400.f+.5f));
    int vertices=0;
    for (int region=0;region<5;++region) {
        float cx=0,cy=0;
        for (int k=0;k<sizes[region];++k) { const int index=regions[region][k]; cx+=xs[index]; cy+=ys[index]; }
        cx/=sizes[region]; cy/=sizes[region];
        float minX=std::numeric_limits<float>::max(),minY=minX,maxX=-minX,maxY=-minX;
        const int start=vertices;
        for (int k=0;k<sizes[region];++k) {
            const int index=regions[region][k];
            const float x=cx+(xs[index]-cx)*1.12f,y=cy+(ys[index]-cy)*1.25f;
            result.polygons[vertices*2]=x; result.polygons[vertices*2+1]=y; ++vertices;
            minX=std::min(minX,x); minY=std::min(minY,y); maxX=std::max(maxX,x); maxY=std::max(maxY,y);
        }
        result.ranges[region*2]=static_cast<float>(start); result.ranges[region*2+1]=static_cast<float>(sizes[region]);
        result.bounds[region*4]=static_cast<float>(std::max(0,static_cast<int>(minX)));
        result.bounds[region*4+1]=static_cast<float>(std::max(0,static_cast<int>(minY)));
        result.bounds[region*4+2]=static_cast<float>(std::min(request.width-1,static_cast<int>(std::ceil(maxX))));
        result.bounds[region*4+3]=static_cast<float>(std::min(request.height-1,static_cast<int>(std::ceil(maxY))));
    }
    return result;
}
Image executeProtection(StageRuntime& r,const ProtectionRequest& request,const std::vector<float>& coordinates) {
    r.checkpoint(); const auto geometry=protectionGeometry(request,coordinates);
    Scope scope(r);
    const auto hard=scope.acquire(request.width,request.height,R16F,"protect_hard");
    r.pass("protect_hard",hard,{},PassValues().array4("uPoly[0]",geometry.polygons)
        .array4("uRanges[0]",geometry.ranges).array4("uBounds[0]",geometry.bounds));
    r.checkpoint();
    const auto horizontal=scope.acquire(request.width,request.height,R16F,"protect_blur_h");
    r.pass("protect_blur",horizontal,{{"source",hard.texture}},PassValues().integer("uDir",0).integer("uRadius",geometry.radius));
    r.checkpoint();
    const auto out=scope.acquire(request.width,request.height,R16F,"protect_out");
    r.pass("protect_combine",out,{{"uHard",hard.texture},{"uSoft",horizontal.texture}},PassValues().integer("uRadius",geometry.radius));
    r.checkpoint(); return scope.keep(out);
}
Image executeUsm(StageRuntime& r,const Image& source,double sharpen) {
    if (!std::isfinite(sharpen) || sharpen<0 || sharpen>200) throw std::invalid_argument("Invalid USM strength");
    const double amount=sharpen/100.,sigma=1.+amount;
    const int radius=std::max(1,static_cast<int>(std::floor(sigma*3.+.5)));
    std::vector<double> raw(19); std::vector<float> kernel(19);
    const double s2=2.*sigma*sigma; double sum=0;
    for (int i=-radius;i<=radius;++i) { const double v=std::exp(-(double(i)*i)/s2); raw[i+radius]=v; sum+=v; }
    for (int i=0;i<19;++i) kernel[i]=static_cast<float>(raw[i]/sum);
    Scope scope(r);
    const auto y=scope.acquire(source.width,source.height,R16F,"usm_y");
    r.pass("usm_luma",y,{{"source",source.texture}});
    const auto horizontal=scope.acquire(source.width,source.height,R16F,"usm_blur_h");
    r.pass("usm_blur",horizontal,{{"source",y.texture}},PassValues().integer("uDir",0).integer("uRadius",radius).array("uKernel[0]",kernel));
    const auto vertical=scope.acquire(source.width,source.height,R16F,"usm_blur_v");
    r.pass("usm_blur",vertical,{{"source",horizontal.texture}},PassValues().integer("uDir",1).integer("uRadius",radius).array("uKernel[0]",kernel));
    const auto out=scope.acquire(source.width,source.height,RGBA8,"usm_out");
    r.pass("usm_composite",out,{{"source",source.texture},{"uY",y.texture},{"uB",vertical.texture}},PassValues().scalar("uAmount",static_cast<float>(amount)));
    r.checkpoint(); return scope.keep(out);
}
Image executeToneChain(StageRuntime& r,const Image& source,const std::vector<double>& values,bool floatSmall) {
    if (values.size()!=TONE_WIRE_SIZE) throw std::invalid_argument("Invalid tone executor packet");
    for (double v:values) if (!std::isfinite(v)) throw std::invalid_argument("Nonfinite tone executor parameter");
    Scope scope(r);
    Image current=source;
    if (values[DENOISE]>.01) {
        const float s=static_cast<float>(values[DENOISE]/100.),sigma=.012f+.075f*s;
        const auto out=scope.acquire(source.width,source.height,RGBA8,"tone_denoise");
        r.pass("tone_denoise",out,{{"source",current.texture}},PassValues().integer("uRadius",s>.55f?2:1)
            .scalar("uInvR",1.f/(2.f*sigma*sigma)).scalar("uMix",.35f+.5f*s));
        current=out;
    }
    std::optional<Dehaze> dehaze;
    if (values[DEHAZE]>.01) dehaze=prepareDehaze(r,current,values[DEHAZE],floatSmall);
    if (dehaze) scope.track(dehaze->plane);
    const auto toneTable=scope.data(TONE_SIZE,3,buildToneTable(values));
    const auto toned=scope.acquire(source.width,source.height,RGBA8,"tone_out");
    r.pass("tone_apply",toned,{{"source",current.texture},{"uLut",toneTable},{"uT",dehaze?dehaze->plane.texture:current.texture}},
        PassValues().integer("uDehazeOk",dehaze?1:0)
        .vec3("uA",dehaze?dehaze->plan.aR:1.f,dehaze?dehaze->plan.aG:1.f,dehaze?dehaze->plan.aB:1.f)
        .scalar("uStrength",dehaze?dehaze->plan.strength:0.f)
        .ivec2("uSmallSize",dehaze?dehaze->plane.width:1,dehaze?dehaze->plane.height:1));
    current=toned;
    const bool local=std::abs(values[SHADOWS])>.01 || std::abs(values[HIGHLIGHTS])>.01 || std::abs(values[CLARITY])>.01;
    std::optional<Image> gain,lift;
    if (local || values[LIGHT_LIFT]>.01) {
        const int w=std::max(1,source.width/4),h=std::max(1,source.height/4);
        const auto luma=scope.acquire(w,h,R16F,"tone_luma_quarter");
        r.pass("tone_luma_quarter",luma,{{"source",current.texture}},PassValues().ivec2("uSmallSize",w,h));
        if (local) {
            gain=guidedGain(r,luma,std::max(2,static_cast<int>(std::floor(std::min(w,h)/24.+.5))),.010f,"tone_local_gain",
                PassValues().scalar("uShadows",static_cast<float>(values[SHADOWS]/100.))
                .scalar("uHighlights",static_cast<float>(values[HIGHLIGHTS]/100.)).scalar("uClarity",static_cast<float>(values[CLARITY])));
            scope.track(*gain);
        }
        if (values[LIGHT_LIFT]>.01) {
            lift=guidedGain(r,luma,std::max(4,static_cast<int>(std::floor(std::min(w,h)/6.+.5))),2e-3f,"tone_lift_gain",
                PassValues().scalar("uAmount",static_cast<float>(values[LIGHT_LIFT]/100.)));
            scope.track(*lift);
        }
    }
    const auto hsl=buildHslTable(values);
    const auto hslTexture=scope.data(HSL_SIZE,1,hsl.rgba);
    const auto out=scope.acquire(source.width,source.height,RGBA8,"tone_color");
    r.pass("tone_color",out,{{"source",current.texture},{"uGain",gain?gain->texture:current.texture},
        {"uLift",lift?lift->texture:current.texture},{"uHsl",hslTexture}},
        PassValues().integer("uHasLocal",gain?1:0).integer("uHasLift",lift?1:0).integer("uMonochrome",values[MONOCHROME]!=0?1:0)
        .scalar("uSaturation",static_cast<float>(values[SATURATION])).scalar("uVibrance",static_cast<float>(values[VIBRANCE]))
        .integer("uHslActive",hsl.active?1:0).scalar("uVignette",static_cast<float>(values[VIGNETTE])));
    r.checkpoint(); return scope.keep(out);
}
}
