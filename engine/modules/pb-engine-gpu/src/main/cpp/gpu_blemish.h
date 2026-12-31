#pragma once
#include "gpu_skin.h"
#include <list>
namespace pb::gpu {
template<class T> class BlemishLru {
    std::list<std::pair<std::string,T>> entries_;
public:
    template<class Build> const T& get(const std::string& key,Build&& build){
        for(auto it=entries_.begin();it!=entries_.end();++it)if(it->first==key){entries_.splice(entries_.end(),entries_,it);return entries_.back().second;}
        auto value=build();entries_.emplace_back(key,std::move(value));if(entries_.size()>4)entries_.pop_front();return entries_.back().second;
    }
};
struct BlemishRepairInputs {std::vector<uint32_t> pixels;std::vector<uint8_t> protect;std::vector<float> skin;};
struct BlemishState {
    SkinBoundsCache bounds;
    BlemishLru<std::vector<BlemishCandidate>> candidates;
    BlemishLru<BlemishRepairInputs> inputs;
    std::vector<BlemishCandidate> lastCandidates;
};
struct BlemishRequest {
    std::vector<float> xyz;
    std::array<double,4> amounts;
    std::string identity,upstream;
    int rank,healVersion;
    bool precise;
};
std::array<int,4> blemishBounds(int width,int height,const std::vector<float>& xyz,const MaskData& mask,const CancelCheck& checkpoint={});
Image executeBlemish(CachedStageRuntime& runtime,BlemishState& state,const Image& input,const BlemishRequest& request);
}
