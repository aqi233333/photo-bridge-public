#pragma once

#include "pb_frame_source.h"

namespace pbstitch::detail {

constexpr int kMaxAstroBatch = 64;

inline bool isAstro(StitchMode mode) {
    return mode == StitchMode::LunarStack || mode == StitchMode::StarStack;
}

inline bool frameRejected(const CanvasPlan& canvas, size_t index) {
    return index < 64 && (canvas.rejectedMask & (uint64_t{1} << index)) != 0;
}

StitchPlan planAstro(const FrameSource& frames, const StitchConfig& config,
                    const ProgressFn& progress, const CancelFn& cancel);

std::optional<Affine> refineAstroDisk(const ArgbImage& reference, const ArgbImage& moving,
                                     const Affine& initial, Pt center, double radius,
                                     const StitchConfig& config, AlignStats& stats, const CancelFn& cancel);

std::vector<size_t> astroInputs(const FrameSource& frames, const std::vector<Affine>& transforms,
                                const CanvasPlan& canvas);
ArgbImage compositeAstroCpu(const FrameSource& frames, const std::vector<Affine>& transforms,
                           const CanvasPlan& canvas, const StitchConfig& config,
                           const ProgressFn& progress, const CancelFn& cancel);

}
