#include "gpu_mask_cache.h"
#include <cmath>
#include <stdexcept>
namespace pb::gpu {
std::shared_ptr<const MaskData> MaskCache::get(const std::string& key, const std::function<MaskData()>& build) {
    for (auto it = entries_.begin(); it != entries_.end(); ++it) {
        if (it->key != key) continue;
        entries_.splice(entries_.end(), entries_, it);
        return it->data;
    }
    auto value = build();
    if (value.width < 1 || value.height < 1 || value.width > 4096 || value.height > 4096 ||
        value.weights.size() != static_cast<size_t>(value.width) * value.height) {
        throw std::invalid_argument("Invalid skin mask shape");
    }
    for (float weight : value.weights) {
        if (!std::isfinite(weight) || weight < 0 || weight > 1)
            throw std::invalid_argument("Invalid skin mask weight");
    }
    auto data = std::make_shared<const MaskData>(std::move(value));
    const uint64_t bytes = data->weights.size() * sizeof(float);
    entries_.push_back({key, data, bytes});
    bytes_ += bytes;
    while (bytes_ > budget_) {
        bytes_ -= entries_.front().bytes;
        entries_.pop_front();
    }
    return data;
}
}
