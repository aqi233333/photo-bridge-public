#include "gpu_skin.h"
#include <algorithm>
#include <cmath>
#include <limits>

namespace pb::gpu {
namespace {
constexpr int oval[]={10,338,297,332,284,251,389,356,454,323,361,288,397,365,379,378,400,377,
    152,148,176,149,150,136,172,58,132,93,234,127,162,21,54,103,67,109};
constexpr float matteEps=.0004f;
float faceWidth(const std::vector<float>& xyz,int width) {
    float lo=std::numeric_limits<float>::max(),hi=-lo;
    for(int i:oval){const float x=xyz[i*3]*width;lo=std::min(lo,x);hi=std::max(hi,x);}
    return std::max(8.f,hi-lo);
}
int radius(float fw,float ref){return std::max(1,static_cast<int>(std::floor(fw*ref/400.f+.5f)));}
struct Held {Image image;StageKey key;size_t slot;};
class Rig {
    CachedStageRuntime& r_;
    int rank_,index_=0,w_,h_;
    std::vector<Image> held_;
    Held hold(Image image,StageKey key){const auto slot=held_.size();held_.push_back(image);return {image,std::move(key),slot};}
public:
    Rig(CachedStageRuntime& r,int rank,int w,int h):r_(r),rank_(rank),w_(w),h_(h){held_.reserve(256);}
    ~Rig(){for(const auto& image:held_)if(image.id){try{r_.release(image);}catch(...){}}}
    void pin(const Image& image){r_.retain(image);held_.push_back(image);}
    StageKey key(const std::string& id,const std::vector<KeyPart>& parts){return r_.key(id,parts);}
    std::optional<Held> lift(const std::string& id,const std::vector<KeyPart>& parts){
        const auto k=key(id,parts);r_.checkpoint();if(!r_.contains(k))return {};
        if(auto hit=r_.lookup(k))return hold(*hit,k);return {};
    }
    template<class Build> Held produce(const std::string& id,const std::vector<KeyPart>& parts,Build&& build,bool keep=true){
        auto k=key(id,parts);r_.checkpoint();if(keep)if(auto hit=r_.lookup(k))return hold(*hit,std::move(k));
        auto out=hold(build(),std::move(k));if(keep)r_.cache(out.key,out.image,rank_+index_++);return out;
    }
    void drop(const Held& h){if(held_[h.slot].id){r_.release(h.image);held_[h.slot].id=0;}}
    Image draw(const std::string& shader,ImageFormat format,const std::vector<Input>& inputs,const PassValues& values={}){
        r_.checkpoint();const auto out=r_.acquire(w_,h_,format,shader);
        try{r_.pass(shader,out,inputs,values);return out;}catch(...){r_.release(out);throw;}
    }
    Held box(const std::string& id,const Held& src,int rad,int dir,ImageFormat format,bool keep=false){
        return produce(id,{src.key.digest,rad,dir},[&]{return draw("skin_box",format,{{"source",src.image.texture}},PassValues().integer("uDir",dir).integer("uRadius",rad));},keep);
    }
    Held guided(const std::string& tag,const Held& guide,int rad,float eps){
        if(auto hit=lift(tag+".out",{guide.key.digest,rad,eps}))return *hit;
        const auto parts=std::vector<KeyPart>{guide.key.digest,rad};
        auto statsH=produce(tag+".stats.h",parts,[&]{return draw("skin_stats_h",RG16F,{{"source",guide.image.texture}},PassValues().integer("uRadius",rad));},false);
        auto vertical=[&](const std::string& id,const Held& src,ImageFormat format){return produce(id,parts,[&]{return draw("skin_box",format,{{"source",src.image.texture}},PassValues().integer("uDir",1).integer("uRadius",rad));},false);};
        auto stats=vertical(tag+".stats.v",statsH,RG16F);drop(statsH);
        auto meanH=produce(tag+".mean.h",parts,[&]{return draw("skin_box",RGBA16F,{{"source",guide.image.texture}},PassValues().integer("uDir",0).integer("uRadius",rad));},false);
        auto mean=vertical(tag+".mean.v",meanH,RGBA16F);drop(meanH);
        auto covH=produce(tag+".cov.h",parts,[&]{return draw("skin_cov_h",RGBA16F,{{"source",guide.image.texture}},PassValues().integer("uRadius",rad));},false);
        auto cov=vertical(tag+".cov.v",covH,RGBA16F);drop(covH);
        auto ab=[&](const std::string& id,int part){return produce(id,{guide.key.digest,rad,eps},[&]{return draw("skin_ab",RGBA16F,
            {{"uMeanP",mean.image.texture},{"uCov",cov.image.texture},{"uStats",stats.image.texture}},PassValues().scalar("uEps",eps).integer("uPart",part));},false);};
        auto a=ab(tag+".a",0),b=ab(tag+".b",1);drop(stats);drop(mean);drop(cov);
        auto aH=box(tag+".a.gf.blur",a,rad,0,RGBA16F),bH=box(tag+".b.gf.blur",b,rad,0,RGBA16F);drop(a);drop(b);
        auto aV=box(tag+".a.gf.blur",aH,rad,1,RGBA16F),bV=box(tag+".b.gf.blur",bH,rad,1,RGBA16F);drop(aH);drop(bH);
        auto out=produce(tag+".out",{guide.key.digest,rad,eps},[&]{return draw("skin_gf_out",RGBA16F,{{"uMeanA",aV.image.texture},{"uMeanB",bV.image.texture},{"uGuide",guide.image.texture}});});
        drop(aV);drop(bV);return out;
    }
};
}
std::array<int,4> SkinBoundsCache::get(const std::string& key,const std::function<std::array<int,4>()>& build){
    for(const auto& entry:entries_)if(entry.first==key)return entry.second;
    const auto roi=build();entries_.emplace_back(key,roi);if(entries_.size()>8)entries_.pop_front();return roi;
}
std::array<int,4> skinBounds(int w,int h,const std::vector<float>& xyz,const MaskData& mask,const std::function<void()>& checkpoint){
    if(w<1||h<1||w>32768||h>32768||xyz.size()!=478*3||mask.width<1||mask.height<1||mask.width>4096||mask.height>4096||
        mask.weights.size()!=static_cast<size_t>(mask.width)*mask.height)throw std::invalid_argument("Invalid skin geometry packet");
    for(float v:xyz)if(!std::isfinite(v)||std::abs(v)>16)throw std::invalid_argument("Invalid skin landmark");
    float left=static_cast<float>(w),top=static_cast<float>(h),right=0,bottom=0;
    for(int i:oval){left=std::min(left,xyz[i*3]*w);right=std::max(right,xyz[i*3]*w);top=std::min(top,xyz[i*3+1]*h);bottom=std::max(bottom,xyz[i*3+1]*h);}
    const float fw=std::max(8.f,right-left);
    for(int y=0;y<mask.height;++y){checkpoint();for(int x=0;x<mask.width;++x)if(mask.weights[y*mask.width+x]>.001f){
        left=std::min(left,static_cast<float>(x)*w/mask.width);right=std::max(right,(x+1.f)*w/mask.width);
        top=std::min(top,static_cast<float>(y)*h/mask.height);bottom=std::max(bottom,(y+1.f)*h/mask.height);
    }}
    const float pad=fw*.4f;
    const int x0=std::clamp(static_cast<int>(std::floor(left-pad)),0,w),y0=std::clamp(static_cast<int>(std::floor(top-pad)),0,h);
    const int x1=std::clamp(static_cast<int>(std::ceil(right+pad)),x0,w),y1=std::clamp(static_cast<int>(std::ceil(bottom+pad)),y0,h);
    return {x0,y0,x1-x0,y1-y0};
}
Image executeSkin(CachedStageRuntime& r,SkinBoundsCache& bounds,const Image& input,const SkinRequest& q){
    r.checkpoint();
    if(input.width<1||input.height<1||input.width>32768||input.height>32768||q.xyz.size()!=478*3||q.rank>std::numeric_limits<int>::max()-256)throw std::invalid_argument("Invalid skin packet");
    for(float v:q.xyz)if(!std::isfinite(v)||std::abs(v)>16)throw std::invalid_argument("Invalid skin landmark");
    for(size_t i=0;i<q.amounts.size();++i)if(!std::isfinite(q.amounts[i])||q.amounts[i]>1||q.amounts[i]<((i==4||i==7)?-1:0))throw std::invalid_argument("Invalid skin amount");
    r.prepareMask();
    const auto roi=bounds.get(q.identity+"|"+std::to_string(input.width)+"x"+std::to_string(input.height)+"|bounds-v1",[&]{return skinBounds(input.width,input.height,q.xyz,r.maskData(),[&]{r.checkpoint();});});
    const int x0=roi[0],y0=roi[1],w=roi[2],h=roi[3];if(w<3||h<3)return input;
    const auto& p=q.amounts;const auto mask=r.maskShape();
    const float fw=faceWidth(q.xyz,input.width),chin=q.xyz[152*3+1]*input.height-.5f-y0,chin0=chin-.04f*fw,chin1=chin+.12f*fw;
    const int rad=radius(fw,14);
    Rig rig(r,q.rank,w,h);rig.pin(input);
    auto protect=rig.produce("skin.protect",{q.identity,x0,y0,w,h},[&]{return r.protection({x0,y0,w,h,input.width,input.height},q.xyz);});
    auto roiTexture=rig.produce("skin.roi",{q.upstream,q.faceId,x0,y0,w,h},[&]{return rig.draw("skin_roi",RGBA16F,{{"source",input.texture}},PassValues().ivec2("uRoi",x0,y0));});
    auto weight=rig.produce("skin.weight",{std::string("skin-roi-v1"),mask[0],mask[1],protect.key.digest,roiTexture.key.digest,chin0,chin1,p[8],p[9]},[&]{
        const auto tex=r.mask();struct Lease{CachedStageRuntime& r;Image i;~Lease(){try{r.release(i);}catch(...){}}} lease{r,tex};
        return rig.draw("skin_weight",R16F,{{"uMask",tex.texture},{"uProtect",protect.image.texture},{"uRoiTex",roiTexture.image.texture}},
            PassValues().ivec2("uRoi",x0,y0).ivec2("uImageSize",input.width,input.height).ivec2("uMaskSize",mask[0],mask[1])
            .scalar("uFace",static_cast<float>(p[8])).scalar("uNeck",static_cast<float>(p[9])).scalar("uChin0",chin0).scalar("uChin1",chin1));
    });
    auto fine=rig.guided("skin.gf.fine",roiTexture,std::max(1,rad/3),.0004f),base=rig.guided("skin.gf.base",roiTexture,rad,.0008f);
    auto current=roiTexture;auto advance=[&](Held next){rig.drop(current);current=std::move(next);};
    if(p[0]>0)advance(rig.produce("skin.smooth",{current.key.digest,weight.key.digest,fine.key.digest,base.key.digest,p[0],p[1]},[&]{
        return rig.draw("skin_smooth",RGBA16F,{{"uCh",current.image.texture},{"uFine",fine.image.texture},{"uBase",base.image.texture},{"uWeight",weight.image.texture}},PassValues().scalar("uSmooth",static_cast<float>(p[0])).scalar("uTexture",static_cast<float>(p[1])));}));
    auto tone=[&](int type,double amount){if(amount>0)advance(rig.produce("skin.tone",{current.key.digest,weight.key.digest,type,amount},[&]{
        return rig.draw("skin_tone",RGBA16F,{{"uIn",current.image.texture},{"uWeight",weight.image.texture}},PassValues().integer("uType",type).scalar("uAmount",static_cast<float>(amount)));}));};
    tone(0,p[2]);tone(1,p[3]);tone(p[4]>0?3:2,std::abs(p[4]));
    if(p[5]>0){
        const int ur=radius(fw,32);const auto lowKey=rig.key("skin.unify.v",{current.key.digest,weight.key.digest,ur});
        if(auto hit=rig.lift("skin.unify.apply",{lowKey.digest,weight.key.digest,p[5]}))advance(*hit);
        else{
            auto horizontal=rig.produce("skin.unify.h",{current.key.digest,weight.key.digest,ur},[&]{return rig.draw("skin_unify_h",RGBA16F,{{"uIn",current.image.texture},{"uWeight",weight.image.texture}},PassValues().integer("uRadius",ur));},false);
            auto low=rig.produce("skin.unify.v",{current.key.digest,weight.key.digest,ur},[&]{return rig.draw("skin_box",RGBA16F,{{"source",horizontal.image.texture}},PassValues().integer("uDir",1).integer("uRadius",ur));});rig.drop(horizontal);
            advance(rig.produce("skin.unify.apply",{low.key.digest,weight.key.digest,p[5]},[&]{return rig.draw("skin_unify_apply",RGBA16F,{{"uIn",current.image.texture},{"uWeight",weight.image.texture},{"uLow",low.image.texture}},PassValues().scalar("uUnify",static_cast<float>(p[5])));}));rig.drop(low);
        }
    }
    if(p[6]>.003){
        const int mr=radius(fw,5);const auto baseKey=rig.key("skin.matte.base",{current.key.digest,mr,matteEps});
        if(auto hit=rig.lift("skin.matte.apply",{current.key.digest,weight.key.digest,baseKey.digest,p[6]}))advance(*hit);
        else{
            const std::vector<KeyPart> parts{current.key.digest,mr};
            auto statsH=rig.produce("skin.matte.stats.h",parts,[&]{return rig.draw("skin_stats_h",RG16F,{{"source",current.image.texture}},PassValues().integer("uRadius",mr));},false);
            auto stats=rig.produce("skin.matte.stats.v",parts,[&]{return rig.draw("skin_box",RG16F,{{"source",statsH.image.texture}},PassValues().integer("uDir",1).integer("uRadius",mr));},false);rig.drop(statsH);
            const std::vector<KeyPart> ep{current.key.digest,mr,matteEps};
            auto ab=rig.produce("skin.matte.ab",ep,[&]{return rig.draw("skin_matte_ab",RG16F,{{"uStats",stats.image.texture}},PassValues().scalar("uEps",matteEps));},false);rig.drop(stats);
            auto bh=rig.produce("skin.matte.blur.h",ep,[&]{return rig.draw("skin_box",RG16F,{{"source",ab.image.texture}},PassValues().integer("uDir",0).integer("uRadius",mr));},false);
            auto bv=rig.produce("skin.matte.blur.v",ep,[&]{return rig.draw("skin_box",RG16F,{{"source",bh.image.texture}},PassValues().integer("uDir",1).integer("uRadius",mr));},false);rig.drop(ab);rig.drop(bh);
            auto mb=rig.produce("skin.matte.base",ep,[&]{return rig.draw("skin_matte_base",R16F,{{"uAB",bv.image.texture},{"uGuide",current.image.texture}});});rig.drop(bv);
            advance(rig.produce("skin.matte.apply",{current.key.digest,weight.key.digest,mb.key.digest,p[6]},[&]{return rig.draw("skin_matte_apply",RGBA16F,{{"uIn",current.image.texture},{"uBase",mb.image.texture},{"uWeight",weight.image.texture}},PassValues().scalar("uMatte",static_cast<float>(p[6])));}));rig.drop(mb);
        }
    }
    if(std::abs(p[7])>.003){
        const int cr=radius(fw,24);const auto blurKey=rig.key("skin.clarity.box.v",{current.key.digest,cr});
        if(auto hit=rig.lift("skin.clarity.apply",{current.key.digest,weight.key.digest,blurKey.digest,p[7]}))advance(*hit);
        else{
            auto bh=rig.produce("skin.clarity.box.h",{current.key.digest,cr},[&]{return rig.draw("skin_box",RGBA16F,{{"source",current.image.texture}},PassValues().integer("uDir",0).integer("uRadius",cr));});
            auto bv=rig.produce("skin.clarity.box.v",{current.key.digest,cr},[&]{return rig.draw("skin_box",RGBA16F,{{"source",bh.image.texture}},PassValues().integer("uDir",1).integer("uRadius",cr));});rig.drop(bh);
            advance(rig.produce("skin.clarity.apply",{current.key.digest,weight.key.digest,bv.key.digest,p[7]},[&]{return rig.draw("skin_clarity_apply",RGBA16F,{{"uIn",current.image.texture},{"uBlur",bv.image.texture},{"uWeight",weight.image.texture}},PassValues().scalar("uClarity",static_cast<float>(p[7])));}));rig.drop(bv);
        }
    }
    r.checkpoint();const auto out=r.acquire(input.width,input.height,RGBA8,"skin_out");
    try{r.pass("skin_composite",out,{{"uInput",input.texture},{"uRoiOut",current.image.texture}},PassValues().ivec2("uRoi",x0,y0));return out;}
    catch(...){r.release(out);throw;}
}
}
