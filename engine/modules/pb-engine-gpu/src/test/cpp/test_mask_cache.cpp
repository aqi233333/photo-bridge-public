#include "gpu_mask_cache.h"

#include <stdexcept>

int main() {
    using namespace pb::gpu;
    MaskCache cache(2 * sizeof(float));
    auto build = [] { return MaskData{1, 1, {.5f}}; };
    auto fail = []() -> MaskData { throw std::runtime_error("Unexpected cache miss"); };
    auto first = cache.get("first", build);
    auto second = cache.get("second", build);
    if (cache.get("first", fail) != first) return 1;
    cache.get("third", build);
    if (cache.get("first", fail) != first || cache.get("second", build) == second) return 2;
    auto large = cache.get("large", [] { return MaskData{3, 1, {0.f, .5f, 1.f}}; });
    if (cache.size() != 0 || cache.bytes() != 0 || large->weights[2] != 1.f || second->weights[0] != .5f) return 3;
    try {
        cache.get("failed", fail);
        return 4;
    } catch (const std::runtime_error&) {
        return cache.size() != 0;
    }
}
