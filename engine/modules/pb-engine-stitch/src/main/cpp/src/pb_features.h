#pragma once

#include "pb_common.h"

#include <array>

namespace pbstitch {
namespace detail {

struct Keypoint {
    float x = 0.0f;
    float y = 0.0f;
    float angle = 0.0f;
    float score = 0.0f;
    int level = 0;
    std::array<uint64_t, 8> desc{};
};

std::vector<Keypoint> detectAndDescribe(const std::vector<GrayImage>& pyramid, const AlignConfig& config);

int descriptorDistance(const Keypoint& a, const Keypoint& b, int words);

}
}
