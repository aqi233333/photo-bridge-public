#include "gpu_skin_mask.h"
#include <algorithm>
#include <cmath>
#include <iostream>
#include <stdexcept>
#include <string>
using namespace pb::gpu;
static void require(bool v) { if (!v) throw std::runtime_error("skin mask assertion failed"); }
static std::vector<float> mesh() {
    std::vector<float> xyz(478*3,.5f);
    constexpr int oval[]={10,338,297,332,284,251,389,356,454,323,361,288,397,365,379,378,400,377,
        152,148,176,149,150,136,172,58,132,93,234,127,162,21,54,103,67,109};
    for (int i=0;i<36;++i) {
        const double a=6.283185307179586*i/36;
        xyz[oval[i]*3]=static_cast<float>(.5+.25*std::cos(a));
        xyz[oval[i]*3+1]=static_cast<float>(.42+.28*std::sin(a));
    }
    xyz[152*3]=.5f; xyz[152*3+1]=.7f; return xyz;
}
int main(int argc,char** argv) {
    try {
        require(argc==2); const std::string name=argv[1];
        auto xyz=mesh(); std::vector<uint32_t> pixels(128*96,0xffaa9988); std::vector<uint8_t> classes(17*13,3);
        if (name=="dimensions") {
            require(skinMaskSize(900,1200)==std::make_pair(900,1200));
            require(skinMaskSize(32,32768)==std::make_pair(32,2048));
            require(skinMaskSize(4096,2048)==std::make_pair(2048,1024));
            require(skinMaskRequiredBytes(4096,2048)==int64_t(2048)*1024*48+2*1024*1024);
        } else if (name=="empty") {
            std::fill(classes.begin(),classes.end(),uint8_t{0});
            const auto weights=buildSkinMask(pixels,128,96,xyz,classes,17,13);
            require(std::all_of(weights.begin(),weights.end(),[](float f) { return f==0; }));
        } else if (name=="categories") {
            for (int category: {0,1,4,5}) {
                std::fill(classes.begin(),classes.end(),static_cast<uint8_t>(category));
                const auto weights=buildSkinMask(pixels,128,96,xyz,classes,17,13);
                require(std::all_of(weights.begin(),weights.end(),[](float f) { return f==0; }));
            }
        } else if (name=="bounded") {
            const auto weights=buildSkinMask(pixels,128,96,xyz,classes,17,13);
            require(weights.size()==pixels.size());
            require(std::all_of(weights.begin(),weights.end(),[](float f) { return std::isfinite(f) && f>=0 && f<=1; }));
            require(weights[40*128+64]>.9f); require(weights[0]==0);
        } else if (name=="invalid") {
            bool caught=false; xyz[0]=NAN;
            try { buildSkinMask(pixels,128,96,xyz,classes,17,13); } catch (const std::invalid_argument&) { caught=true; }
            require(caught); caught=false;
            try { skinMaskSize(31,32); } catch (const std::invalid_argument&) { caught=true; }
            require(caught); caught=false;
            try { buildSkinMask(pixels,127,96,mesh(),classes,17,13); } catch (const std::invalid_argument&) { caught=true; }
            require(caught);
            caught=false; classes[0]=6;
            try { buildSkinMask(pixels,128,96,mesh(),classes,17,13); } catch (const std::invalid_argument&) { caught=true; }
            require(caught);
        } else if (name=="cancel") {
            int checks=0; bool caught=false;
            try { buildSkinMask(pixels,128,96,xyz,classes,17,13,[&] { if (++checks==100) throw std::runtime_error("cancel"); }); }
            catch (const std::runtime_error&) { caught=true; }
            require(caught && checks==100);
        } else if (name=="off_image") {
            for (size_t i=0;i<xyz.size();i+=3) xyz[i]-=.5f;
            const auto weights=buildSkinMask(pixels,128,96,xyz,classes,17,13);
            require(std::all_of(weights.begin(),weights.end(),[](float f) { return std::isfinite(f) && f>=0 && f<=1; }));
        } else if (name=="determinism") {
            const auto first=buildSkinMask(pixels,128,96,xyz,classes,17,13);
            require(first==buildSkinMask(pixels,128,96,xyz,classes,17,13));
        } else throw std::runtime_error("unknown test");
        return 0;
    } catch (const std::exception& e) { std::cerr<<e.what()<<'\n'; return 1; }
}
