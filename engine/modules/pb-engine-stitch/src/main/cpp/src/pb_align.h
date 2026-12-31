#pragma once

#include "pb_common.h"

namespace pbstitch {
namespace detail {

struct InlierPoints {
    std::vector<Pt> reference;
    std::vector<Pt> moving;
};

AlignResult estimateAffineWithInliers(
    const ArgbImage& reference,
    const ArgbImage& moving,
    const AlignConfig& config,
    InlierPoints* inliers);

}
}
