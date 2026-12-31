#pragma once

#include "pb_common.h"

namespace pbstitch {
namespace detail {

struct AffineFit {
    Affine model;
    std::vector<int> inliers;
};

std::optional<AffineFit> ransacAffine(
    const std::vector<Pt>& src,
    const std::vector<Pt>& dst,
    const AlignConfig& config,
    double thresholdPx);

}
}
