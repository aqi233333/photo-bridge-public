#pragma once
#include "gpu_kernels.h"
#include <utility>

namespace pb::gpu {
std::pair<int, int> skinMaskSize(int width, int height);
int64_t skinMaskRequiredBytes(int width, int height);
std::vector<float> buildSkinMask(const std::vector<uint32_t>& pixels, int width, int height,
    const std::vector<float>& xyz, const std::vector<uint8_t>& classes, int classWidth, int classHeight,
    const CancelCheck& cancel = {});
}
