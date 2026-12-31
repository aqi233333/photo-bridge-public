#pragma once
#include "gpu_kernels.h"
#include <string>

namespace pb::gpu {
enum class RenderStage { Source, Skin, Blemish, Wrinkle, Details, Tone, Warp, Lut, Viewport, Sharpen };
struct RenderStep { RenderStage stage; int inputIndex; };
std::vector<RenderStep> renderSteps(const std::vector<int>& faceEffects, int lutCount,
    bool warp, bool viewport, bool sharpen);
enum ImageFormat : int { R16F=0x822D, RG16F=0x822F, RG32F=0x8230, RGBA8=0x8058, RGBA16F=0x881A, RGBA32F=0x8814 };
struct Image { int64_t id; uint32_t texture, framebuffer; int width,height; };
struct Input { std::string name; uint32_t texture; int target=0x0DE1; };
struct PassValues {
    std::vector<std::string> names;
    std::vector<int> types,counts,integers;
    std::vector<float> floats;
    PassValues& integer(const std::string& name,int value);
    PassValues& ivec2(const std::string& name,int x,int y);
    PassValues& scalar(const std::string& name,float value);
    PassValues& vec3(const std::string& name,float x,float y,float z);
    PassValues& vector(const std::string& name,const std::vector<float>& values);
    PassValues& array(const std::string& name,const std::vector<float>& values);
    PassValues& array4(const std::string& name,const std::vector<float>& values);
};
class StageRuntime {
public:
    virtual ~StageRuntime() = default;
    virtual Image acquire(int width,int height,ImageFormat format,const std::string& label)=0;
    virtual void release(const Image& image)=0;
    virtual void pass(const std::string& shader,const Image& target,const std::vector<Input>& inputs,const PassValues& values={})=0;
    virtual uint32_t dataTexture(int width,int height,const std::vector<float>& rgba)=0;
    virtual void deleteData(uint32_t texture)=0;
    virtual std::optional<DehazePlan> dehaze(const Image& small,double strength)=0;
    virtual void checkpoint()=0;
    virtual void linearFilter(const Image& source)=0;
    virtual void uploadSource(const Image& target)=0;
};
Image executeToneChain(StageRuntime& runtime,const Image& source,const std::vector<double>& tone,bool floatSmall);
Image executeUsm(StageRuntime& runtime,const Image& source,double sharpen);
struct ViewportRequest {
    int baseWidth,baseHeight,width,height,turns;
    bool flipH,flipV;
    double left,top,right,bottom;
};
std::array<float,6> viewportInverse(const Image& source,const ViewportRequest& viewport);
Image executeViewport(StageRuntime& runtime,const Image& source,const ViewportRequest& viewport);
struct WarpRegion { double left,top,width,height; int columns,rows; };
Image executeWarp(StageRuntime& runtime,const Image& source,uint32_t atlas,int baseWidth,int baseHeight,const std::vector<WarpRegion>& regions);
Image executeLut(StageRuntime& runtime,const Image& source,uint32_t table,int size,double amount);
struct ProtectionRequest { int roiX,roiY,width,height,imageWidth,imageHeight; };
struct ProtectionGeometry { int radius; std::vector<float> polygons,ranges,bounds; };
ProtectionGeometry protectionGeometry(const ProtectionRequest& request,const std::vector<float>& coordinates);
Image executeProtection(StageRuntime& runtime,const ProtectionRequest& request,const std::vector<float>& coordinates);
Image executeSourceUpload(StageRuntime& runtime,int width,int height,bool premultiplied,const std::string& label);
}
