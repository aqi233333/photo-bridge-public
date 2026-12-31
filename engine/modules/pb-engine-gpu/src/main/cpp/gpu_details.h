#pragma once
#include "gpu_pipeline.h"
#include "gpu_resources.h"
#include "gpu_mask_cache.h"
#include <variant>
namespace pb::gpu {
using KeyPart=std::variant<std::string,int,float,double,bool>;
class CachedStageRuntime:public StageRuntime {
public:
    virtual StageKey key(const std::string& id,const std::vector<KeyPart>& parts)=0;
    virtual std::optional<Image> lookup(const StageKey& key)=0;
    virtual bool cache(const StageKey& key,const Image& image,int rank)=0;
    virtual void retain(const Image& image)=0;
    virtual bool contains(const StageKey&) { return false; }
    virtual const MaskData& maskData() { throw std::logic_error("Mask data unavailable"); }
    virtual std::array<int,2> maskShape() { const auto& m=maskData();return {m.width,m.height}; }
    virtual std::vector<uint32_t> readArgb(const Image&) { throw std::logic_error("ARGB readback unavailable"); }
    virtual void uploadArgb(const Image&,const std::vector<uint32_t>&) { throw std::logic_error("ARGB upload unavailable"); }
    virtual std::vector<BlemishCandidate> candidates(const Image&,int,int) { throw std::logic_error("Candidate readback unavailable"); }
    virtual void prepareMask()=0;
    virtual Image mask()=0;
    virtual Image protection(const ProtectionRequest& request,const std::vector<float>& xyz)=0;
};
struct DetailsRequest {
    std::vector<float> xyz;
    double darkCircle,teeth,sclera,eyeClarity,faceAmount;
    std::string identity,upstream,faceId;
    int rank;
};
struct DetailsGeometry { int x,y,width,height,darkRadius,clarityRadius; float faceWidth; };
std::optional<DetailsGeometry> detailsGeometry(int width,int height,const DetailsRequest& request);
Image executeDetails(CachedStageRuntime& runtime,const Image& input,const DetailsRequest& request);
}
