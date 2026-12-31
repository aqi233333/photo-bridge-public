#include "gpu_blemish.h"
#include "gpu_pixels.h"
#include "gpu_digest.h"
#include <algorithm>
#include <cmath>
#include <iostream>
#include <set>
#include <type_traits>
using namespace pb::gpu;
namespace {
void require(bool v) {if(!v) throw std::runtime_error("blemish assertion failed");}
Image image(const Texture& t) {return {t.id,t.allocation.texture,t.allocation.framebuffer,t.width,t.height};}
struct Runtime final:CachedStageRuntime {
    uint32_t next=1;int operations=0,failAt=0;std::vector<std::string> passes;
    TexturePool pool;StageCache stages;
    explicit Runtime(uint64_t cacheBudget=64*1024*1024):pool(64*1024*1024,[&](int,int,int){const auto id=next++;return Allocation{id,id};},[](Allocation){}),stages(pool,cacheBudget){}
    void touch() {if(++operations==failAt) throw std::runtime_error("injected");}
    Image acquire(int w,int h,ImageFormat f,const std::string& name) override {
        touch();return image(pool.acquire(w,h,f,f==R16F?2:f==RGBA16F||f==RG32F?8:f==RGBA32F?16:4,name));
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
    MaskData data{32,32,std::vector<float>(32*32,.7f)}; bool contains(const StageKey& k) override {touch();return stages.contains(k);} const MaskData& maskData() override {touch();return data;} bool emptyCandidates=false; int reads=0,candidateReads=0; std::vector<BlemishCandidate> candidates(const Image& i,int x,int y) override {touch();++candidateReads;if(emptyCandidates)return {};return {{x+i.width/2,y+i.height/2,.5f}};} std::vector<uint32_t> readArgb(const Image& i) override {touch();++reads;return std::vector<uint32_t>(static_cast<size_t>(i.width)*i.height,0xffa09080);} void uploadArgb(const Image& i,const std::vector<uint32_t>& p) override {touch();require(p.size()==static_cast<size_t>(i.width)*i.height);} void prepareMask() override {touch();}
    Image mask() override {touch();return acquire(32,32,R16F,"mask");}
    Image protection(const ProtectionRequest& q,const std::vector<float>& xyz) override {return executeProtection(*this,q,xyz);}
    uint32_t dataTexture(int,int,const std::vector<float>&) override {throw std::runtime_error("unexpected data texture");}
    void deleteData(uint32_t) override {}
    std::optional<DehazePlan> dehaze(const Image&,double) override {return {};}
    void linearFilter(const Image&) override {}
    void uploadSource(const Image&) override {}
};
BlemishRequest request(){
    BlemishRequest q{std::vector<float>(1434,.5f),{.8,.6,.9,.7},"identity","upstream",2000,3,true};
    q.xyz[10*3]=.15f;q.xyz[338*3]=.85f;return q;
}
void clean(Runtime& r,const Image& i){r.stages.clear();r.release(i);r.pool.trimTo(0);require(r.pool.bytes()==0);}
}
int main(int argc,char** argv){
    try{
        require(argc==2);const std::string test=argv[1];Runtime r(test=="zero_cache"?0:test=="small_cache"?128:64*1024*1024);
        const auto input=r.acquire(48,40,RGBA8,"source");BlemishState state;auto q=request();
        if(test=="noop"){
            q.amounts[0]=0;q.healVersion=2;require(executeBlemish(r,state,input,q).id==input.id&&r.passes.empty());
        }else if(test=="empty_candidates"){
            q.amounts[1]=0;r.emptyCandidates=true;
            require(executeBlemish(r,state,input,q).id==input.id&&r.reads==0&&state.lastCandidates.empty());
        }else if(test=="empty_mask"){
            r.data.weights.assign(32*32,0.f);bool caught=false;
            try{executeBlemish(r,state,input,q);}catch(const ResourceError&){caught=true;}require(caught&&r.passes.empty());
        }else if(test=="bounds"){
            r.data.weights.assign(32*32,0.f);r.data.weights[16*32+16]=.9f;
            const auto roi=blemishBounds(48,40,q.xyz,r.data);require(roi[2]>0&&roi[3]>0&&roi[2]<48);
            r.data.weights[16*32+16]=.4f;require(blemishBounds(48,40,q.xyz,r.data)==roi);
            int count=0;BlemishLru<int> lru;
            for(int i=0;i<4;++i)lru.get(std::to_string(i),[&]{return ++count;});
            require(lru.get("0",[&]{return ++count;})==1);lru.get("4",[&]{return ++count;});
            lru.get("1",[&]{return ++count;});require(count==6);
        }else if(test=="full"||test=="zero_cache"||test=="small_cache"||test=="half"){
            q.precise=test!="half";const auto out=executeBlemish(r,state,input,q);require(out.id!=input.id&&r.passes.back()=="skin_composite");r.release(out);require(state.lastCandidates.size()==1);
        }else if(test=="cache"){
            q.amounts[1]=0;auto out=executeBlemish(r,state,input,q);r.release(out);const int reads=r.reads,detections=r.candidateReads;
            r.stages.resetStats();out=executeBlemish(r,state,input,q);r.release(out);require(r.stages.misses().empty());
            q.amounts[0]=.43;r.stages.resetStats();out=executeBlemish(r,state,input,q);r.release(out);
            require(r.stages.misses().size()==1&&r.stages.misses().count("blemish.repaired"));require(r.reads==reads&&r.candidateReads==detections);
        }else if(test=="failure"){
            const auto out=executeBlemish(r,state,input,q);r.release(out);const int count=r.operations;
            for(int i=2;i<=count;++i){Runtime failing;BlemishState fresh;const auto src=failing.acquire(48,40,RGBA8,"source");failing.failAt=i;bool caught=false;
                try{executeBlemish(failing,fresh,src,q);}catch(const std::runtime_error&){caught=true;}require(caught);clean(failing,src);}
        }else if(test=="invalid"){
            q.amounts[0]=2;bool caught=false;try{executeBlemish(r,state,input,q);}catch(const ResourceError&){caught=true;}require(caught);
        }else throw std::runtime_error("unknown test");
        clean(r,input);return 0;
    }catch(const std::exception& e){std::cerr<<e.what()<<'\n';return 1;}
}
