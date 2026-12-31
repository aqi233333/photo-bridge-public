#pragma once
#include <cstddef>
#include <cstdint>
#include <vector>
namespace pb::gpu {
std::vector<uint32_t> rgbaToArgb(const uint8_t* rgba,size_t bytes);
std::vector<uint8_t> argbToPremultipliedRgba(const std::vector<uint32_t>& argb);
}
