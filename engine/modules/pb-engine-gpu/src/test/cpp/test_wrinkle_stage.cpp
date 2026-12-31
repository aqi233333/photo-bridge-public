#include "gpu_wrinkle.h"
#include "gpu_pixels.h"
#include "gpu_digest.h"
#include <algorithm>
#include <cmath>
#include <iostream>
#include <set>
#include <type_traits>
using namespace pb::gpu;
namespace {
void require(bool v) {if(!v) throw std::runtime_error("wrinkle stage assertion failed");}
Image image(const Texture& t) {return {t.id,t.allocation.texture,t.allocation.framebuffer,t.width,t.height};}
struct Runtime final:CachedStageRuntime {
    uint32_t next=1;int operations=0,failAt=0;std::vector<std::string> passes;
    TexturePool pool;StageCache stages;
    explicit Runtime(uint64_t cacheBudget=64*1024*1024):pool(64*1024*1024,[&](int,int,int){const auto id=next++;return Allocation{id,id};},[](Allocation){}),stages(pool,cacheBudget){}
    void touch() {if(++operations==failAt) throw std::runtime_error("injected");}
    Image acquire(int w,int h,ImageFormat f,const std::string& name) override {
        touch();return image(pool.acquire(w,h,f,f==R16F?2:f==RGBA16F?8:4,name));
    }
    void release(const Image& i) override {pool.release(i.id);}
    void retain(const Image& i) override {pool.retain(i.id);}
    void checkpoint() override {touch();}
    void pass(const std::string& shader,const Image& target,const std::vector<Input>& inputs,const PassValues&) override {
        touch();require(pool.inUse(target.id));
        for(const auto& input:inputs) {
            require(input.texture!=target.texture);
            bool live=false;for(int64_t id=1;id<next;++id) if(pool.inUse(id) && pool.texture(id).allocation.texture==input.texture) live=true;
            require(live);
        }
        passes.push_back(shader);
    }
    StageKey key(const std::string& id,const std::vector<KeyPart>& parts) override {
        touch();std::vector<std::string> text;
        for(const auto& part:parts)std::visit([&](const auto& v){using T=std::decay_t<decltype(v)>;if constexpr(std::is_same_v<T,std::string>)text.push_back(v);else text.push_back(std::to_string(v));},part);
        return {id,"details-test",stageDigest(text)};
    }
    std::optional<Image> lookup(const StageKey& k) override {touch();const auto id=stages.lookup(k);if(!id)return {};pool.retain(id);return image(pool.texture(id));}
    bool cache(const StageKey& k,const Image& i,int rank) override {
        touch();if(stages.contains(k))return false;pool.retain(i.id);
        try{const bool kept=stages.put(k,i.id,rank);if(!kept)pool.release(i.id);return kept;}catch(...){pool.release(i.id);throw;}
    }
    MaskData data{32,32,std::vector<float>(32*32,.7f)}; bool contains(const StageKey& k) override {touch();return stages.contains(k);} const MaskData& maskData() override {touch();return data;} std::vector<uint32_t> readArgb(const Image& i) override {touch();return std::vector<uint32_t>(static_cast<size_t>(i.width)*i.height,0xffa09080);} void uploadArgb(const Image& i,const std::vector<uint32_t>& p) override {touch();require(p.size()==static_cast<size_t>(i.width)*i.height);} void prepareMask() override {touch();}
    Image mask() override {touch();return acquire(32,32,R16F,"mask");}
    Image protection(const ProtectionRequest& q,const std::vector<float>& xyz) override {return executeProtection(*this,q,xyz);}
    uint32_t dataTexture(int,int,const std::vector<float>&) override {throw std::runtime_error("unexpected data texture");}
    void deleteData(uint32_t) override {}
    std::optional<DehazePlan> dehaze(const Image&,double) override {return {};}
    void linearFilter(const Image&) override {}
    void uploadSource(const Image&) override {}
};
WrinkleStageRequest request(){
    WrinkleStageRequest q{std::vector<float>(1434,.5f),{.8,.7,.6,.5,.9},"identity","upstream",3000,2};
    const int oval[]={10,338,297,332,284,251,389,356,454,323,361,288,397,365,379,378,400,377,152,148,176,149,150,136,172,58,132,93,234,127,162,21,54,103,67,109};
    for(size_t k=0;k<36;++k){const double a=2*3.141592653589793*k/36;q.xyz[oval[k]*3]=static_cast<float>(.5+.35*std::cos(a));q.xyz[oval[k]*3+1]=static_cast<float>(.5+.35*std::sin(a));}
    auto put=[&](int i,float x,float y){q.xyz[i*3]=x;q.xyz[i*3+1]=y;};
    put(10,.5f,.15f);put(152,.5f,.85f);put(105,.35f,.32f);put(334,.65f,.32f);put(107,.45f,.30f);put(336,.55f,.30f);
    put(159,.30f,.35f);put(386,.70f,.35f);put(129,.45f,.55f);put(61,.40f,.70f);put(358,.55f,.55f);put(291,.60f,.70f);return q;
}
void clean(Runtime& r,const Image& i){r.stages.clear();r.release(i);r.pool.trimTo(0);require(r.pool.bytes()==0);}
}
int main(int argc,char** argv){
    try{
        require(argc==2);const std::string test=argv[1];
        Runtime r(test=="zero_cache"?0:test=="small_cache"?128:64*1024*1024);
        const auto input=r.acquire(48,40,RGBA8,"source");auto q=request();
        if(test=="pixels"){
            std::vector<uint32_t> argb;
            for(uint32_t a=0;a<256;++a)for(uint32_t c=0;c<256;++c)argb.push_back((a<<24)|(c<<16)|(c<<8)|c);
            const auto rgba=argbToPremultipliedRgba(argb);
            for(size_t i=0;i<argb.size();++i){const auto expected=static_cast<uint8_t>(std::floor((argb[i]&255)*(argb[i]>>24)/255.+.5));
                require(rgba[i*4]==expected&&rgba[i*4+1]==expected&&rgba[i*4+2]==expected&&rgba[i*4+3]==argb[i]>>24);}
            const std::vector<uint8_t> raw{1,2,3,4,254,253,252,0};
            require(rgbaToArgb(raw.data(),raw.size())==std::vector<uint32_t>{0x04010203,0x00fefdfc});
        }else if(test=="noop"){
            q.amounts[4]=0;require(executeWrinkle(r,input,q).id==input.id&&r.passes.empty());
        }else if(test=="full"||test=="zero_cache"||test=="small_cache"){
            const auto out=executeWrinkle(r,input,q);require(out.id!=input.id&&r.passes.back()=="skin_composite");r.release(out);
        }else if(test=="cache"){
            auto out=executeWrinkle(r,input,q);r.release(out);r.passes.clear();r.stages.resetStats();
            out=executeWrinkle(r,input,q);r.release(out);require(r.stages.misses().empty()&&r.passes==std::vector<std::string>{"skin_composite"});
            q.amounts[0]=.43;r.stages.resetStats();out=executeWrinkle(r,input,q);r.release(out);
            require(r.stages.misses().size()==1&&r.stages.misses().count("wrinkle.repaired"));
        }else if(test=="failure"){
            const auto out=executeWrinkle(r,input,q);r.release(out);const int count=r.operations;
            for(int i=2;i<=count;++i){Runtime failing;const auto src=failing.acquire(48,40,RGBA8,"source");failing.failAt=i;bool caught=false;
                try{executeWrinkle(failing,src,q);}catch(const std::runtime_error&){caught=true;}require(caught);clean(failing,src);}
        }else if(test=="protection"){
            auto protect=cpuSkinProtection(q.xyz,48,40);require(protect.size()==48*40);
            for(float v:protect)require(v>=0&&v<=1);
            bool cancelled=false;try{cpuSkinProtection(q.xyz,48,40,[]{throw std::runtime_error("cancel");});}catch(const std::runtime_error&){cancelled=true;}require(cancelled);
        }else if(test=="invalid"){
            q.amounts[0]=2;bool caught=false;try{executeWrinkle(r,input,q);}catch(const std::invalid_argument&){caught=true;}require(caught);
        }else throw std::runtime_error("unknown test");
        clean(r,input);return 0;
    }catch(const std::exception& e){std::cerr<<e.what()<<'\n';return 1;}
}
