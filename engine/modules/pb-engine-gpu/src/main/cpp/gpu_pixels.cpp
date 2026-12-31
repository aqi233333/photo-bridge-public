#include "gpu_pixels.h"
#include <stdexcept>
namespace pb::gpu {
std::vector<uint32_t> rgbaToArgb(const uint8_t* rgba,size_t bytes){
    if(bytes%4||(!rgba&&bytes))throw std::invalid_argument("Invalid RGBA packet");
    std::vector<uint32_t> out(bytes/4);
    for(size_t i=0;i<out.size();++i){const auto* p=rgba+i*4;out[i]=(uint32_t(p[3])<<24)|(uint32_t(p[0])<<16)|(uint32_t(p[1])<<8)|p[2];}
    return out;
}
std::vector<uint8_t> argbToPremultipliedRgba(const std::vector<uint32_t>& argb){
    if(argb.size()>SIZE_MAX/4)throw std::invalid_argument("ARGB packet too large");
    std::vector<uint8_t> out(argb.size()*4);
    for(size_t i=0;i<argb.size();++i){const uint32_t p=argb[i],a=p>>24;
        auto channel=[&](int shift){const uint32_t t=((p>>shift)&255)*a+128;return static_cast<uint8_t>((t+(t>>8))>>8);};
        out[i*4]=channel(16);out[i*4+1]=channel(8);out[i*4+2]=channel(0);out[i*4+3]=static_cast<uint8_t>(a);
    }
    return out;
}
}
