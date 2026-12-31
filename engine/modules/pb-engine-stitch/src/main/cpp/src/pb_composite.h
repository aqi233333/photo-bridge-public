#pragma once

#include "pb_common.h"

namespace pbstitch {
namespace detail {

using CompositeFn = std::function<ArgbImage(const std::vector<ArgbImage>&, const std::vector<Affine>&,
                                            const CanvasPlan&, const StitchConfig&,
                                            const ProgressFn&, const CancelFn&)>;

StitchResult stitchWithCompositor(const std::vector<ArgbImage>& frames, const StitchConfig& config,
                                  const ProgressFn& progress, const CancelFn& cancel,
                                  const CompositeFn& composite);

struct FramePlacement {
    const ArgbImage* image = nullptr;
    Affine canvasToFrame;
    float gain = 1.f;
};

ArgbImage compositeTiles(
    const std::vector<FramePlacement>& placements,
    const CanvasPlan& canvas,
    const StitchConfig& config,
    ProgressFn progress,
    CancelFn cancel);

}
}
