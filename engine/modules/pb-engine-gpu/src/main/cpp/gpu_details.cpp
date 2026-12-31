#include "gpu_details.h"
#include <algorithm>
#include <cmath>
#include <limits>

namespace pb::gpu {
namespace {
const std::vector<int> mouth{78,81,13,311,308,402,14,178},eyeL{33,160,158,133,153,144},eyeR{362,385,387,263,373,380};
constexpr int oval[]={10,338,297,332,284,251,389,356,454,323,361,288,397,365,379,378,400,377,
    152,148,176,149,150,136,172,58,132,93,234,127,162,21,54,103,67,109};
float faceWidth(const std::vector<float>& xyz,int width) {
    float lo=std::numeric_limits<float>::max(),hi=-lo;
    for (int i:oval) { const float x=xyz[i*3]*width; lo=std::min(lo,x); hi=std::max(hi,x); }
    return std::max(8.f,hi-lo);
}
int radius(float fw,float reference) { return std::max(1,static_cast<int>(std::floor(fw*reference/400.f+.5f))); }
double x(const std::vector<float>& xyz,int w,int i) { return xyz[i*3]*w-.5; }
double y(const std::vector<float>& xyz,int h,int i) { return xyz[i*3+1]*h-.5; }
std::optional<std::array<int,4>> polygonBounds(const std::vector<float>& xyz,int w,int h,const std::vector<int>& indices) {
    float minX=std::numeric_limits<float>::max(),minY=minX,maxX=-minX,maxY=-minX;
    for (int i:indices) {
        const float px=xyz[i*3]*w-.5f,py=xyz[i*3+1]*h-.5f;
        minX=std::min(minX,px);minY=std::min(minY,py);maxX=std::max(maxX,px);maxY=std::max(maxY,py);
    }
    const int x0=std::max(0,static_cast<int>(minX)),y0=std::max(0,static_cast<int>(minY));
    const int x1=std::min(w-1,static_cast<int>(std::ceil(maxX))),y1=std::min(h-1,static_cast<int>(std::ceil(maxY)));
    if (x0>x1 || y0>y1) return std::nullopt;
    return std::array<int,4>{x0,y0,x1,y1};
}
std::vector<float> polygon(const std::vector<float>& xyz,int w,int h,const std::vector<int>& indices) {
    std::vector<float> packed(32);
    for (size_t k=0;k<indices.size();++k) { packed[k*2]=xyz[indices[k]*3]*w-.5f;packed[k*2+1]=xyz[indices[k]*3+1]*h-.5f; }
    return packed;
}
struct Held { Image image; StageKey key; size_t slot; };
class Rig {
    CachedStageRuntime& r_;
    int rank_,passIndex_=0;
    std::vector<Image> held_;
public:
    Rig(CachedStageRuntime& r,int rank):r_(r),rank_(rank) { held_.reserve(64); }
    ~Rig() { for (const auto& i:held_) if (i.id) { try { r_.release(i); } catch (...) {} } }
    void pin(const Image& image) { r_.retain(image); held_.push_back(image); }
    template<class Build> Held produce(const std::string& id,const std::vector<KeyPart>& parts,Build&& build,bool keep=true) {
        auto key=r_.key(id,parts); r_.checkpoint();
        if (keep) if (auto hit=r_.lookup(key)) { const auto slot=held_.size();held_.push_back(*hit);return {*hit,std::move(key),slot}; }
        const auto image=build(); const auto slot=held_.size();held_.push_back(image);
        if (keep) r_.cache(key,image,rank_+passIndex_++);
        return {image,std::move(key),slot};
    }
    void drop(const Held& held) { if (held_[held.slot].id) { r_.release(held.image);held_[held.slot].id=0; } }
    Image draw(const std::string& shader,int w,int h,ImageFormat format,const std::vector<Input>& inputs,const PassValues& values={}) {
        r_.checkpoint(); const auto out=r_.acquire(w,h,format,shader);
        try { r_.pass(shader,out,inputs,values); return out; } catch (...) { r_.release(out);throw; }
    }
    Held low(const std::string& tag,const Held& guide,int radius,int w,int h) {
        const auto luma=produce(tag+".lum",{guide.key.digest},[&] { return draw("details_luma",w,h,R16F,{{"source",guide.image.texture}}); });
        const auto horizontal=produce(tag+".box.h",{luma.key.digest,radius},[&] {
            return draw("details_box",w,h,R16F,{{"source",luma.image.texture}},PassValues().integer("uDir",0).integer("uRadius",radius));
        },false);
        auto low=produce(tag+".low",{luma.key.digest,radius},[&] {
            return draw("details_box",w,h,R16F,{{"source",horizontal.image.texture}},PassValues().integer("uDir",1).integer("uRadius",radius));
        });
        drop(horizontal);drop(luma);return low;
    }
};
}
std::optional<DetailsGeometry> detailsGeometry(int w,int h,const DetailsRequest& q) {
    if (w<1 || h<1 || w>32768 || h>32768 || q.xyz.size()!=478*3 || q.rank>std::numeric_limits<int>::max()-128)
        throw std::invalid_argument("Invalid details packet");
    for (float v:q.xyz) if (!std::isfinite(v) || std::abs(v)>16) throw std::invalid_argument("Invalid details landmark");
    for (double v:{q.darkCircle,q.teeth,q.sclera,q.eyeClarity,q.faceAmount})
        if (!std::isfinite(v) || v<0 || v>1) throw std::invalid_argument("Invalid details amount");
    const bool dark=q.darkCircle>0 && q.faceAmount>0,teeth=q.teeth>0 && q.faceAmount>0;
    const bool sclera=q.sclera>0 && q.faceAmount>0,clarity=q.eyeClarity>0 && q.faceAmount>0;
    if (!dark && !teeth && !sclera && !clarity) return std::nullopt;
    const float fw=faceWidth(q.xyz,w); const int dr=dark?radius(fw,22):0,cr=clarity?radius(fw,2):0;
    int left=std::numeric_limits<int>::max(),top=left,right=-1,bottom=-1;
    auto add=[&](int x0,int y0,int x1,int y1) {
        if (x0>x1 || y0>y1) return;
        left=std::min(left,x0);top=std::min(top,y0);right=std::max(right,x1);bottom=std::max(bottom,y1);
    };
    if (dark) for (int i:{145,374}) {
        const double cx=x(q.xyz,w,i),cy=y(q.xyz,h,i)+fw*.055,rx=fw*.13,ry=fw*.055;
        const int bx0=std::max(0,static_cast<int>(cx-rx)),by0=std::max(0,static_cast<int>(cy-ry));
        const int bx1=std::min(w,static_cast<int>(cx+rx+1)),by1=std::min(h,static_cast<int>(cy+ry+1));
        add(bx0-dr,by0-dr,bx1-1+dr,by1-1+dr);
    }
    if (teeth) if (auto b=polygonBounds(q.xyz,w,h,mouth)) add((*b)[0],(*b)[1],(*b)[2],(*b)[3]);
    for (const auto* indices:{&eyeL,&eyeR}) if (auto b=polygonBounds(q.xyz,w,h,*indices)) {
        if (sclera) add((*b)[0],(*b)[1],(*b)[2],(*b)[3]);
        if (clarity) add((*b)[0]-cr,(*b)[1]-cr,(*b)[2]+cr,(*b)[3]+cr);
    }
    if (right<left || bottom<top) return std::nullopt;
    const int x0=std::clamp(left,0,w-1),y0=std::clamp(top,0,h-1),x1=std::clamp(right,0,w-1),y1=std::clamp(bottom,0,h-1);
    if (x1<x0 || y1<y0) return std::nullopt;
    return DetailsGeometry{x0,y0,x1-x0+1,y1-y0+1,dr,cr,fw};
}
Image executeDetails(CachedStageRuntime& r,const Image& input,const DetailsRequest& q) {
    r.checkpoint(); const auto geometry=detailsGeometry(input.width,input.height,q);
    if (!geometry) return input;
    const auto& g=*geometry; const int w=g.width,h=g.height;
    Rig rig(r,q.rank);rig.pin(input);
    auto current=rig.produce("details.roi",{q.upstream,q.faceId,g.x,g.y,w,h},[&] {
        return rig.draw("skin_roi",w,h,RGBA16F,{{"source",input.texture}},PassValues().ivec2("uRoi",g.x,g.y));
    });
    auto advance=[&](Held next) { rig.drop(current);current=std::move(next); };
    const float face=static_cast<float>(q.faceAmount);
    if (q.darkCircle>0 && q.faceAmount>0) {
        const auto low=rig.low("details.dc",current,g.darkRadius,w,h);
        const auto protect=rig.produce("details.protect",{q.identity,g.x,g.y,w,h},[&] {
            return r.protection({g.x,g.y,w,h,input.width,input.height},q.xyz);
        });
        const float amount=static_cast<float>(q.darkCircle)*face;
        r.prepareMask();
        advance(rig.produce("details.dc",{q.identity,current.key.digest,low.key.digest,protect.key.digest,amount},[&] {
            const auto mask=r.mask();
            struct MaskLease {CachedStageRuntime& r;Image image;~MaskLease(){try{r.release(image);}catch(...){}}} lease{r,mask};
            return rig.draw("details_dark_circle",w,h,RGBA16F,{{"uIn",current.image.texture},{"uLow",low.image.texture},
                    {"uMask",mask.texture},{"uProtect",protect.image.texture}},PassValues().ivec2("uRoi",g.x,g.y)
                    .ivec2("uImageSize",input.width,input.height).ivec2("uMaskSize",mask.width,mask.height)
                    .vector("uEye",{static_cast<float>(x(q.xyz,input.width,145)),static_cast<float>(y(q.xyz,input.height,145)+g.faceWidth*.055),
                        static_cast<float>(x(q.xyz,input.width,374)),static_cast<float>(y(q.xyz,input.height,374)+g.faceWidth*.055)})
                    .vector("uRad",{static_cast<float>(g.faceWidth*.13),static_cast<float>(g.faceWidth*.055)}).scalar("uAmount",amount));
        }));
        rig.drop(low);rig.drop(protect);
    }
    auto polygonPass=[&](const std::string& tag,const std::vector<int>& indices,float amount,float lo,float hi) {
        if (!polygonBounds(q.xyz,input.width,input.height,indices)) return;
        const auto packed=polygon(q.xyz,input.width,input.height,indices);
        advance(rig.produce(tag,{q.identity,current.key.digest,amount},[&] {
            return rig.draw("details_polygon",w,h,RGBA16F,{{"uIn",current.image.texture}},PassValues().ivec2("uRoi",g.x,g.y)
                .array4("uPolyV[0]",packed).integer("uN",static_cast<int>(indices.size())).scalar("uAmount",amount).scalar("uLow",lo).scalar("uHigh",hi));
        }));
    };
    if (q.teeth>0 && q.faceAmount>0) polygonPass("details.teeth",mouth,static_cast<float>(q.teeth)*face,.35f,.65f);
    if (q.sclera>0 && q.faceAmount>0) {
        polygonPass("details.sclera.l",eyeL,static_cast<float>(q.sclera)*face,.50f,.75f);
        polygonPass("details.sclera.r",eyeR,static_cast<float>(q.sclera)*face,.50f,.75f);
    }
    if (q.eyeClarity>0 && q.faceAmount>0) {
        const auto low=rig.low("details.ec",current,g.clarityRadius,w,h);const float amount=static_cast<float>(q.eyeClarity)*face;
        for (int eye=0;eye<2;++eye) {
            const auto& indices=eye==0?eyeL:eyeR;
            if (!polygonBounds(q.xyz,input.width,input.height,indices)) continue;
            const auto packed=polygon(q.xyz,input.width,input.height,indices);
            advance(rig.produce(eye==0?"details.ec.l":"details.ec.r",{q.identity,current.key.digest,low.key.digest,amount},[&] {
                return rig.draw("details_eye_clarity",w,h,RGBA16F,{{"uIn",current.image.texture},{"uLow",low.image.texture}},
                    PassValues().ivec2("uRoi",g.x,g.y).array4("uPolyV[0]",packed).integer("uN",static_cast<int>(indices.size())).scalar("uAmount",amount));
            }));
        }
        rig.drop(low);
    }
    const auto out=rig.draw("skin_composite",input.width,input.height,RGBA8,{{"uInput",input.texture},{"uRoiOut",current.image.texture}},PassValues().ivec2("uRoi",g.x,g.y));
    return out;
}
}
