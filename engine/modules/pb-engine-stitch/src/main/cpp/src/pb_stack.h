#pragma once

#include "pb_common.h"

namespace pbstitch::detail {

class FrameSource;

StitchPlan planStack(const FrameSource& frames, const std::vector<ArgbImage>& working,
                     double factor, const StitchConfig& config, const ProgressFn& progress,
                     const CancelFn& cancel);

struct StackFusion {
    bool lighten = false;
    bool screen = false;
    bool multiply = false;
    bool weighted = false;
    bool normalizeExposure = false;
    bool focus = false;
    std::vector<float> gains;
};

void configureStackBlend(StackFusion* fusion, const StitchConfig& config);

StackFusion prepareStackFusion(const std::vector<ArgbImage>& frames, const std::vector<Affine>& transforms,
                               const CanvasPlan& canvas, const StitchConfig& config, const CancelFn& cancel);

StackFusion prepareStackFusion(const FrameSource& frames, const std::vector<Affine>& transforms,
                               const CanvasPlan& canvas, const StitchConfig& config, const CancelFn& cancel);

GrayImage focusMap(const ArgbImage& frame, int ox, int oy, const CancelFn& cancel);
float linearLuma(const float* rgba);
bool sampleLinearArgb(const ArgbImage& image, double x, double y, float* rgba);
void sampleFocusRgb(const ArgbImage& image, double x, double y, float* rgb);
float stackWeight(const StackFusion& fusion, float* rgba,
                  float gain, const float* reference, bool isReference);

}
