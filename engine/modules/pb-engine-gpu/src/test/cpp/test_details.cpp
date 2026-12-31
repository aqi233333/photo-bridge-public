#include "gpu_details.h"
#include "gpu_digest.h"
#include <algorithm>
#include <cmath>
#include <iostream>
#include <set>
#include <type_traits>
using namespace pb::gpu;
namespace {
struct InjectedFailure : std::runtime_error {
    InjectedFailure() : std::runtime_error("injected") {}
};
void require(bool v) {if(!v) throw std::runtime_error("details assertion failed");}
Image image(const Texture& t) {return {t.id,t.allocation.texture,t.allocation.framebuffer,t.width,t.height};}
struct Runtime final:CachedStageRuntime {
    uint32_t next=1;int operations=0,failAt=0;std::vector<std::string> passes;
    TexturePool pool;StageCache stages;
    StageCache* activeCache = &stages;
    explicit Runtime(uint64_t cacheBudget=64*1024*1024):pool(64*1024*1024,[&](int,int,int){const auto id=next++;return Allocation{id,id};},[](Allocation){}),stages(pool,cacheBudget){}
    void touch() {if(++operations==failAt) throw InjectedFailure();}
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
    std::optional<Image> lookup(const StageKey& k) override {touch();const auto id=activeCache->lookup(k);if(!id)return {};pool.retain(id);return image(pool.texture(id));}
    bool cache(const StageKey& k,const Image& i,int rank) override {
        touch();if(activeCache->contains(k))return false;pool.retain(i.id);
        try{const bool kept=activeCache->put(k,i.id,rank);if(!kept)pool.release(i.id);return kept;}catch(...){pool.release(i.id);throw;}
    }
    void prepareMask() override {touch();}
    Image mask() override {touch();return acquire(32,32,R16F,"mask");}
    Image protection(const ProtectionRequest& q,const std::vector<float>& xyz) override {return executeProtection(*this,q,xyz);}
    uint32_t dataTexture(int,int,const std::vector<float>&) override {throw std::runtime_error("unexpected data texture");}
    void deleteData(uint32_t) override {}
    std::optional<DehazePlan> dehaze(const Image&,double) override {return {};}
    void linearFilter(const Image&) override {}
    void uploadSource(const Image&) override {}
};
DetailsRequest request() {
    DetailsRequest q{std::vector<float>(478*3,.5f),.6,.7,.8,.9,.8,"identity","upstream","face",1000};
    q.xyz[10*3]=.15f;q.xyz[338*3]=.85f;return q;
}
void clean(Runtime& r,const Image& input) {r.stages.clear();r.release(input);r.pool.trimTo(0);require(r.pool.bytes()==0);}
}
int main(int argc,char** argv) {
    try {
        require(argc==2);const std::string test=argv[1];
        if(test=="digest") {
            require(sha256("")=="e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855");
            require(sha256("abc")=="ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
            require(sha256("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq")=="248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1");
            require(sha256(std::string(1000000,'a'))=="cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0");
            require(stageDigest({"a","b"})==sha256(std::string("a\0b",3)));
        } else if(test=="pins") {
            Runtime r(256);
            const auto first=r.acquire(8,8,RGBA8,"first");require(r.stages.put({"a","v","a"},first.id,9));r.retain(first);
            const auto second=r.acquire(8,8,RGBA8,"second");require(r.stages.put({"b","v","b"},second.id,0));
            require(r.pool.inUse(first.id) && r.pool.texture(first.id).leases==1);
            const auto third=r.acquire(8,8,RGBA8,"third");require(third.id!=first.id);
            r.release(first);require(!r.pool.inUse(first.id));r.release(third);r.stages.clear();r.pool.trimTo(0);require(r.pool.bytes()==0);
        } else if (test == "reuse_across_budgets") {
            Runtime r;
            const auto source = r.acquire(137, 91, RGBA8, "source");
            auto q = request();
            r.release(executeDetails(r, source, q));
            const auto expectedPasses = r.passes;
            r.stages.clear();
            const auto nextAllocation = r.next;

            StageCache zero(r.pool, 0);
            StageCache small(r.pool, 512);
            for (auto* cache : {&zero, &small}) {
                r.activeCache = cache;
                r.passes.clear();
                const auto before = r.operations;
                r.release(executeDetails(r, source, q));
                require(r.passes == expectedPasses && r.pool.inUse(source.id));
                if (cache == &zero) require(r.next == nextAllocation);
                const auto operationCount = r.operations - before;
                cache->clear();

                for (int stop = 1; stop <= operationCount; ++stop) {
                    r.failAt = r.operations + stop;
                    bool interrupted = false;
                    try {
                        r.release(executeDetails(r, source, q));
                    } catch (const InjectedFailure&) {
                        interrupted = true;
                    }
                    require(interrupted);
                    r.failAt = 0;
                    cache->clear();
                    r.pool.trimTo(source.width * source.height * 4);
                    require(r.pool.inUse(source.id) && r.pool.texture(source.id).leases == 1);
                    require(r.pool.bytes() == r.pool.texture(source.id).bytes());
                }
                r.release(executeDetails(r, source, q));
                cache->clear();
                r.activeCache = &r.stages;
            }
            clean(r, source);
        } else {
            Runtime r(test=="zero_cache"?0:test=="small_cache"?512:64*1024*1024);
            const auto input=r.acquire(128,96,RGBA8,"source");auto q=request();
            if(test=="noop") {
                q.faceAmount=0;require(executeDetails(r,input,q).id==input.id && r.passes.empty());
            } else if(test=="full" || test=="zero_cache" || test=="small_cache") {
                const auto out=executeDetails(r,input,q);require(out.id!=input.id && r.passes.back()=="skin_composite");r.release(out);
                require(std::count(r.passes.begin(),r.passes.end(),"details_polygon")==3);
            } else if(test=="cache") {
                auto out=executeDetails(r,input,q);r.release(out);r.passes.clear();r.stages.resetStats();
                out=executeDetails(r,input,q);r.release(out);require(r.stages.misses().empty());
                q.eyeClarity=.4;r.stages.resetStats();out=executeDetails(r,input,q);r.release(out);
                require(r.stages.misses().size()==2 && r.stages.misses().count("details.ec.l") && r.stages.misses().count("details.ec.r"));
            } else if(test=="failure") {
                const auto out=executeDetails(r,input,q);r.release(out);const int count=r.operations;
                for(int i=2;i<=count;++i) {
                    Runtime failing;const auto src=failing.acquire(128,96,RGBA8,"source");failing.failAt=i;bool caught=false;
                    try{executeDetails(failing,src,q);}catch(const InjectedFailure&){caught=true;}
                    require(caught);clean(failing,src);
                }
            } else if(test=="geometry") {
                const auto g=detailsGeometry(128,96,q);require(g && g->width>0 && g->height>0 && g->darkRadius>=1);
                for(size_t i=0;i<q.xyz.size();i+=3)q.xyz[i]=-1;
                q.darkCircle=0;require(!detailsGeometry(128,96,q));
            } else throw std::runtime_error("unknown test");
            clean(r,input);
        }
        return 0;
    }catch(const std::exception& error){std::cerr<<error.what()<<'\n';return 1;}
}
