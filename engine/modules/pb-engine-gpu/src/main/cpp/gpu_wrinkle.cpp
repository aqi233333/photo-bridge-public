#include "gpu_wrinkle.h"
#include <cmath>
#include <limits>
namespace pb::gpu {
Image executeWrinkle(CachedStageRuntime& r,const Image& input,const WrinkleStageRequest& q){
    r.checkpoint();
    if(q.rank>std::numeric_limits<int>::max()-2)throw std::invalid_argument("Invalid wrinkle stage rank");
    for(double v:q.amounts)if(!std::isfinite(v)||v<0||v>1)throw std::invalid_argument("Invalid wrinkle amount");
    const auto& p=q.amounts;
    if(p[4]<=0||(p[0]<=0&&p[1]<=0&&p[2]<=0&&p[3]<=0))return input;
    std::vector<WrinkleRequest> regions;
    if(p[0]>0)regions.push_back({0,p[0]});if(p[1]>0)regions.push_back({1,p[1]});
    if(p[2]>0){regions.push_back({2,p[2]});regions.push_back({3,p[2]});}
    if(p[3]>0){regions.push_back({4,p[3]});regions.push_back({5,p[3]});}
    const auto roi=wrinkleRoi(q.xyz,input.width,input.height,regions,q.regionVersion,[&]{r.checkpoint();});
    if(!roi)return input;
    const int x0=(*roi)[0],y0=(*roi)[1],w=(*roi)[2],h=(*roi)[3];
    r.prepareMask();r.checkpoint();
    struct Leases{
        CachedStageRuntime& r;std::vector<Image> images;
        explicit Leases(CachedStageRuntime& runtime):r(runtime){images.reserve(8);}
        ~Leases(){for(const auto& i:images)try{r.release(i);}catch(...){}}
        void add(const Image& i){images.push_back(i);}
    } leases{r};
    r.retain(input);leases.add(input);int pass=0;
    auto produce=[&](const StageKey& key,const std::function<Image()>& build){
        r.checkpoint();if(auto hit=r.lookup(key)){leases.add(*hit);return *hit;}
        const auto out=build();leases.add(out);r.cache(key,out,q.rank+pass++);return out;
    };
    auto draw=[&](const std::string& shader,int width,int height,const std::vector<Input>& inputs,const PassValues& values){
        r.checkpoint();const auto out=r.acquire(width,height,RGBA8,shader);
        try{r.pass(shader,out,inputs,values);return out;}catch(...){r.release(out);throw;}
    };
    const auto copied=produce(r.key("wrinkle.roi",{q.upstream,x0,y0,w,h}),[&]{return draw("blemish_copy",w,h,{{"source",input.texture}},PassValues().ivec2("uRoi",x0,y0));});
    const auto repaired=produce(r.key("wrinkle.repaired",{q.upstream,q.identity,x0,y0,w,h,p[0],p[1],p[2],p[3],p[4]}),[&]{
        const auto out=r.acquire(w,h,RGBA8,"wrinkle_repaired");
        try{
            auto pixels=r.readArgb(copied);const auto& mask=r.maskData();
            const auto skin=resampleSkinMask(mask.weights,mask.width,mask.height,x0,y0,w,h,input.width,input.height);
            const auto shifted=roiLandmarks(q.xyz,x0,y0,w,h,input.width,input.height);
            const auto protect=cpuSkinProtection(shifted,w,h,[&]{r.checkpoint();});r.checkpoint();
            repairWrinkle(pixels,w,h,x0,y0,input.width,input.height,skin,protect,q.xyz,regions,p[4],[&]{r.checkpoint();});
            r.uploadArgb(out,pixels);return out;
        }catch(...){r.release(out);throw;}
    });
    return draw("skin_composite",input.width,input.height,{{"uInput",input.texture},{"uRoiOut",repaired.texture}},PassValues().ivec2("uRoi",x0,y0));
}
}
