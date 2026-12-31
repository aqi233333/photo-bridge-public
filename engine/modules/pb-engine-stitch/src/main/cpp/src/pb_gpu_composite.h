#pragma once

#include "pbstitch/stitch.h"

#include <stdexcept>

namespace pbstitch::detail {

class FrameSource;
class FrameRegionSource;
struct StackFusion;

struct GpuTile {
    int x, y, width, height, stride;
    const uint32_t* firstRow;
};
using GpuTileSink = std::function<void(const GpuTile&, const CancelFn&)>;
ArgbImage compositeAstroGpu(const FrameSource& frames, const std::vector<Affine>& transforms,
                           const CanvasPlan& canvas, const StitchConfig& config,
                           const ProgressFn& progress, const CancelFn& cancel, const GpuTileSink& sink = {});

ArgbImage compositeRegionsGpu(const FrameRegionSource& source, const std::vector<Affine>& transforms,
                              const CanvasPlan& canvas, const StitchConfig& config, const StackFusion& fusion,
                              const ProgressFn& progress, const CancelFn& cancel, const GpuTileSink& sink);

class GpuUnavailable : public std::runtime_error {
public:
    using std::runtime_error::runtime_error;
};

ArgbImage compositeGpu(const std::vector<ArgbImage>& frames, const std::vector<Affine>& transforms,
                       const CanvasPlan& canvas, const StitchConfig& config,
                       const ProgressFn& progress, const CancelFn& cancel, const GpuTileSink& sink = {});

}
