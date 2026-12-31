#include "gpu_pipeline.h"
#include <algorithm>
#include <cmath>
#include <iostream>
#include <map>
#include <set>
#include <stdexcept>
using namespace pb::gpu;
namespace {
void require(bool value) { if (!value) throw std::runtime_error("pipeline assertion failed"); }
std::vector<double> tone(bool full=false) {
    std::vector<double> values(TONE_WIRE_SIZE); values[4]=values[5]=values[7]=1;
    for (int c = 0; c < 4; ++c)
        for (int i = 0; i < CURVE_LUT_SIZE; ++i)
            values[TONE_CURVE_START + c * CURVE_LUT_SIZE + i] = static_cast<double>(i) / (CURVE_LUT_SIZE - 1);
    if (full) { values[11]=-20; values[12]=30; values[14]=50; values[15]=40; values[17]=70; values[18]=50; }
    return values;
}
const Image source{999,999,999,320,240};
struct Runtime final:StageRuntime {
    int operations=0,failAt=0,next=1; bool haze=true;
    std::map<int64_t,Image> leased; std::set<uint32_t> tables;
    std::vector<std::string> passes; std::map<std::string,ImageFormat> formats;
    PassValues lastValues; std::vector<Input> lastInputs;
    bool cleanupError=false;
    std::vector<int64_t> uploads;
    void touch() { if (++operations==failAt) throw std::runtime_error("injected failure"); }
    Image acquire(int w,int h,ImageFormat format,const std::string& label) override {
        touch(); const int id=next++; Image image{id,static_cast<uint32_t>(id),static_cast<uint32_t>(id),w,h};
        leased.emplace(id,image); formats[label]=format; return image;
    }
    void release(const Image& image) override { if (leased.erase(image.id)!=1) cleanupError=true; }
    void pass(const std::string& shader,const Image& target,const std::vector<Input>& inputs,const PassValues& values) override {
        touch(); require(leased.count(target.id)==1);
        for (const auto& input:inputs) require(input.texture==source.texture || leased.count(input.texture)==1 || tables.count(input.texture)==1);
        passes.push_back(shader);
        lastValues=values; lastInputs=inputs;
    }
    uint32_t dataTexture(int w,int h,const std::vector<float>& rgba) override {
        touch(); require(rgba.size()==static_cast<size_t>(w)*h*4); const auto id=static_cast<uint32_t>(next++); tables.insert(id); return id;
    }
    void deleteData(uint32_t texture) override { if (tables.erase(texture)!=1) cleanupError=true; }
    std::optional<DehazePlan> dehaze(const Image&,double) override {
        touch(); return haze?std::optional<DehazePlan>{{.8f,.8f,.8f,.5f,.8f,.4f}}:std::nullopt;
    }
    void checkpoint() override { touch(); }
    void linearFilter(const Image&) override { touch(); }
    void uploadSource(const Image& target) override { touch(); require(leased.count(target.id)==1); uploads.push_back(target.id); }
};
void done(Runtime& r,const Image& image) { require(r.leased.size()==1 && r.tables.empty() && !r.cleanupError); r.release(image); require(r.leased.empty()); }
}
int main(int argc,char** argv) {
    try {
        require(argc==2); const std::string name=argv[1]; Runtime r;
        if (name=="neutral") {
            const auto out=executeToneChain(r,source,tone(),true);
            require(r.passes==std::vector<std::string>{"tone_apply","tone_color"});
            require(r.formats["tone_out"]==RGBA8 && r.formats["tone_color"]==RGBA8); done(r,out);
        } else if (name=="full") {
            const auto out=executeToneChain(r,source,tone(true),true);
            require(r.passes.front()=="tone_denoise" && r.passes.back()=="tone_color");
            const auto apply=std::find(r.passes.begin(),r.passes.end(),"tone_apply");
            const auto gain=std::find(r.passes.begin(),r.passes.end(),"tone_local_gain");
            const auto lift=std::find(r.passes.begin(),r.passes.end(),"tone_lift_gain");
            require(apply<gain && gain<lift); require(r.passes.size()==22);
            require(r.formats["tone_dehaze_small"]==RGBA32F); done(r,out);
        } else if (name=="half") {
            const auto out=executeToneChain(r,source,tone(true),false);
            require(r.formats["tone_dehaze_small"]==RGBA16F); done(r,out);
        } else if (name=="no_haze") {
            r.haze=false; const auto out=executeToneChain(r,source,tone(true),true);
            require(std::find(r.passes.begin(),r.passes.end(),"tone_dehaze_tx")==r.passes.end()); done(r,out);
        } else if (name=="failure_cleanup") {
            const auto output=executeToneChain(r,source,tone(true),true); const int count=r.operations; done(r,output);
            for (int operation=1;operation<=count;++operation) {
                Runtime failing; failing.failAt=operation; bool caught=false;
                try { executeToneChain(failing,source,tone(true),true); } catch (const std::runtime_error&) { caught=true; }
                require(caught && failing.leased.empty() && failing.tables.empty() && !failing.cleanupError);
            }
        } else if (name=="usm") {
            const auto out=executeUsm(r,source,100);
            require(r.passes==std::vector<std::string>{"usm_luma","usm_blur","usm_blur","usm_composite"});
            require(r.formats["usm_out"]==RGBA8); done(r,out);
        } else if (name=="usm_failure") {
            const auto output=executeUsm(r,source,70); const int count=r.operations; done(r,output);
            for (int operation=1;operation<=count;++operation) {
                Runtime failing; failing.failAt=operation; bool caught=false;
                try { executeUsm(failing,source,70); } catch (const std::runtime_error&) { caught=true; }
                require(caught && failing.leased.empty() && failing.tables.empty() && !failing.cleanupError);
            }
        } else if (name=="viewport") {
            ViewportRequest v{640,480,160,120,0,false,false,0,0,1,1};
            require(viewportInverse(source,v)==std::array<float,6>{2,0,0,2,0,0});
            v.turns=1; v.width=120; v.height=160;
            require(viewportInverse(source,v)==std::array<float,6>{0,2,-2,0,0,240});
            for (int turns=0;turns<4;++turns) for (bool flipH:{false,true}) for (bool flipV:{false,true}) {
                v.turns=turns; v.flipH=flipH; v.flipV=flipV;
                const auto inverse=viewportInverse(source,v);
                const float x=inverse[0]*v.width/2+inverse[1]*v.height/2+inverse[4];
                const float y=inverse[2]*v.width/2+inverse[3]*v.height/2+inverse[5];
                require(std::abs(x-160)<1e-4f && std::abs(y-120)<1e-4f);
            }
            const auto out=executeViewport(r,source,v); require(out.width==v.width && out.height==v.height); done(r,out);
        } else if (name=="viewport_crop") {
            ViewportRequest v{640,480,160,120,0,false,false,.1,.1,.9,.9};
            const auto inverse=viewportInverse(source,v);
            require(std::abs(inverse[0]-1.6f)<1e-6f && std::abs(inverse[3]-1.6f)<1e-6f && inverse[4]==32 && inverse[5]==24);
            v={100,100,100,100,0,false,false,.29,0,.58,1};
            const Image image{999,999,999,100,100}; const auto aligned=viewportInverse(image,v);
            require(aligned[0]==.29f && aligned[4]==29);
        } else if (name=="lut") {
            r.tables.insert(800); const auto out=executeLut(r,source,800,17,.6); r.tables.erase(800);
            require(r.lastInputs[1].target==0x806F && r.passes==std::vector<std::string>{"lut_apply"}); done(r,out);
            require(executeLut(r,source,0,0,0).id==source.id && r.leased.empty());
        } else if (name=="warp") {
            r.tables.insert(800); const auto out=executeWarp(r,source,800,640,480,{{10,20,80,120,9,13},{100,50,200,160,11,17}}); r.tables.erase(800);
            require(r.lastInputs[1].target==0x0DE1 && r.passes==std::vector<std::string>{"warp_apply"});
            require(r.lastValues.integers[0]==2 && r.lastValues.floats[0]==10 && r.lastValues.floats[4]==100);
            require(r.lastValues.floats[34]==10 && r.lastValues.floats[35]==10); done(r,out);
        } else if (name=="geometry_failure") {
            for (int stage=0;stage<3;++stage) {
                auto run=[&](Runtime& runtime) {
                    runtime.tables.insert(800);
                    if (stage==0) return executeLut(runtime,source,800,17,.6);
                    if (stage==1) return executeWarp(runtime,source,800,640,480,{{0,0,80,80,9,9}});
                    return executeViewport(runtime,source,{640,480,160,120,0,false,false,0,0,1,1});
                };
                Runtime success; const auto out=run(success); const int operations=success.operations; success.tables.erase(800); done(success,out);
                for (int operation=1;operation<=operations;++operation) {
                    Runtime failing; failing.failAt=operation; bool caught=false;
                    try { run(failing); } catch (const std::runtime_error&) { caught=true; }
                    require(caught && failing.leased.empty() && !failing.cleanupError);
                }
            }
        } else if (name=="protection_geometry") {
            ProtectionRequest request{10,20,600,600,800,800};
            std::vector<float> xyz(478*3,.5f); xyz[10*3]=0; xyz[338*3]=1;
            const auto g=protectionGeometry(request,xyz);
            require(g.radius==4 && g.polygons.size()==128 && g.ranges.size()==12 && g.bounds.size()==24);
            require(g.polygons[0]==389.5f && g.polygons[1]==379.5f);
            require(g.ranges[0]==0 && g.ranges[1]==6 && g.ranges[8]==32 && g.ranges[9]==12);
            require(g.bounds[0]==389 && g.bounds[1]==379 && g.bounds[2]==390 && g.bounds[3]==380);
            for (size_t i=88;i<128;++i) require(g.polygons[i]==0);
            const auto empty=protectionGeometry(request,{});
            require(empty.radius==1 && std::all_of(empty.polygons.begin(),empty.polygons.end(),[](float x) { return x==0; }));
        } else if (name=="protection") {
            const auto out=executeProtection(r,{10,20,96,72,800,600},std::vector<float>(478*3,.5f));
            require(r.passes==std::vector<std::string>{"protect_hard","protect_blur","protect_combine"});
            require(r.formats["protect_hard"]==R16F && r.formats["protect_out"]==R16F); done(r,out);
        } else if (name=="protection_failure") {
            const auto xyz=std::vector<float>(478*3,.5f); const ProtectionRequest request{0,0,64,64,800,600};
            const auto out=executeProtection(r,request,xyz); const int count=r.operations; done(r,out);
            for (int i=1;i<=count;++i) {
                Runtime failing; failing.failAt=i; bool caught=false;
                try { executeProtection(failing,request,xyz); } catch (const std::runtime_error&) { caught=true; }
                require(caught && failing.leased.empty() && !failing.cleanupError);
            }
            bool caught=false;
            try { protectionGeometry({0,0,0,64,800,600},xyz); } catch (const std::invalid_argument&) { caught=true; }
            require(caught);
        } else if (name=="upload") {
            const auto out=executeSourceUpload(r,137,91,false,"source");
            require(r.passes.empty() && r.uploads==std::vector<int64_t>{out.id}); done(r,out);
            Runtime alpha; const auto straight=executeSourceUpload(alpha,137,91,true,"source");
            require(alpha.passes==std::vector<std::string>{"upload_unpremultiply"} && alpha.uploads.size()==1 && alpha.uploads[0]!=straight.id);
            done(alpha,straight);
        } else if (name=="upload_failure") {
            for (bool premultiplied:{false,true}) {
                Runtime good; const auto out=executeSourceUpload(good,137,91,premultiplied,"source"); const int count=good.operations; done(good,out);
                for (int i=1;i<=count;++i) {
                    Runtime failing; failing.failAt=i; bool caught=false;
                    try { executeSourceUpload(failing,137,91,premultiplied,"source"); } catch (const std::runtime_error&) { caught=true; }
                    require(caught && failing.leased.empty() && !failing.cleanupError);
                }
            }
        } else if (name=="render_graph") {
            using S = RenderStage;
            const auto steps = renderSteps({0, 9, 2}, 2, true, true, true);
            const std::vector<RenderStep> expected{
                {S::Source,-1}, {S::Skin,1}, {S::Details,1}, {S::Blemish,2}, {S::Tone,-1},
                {S::Warp,-1}, {S::Lut,0}, {S::Lut,1}, {S::Sharpen,-1}, {S::Viewport,-1}
            };
            require(steps.size() == expected.size());
            for (size_t i = 0; i < steps.size(); ++i)
                require(steps[i].stage == expected[i].stage && steps[i].inputIndex == expected[i].inputIndex);
            const auto flat = renderSteps({}, 1, false, false, true);
            require(flat.size() == 4 && flat[2].stage == S::Sharpen && flat[3].stage == S::Lut);
        } else if (name=="invalid") {
            auto values=tone(); values.pop_back(); bool caught=false;
            try { executeToneChain(r,source,values,true); } catch (const std::invalid_argument&) { caught=true; }
            require(caught && r.operations==0); values=tone(); values[0]=NAN; caught=false;
            try { executeToneChain(r,source,values,true); } catch (const std::invalid_argument&) { caught=true; }
            require(caught && r.operations==0);
        } else throw std::runtime_error("unknown test");
        return 0;
    } catch (const std::exception& error) { std::cerr<<error.what()<<'\n'; return 1; }
}
