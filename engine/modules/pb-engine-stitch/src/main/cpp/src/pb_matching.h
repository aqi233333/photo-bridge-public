#pragma once

#include "pb_features.h"

namespace pbstitch {
namespace detail {

struct Match {
    int movingIndex = 0;
    int referenceIndex = 0;
    int distance = 0;
};

std::vector<Match> matchKeypoints(
    const std::vector<Keypoint>& reference,
    const std::vector<Keypoint>& moving,
    float ratio,
    int words);

}
}
