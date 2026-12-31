#pragma once
#include "gpu_details.h"
#include <deque>
#include <functional>
namespace pb::gpu {
struct SkinRequest {
    std::vector<float> xyz;
    std::array<double,10> amounts;
    std::string identity,upstream,faceId;
    int rank;
};
class SkinBoundsCache {
    std::deque<std::pair<std::string,std::array<int,4>>> entries_;
public:
    std::array<int,4> get(const std::string& key,const std::function<std::array<int,4>()>& build);
};
std::array<int,4> skinBounds(int width,int height,const std::vector<float>& xyz,const MaskData& mask,const std::function<void()>& checkpoint);
Image executeSkin(CachedStageRuntime& runtime,SkinBoundsCache& bounds,const Image& input,const SkinRequest& request);
}
