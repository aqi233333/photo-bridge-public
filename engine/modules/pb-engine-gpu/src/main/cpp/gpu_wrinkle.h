#pragma once
#include "gpu_details.h"
namespace pb::gpu {
struct WrinkleStageRequest {
    std::vector<float> xyz;
    std::array<double,5> amounts;
    std::string identity,upstream;
    int rank,regionVersion;
};
Image executeWrinkle(CachedStageRuntime& runtime,const Image& input,const WrinkleStageRequest& request);
}
