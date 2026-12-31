#include "pb_stack.h"
#include "pb_astro.h"

namespace pbstitch::detail {
namespace {

void unpackLinear(uint32_t pixel, float* rgba) {
    rgba[0] = srgbToLinear8((pixel >> 16) & 255);
    rgba[1] = srgbToLinear8((pixel >> 8) & 255);
    rgba[2] = srgbToLinear8(pixel & 255);
    rgba[3] = (pixel >> 24) / 255.0f;
}

bool wellExposed(const float* rgba) {
    return rgba[3] > 0.75f && linearLuma(rgba) > 0.015f &&
           std::max({rgba[0], rgba[1], rgba[2]}) < 0.95f;
}

float exposureGain(const ArgbImage& reference, const ArgbImage& moving, const Affine& inverse,
                   const CancelFn& cancel) {
    std::vector<float> ratios;
    const int stepX = std::max(1, reference.width / 96);
    const int stepY = std::max(1, reference.height / 96);
    for (int y = stepY / 2; y < reference.height; y += stepY) {
        if (cancel && cancel()) throw std::runtime_error(kErrCancelled);
        for (int x = stepX / 2; x < reference.width; x += stepX) {
            float target[4], source[4];
            unpackLinear(reference.argb[size_t(y) * reference.width + x], target);
            if (!wellExposed(target)) continue;
            double sx, sy;
            inverse.map(x + 0.5, y + 0.5, &sx, &sy);
            if (!sampleLinearArgb(moving, sx, sy, source) || !wellExposed(source)) continue;
            ratios.push_back(linearLuma(target) / linearLuma(source));
        }
    }
    if (ratios.size() < 32) throw std::runtime_error(kErrExposureOverlap);
    const auto mid = ratios.begin() + ratios.size() / 2;
    std::nth_element(ratios.begin(), mid, ratios.end());
    if (*mid < 1.f / 16 || *mid > 16.f) throw std::runtime_error(kErrExposureOverlap);
    return *mid;
}

}

GrayImage focusMap(const ArgbImage& frame, int ox, int oy, const CancelFn& cancel) {
    GrayImage map((frame.width+ox%8+7)/8, (frame.height+oy%8+7)/8);
    auto luma = [&](int x, int y) {
        const auto p = frame.argb[size_t(clampi(y,0,frame.height-1))*frame.width+clampi(x,0,frame.width-1)];
        return float(2*((p>>16)&255)+5*((p>>8)&255)+(p&255))/8;
    };
    for (int j = 0; j < map.h; ++j) {
        if (cancel && cancel()) throw std::runtime_error(kErrCancelled);
        for (int i = 0; i < map.w; ++i) {
            float energy = 0;
            for (int y = j*8-oy%8; y < j*8-oy%8+8; y += 2)
                for (int x = i*8-ox%8; x < i*8-ox%8+8; x += 2) {
                    const float d = 4*luma(x,y)-luma(x-2,y)-luma(x+2,y)-luma(x,y-2)-luma(x,y+2);
                    energy += d*d;
                }
            map.at(i,j) = energy/16;
        }
    }
    for (int pass = 0; pass < 5; ++pass) map = blur3x3(map);
    for (float& v : map.v) {
        const float t = v/(v+1500.f);
        v = 0.001f + 512*t*t*t*t;
    }
    for (int pass = 0; pass < 4; ++pass) map = blur3x3(map);
    return map;
}
float linearLuma(const float* rgba) {
    return 0.2126f * rgba[0] + 0.7152f * rgba[1] + 0.0722f * rgba[2];
}

bool sampleLinearArgb(const ArgbImage& frame, double x, double y, float* rgba) {
    if (x < 0 || y < 0 || x >= frame.width || y >= frame.height) return false;
    const double sx = clampd(x - 0.5, 0, frame.width - 1);
    const double sy = clampd(y - 0.5, 0, frame.height - 1);
    const int ix = int(sx), iy = int(sy);
    const int nx = std::min(ix + 1, frame.width - 1);
    const int ny = std::min(iy + 1, frame.height - 1);
    if (sx == ix && sy == iy) {
        unpackLinear(frame.argb[size_t(iy) * frame.width + ix], rgba);
        return true;
    }
    float a[4], b[4], c[4], d[4];
    unpackLinear(frame.argb[size_t(iy) * frame.width + ix], a);
    unpackLinear(frame.argb[size_t(iy) * frame.width + nx], b);
    unpackLinear(frame.argb[size_t(ny) * frame.width + ix], c);
    unpackLinear(frame.argb[size_t(ny) * frame.width + nx], d);
    const float fx = float(sx - ix), fy = float(sy - iy);
    for (int channel = 0; channel < 4; ++channel) {
        const float top = a[channel] + (b[channel] - a[channel]) * fx;
        const float bottom = c[channel] + (d[channel] - c[channel]) * fx;
        rgba[channel] = top + (bottom - top) * fy;
    }
    return true;
}

void sampleFocusRgb(const ArgbImage& frame, double x, double y, float* rgb) {
    const double sx = clampd(x - 0.5, 0, frame.width - 1);
    const double sy = clampd(y - 0.5, 0, frame.height - 1);
    const int ix = int(sx), iy = int(sy);
    const auto cubicWeights = [](float t) -> std::array<float, 4> {
        const float t2 = t * t;
        const float t3 = t2 * t;
        return {-0.5f * t + t2 - 0.5f * t3, 1.f - 2.5f * t2 + 1.5f * t3,
                0.5f * t + 2.f * t2 - 1.5f * t3, -0.5f * t2 + 0.5f * t3};
    };
    const auto wx = cubicWeights(float(sx - ix));
    const auto wy = cubicWeights(float(sy - iy));
    std::array<float, 3> sum{};
    std::array<float, 3> lo{1, 1, 1}, hi{};
    for (int row = 0; row < 4; ++row) {
        const auto offset = size_t(clampi(iy + row - 1, 0, frame.height - 1)) * frame.width;
        for (int col = 0; col < 4; ++col) {
            const auto pixel = frame.argb[offset + clampi(ix + col - 1, 0, frame.width - 1)];
            float color[4];
            unpackLinear(pixel, color);
            for (int c = 0; c < 3; ++c) {
                sum[c] += color[c] * wx[col] * wy[row];
                if (row >= 1 && row <= 2 && col >= 1 && col <= 2) {
                    lo[c] = std::min(lo[c], color[c]);
                    hi[c] = std::max(hi[c], color[c]);
                }
            }
        }
    }
    for (int c = 0; c < 3; ++c) rgb[c] = clampf(sum[c], lo[c], hi[c]);
}

void configureStackBlend(StackFusion* fusion, const StitchConfig& config) {
    if (config.mode == StitchMode::MultiExposure) {
        switch (config.exposureBlend) {
            case ExposureBlend::Lighten:
                fusion->lighten = true;
                break;
            case ExposureBlend::Screen:
                fusion->screen = true;
                fusion->normalizeExposure = true;
                break;
            case ExposureBlend::Multiply:
                fusion->multiply = true;
                fusion->normalizeExposure = true;
                break;
            case ExposureBlend::Weighted65_35:
                fusion->weighted = true;
                fusion->normalizeExposure = true;
                break;
            default:
                fusion->normalizeExposure = true;
                break;
        }
    }
    fusion->focus = config.mode == StitchMode::FocusStack;
}

StackFusion prepareStackFusion(const std::vector<ArgbImage>& frames, const std::vector<Affine>& transforms,
                               const CanvasPlan& canvas, const StitchConfig& config, const CancelFn& cancel) {
    return prepareStackFusion(MemoryFrameSource(frames), transforms, canvas, config, cancel);
}

StackFusion prepareStackFusion(const FrameSource& frames, const std::vector<Affine>& transforms,
                               const CanvasPlan& canvas, const StitchConfig& config, const CancelFn& cancel) {
    StackFusion fusion;
    if (config.mode == StitchMode::Panorama) return fusion;
    if (canvas.referenceIndex < 0 || size_t(canvas.referenceIndex) >= frames.count() ||
        transforms.size() != frames.count()) throw std::runtime_error(kErrGeometryInvalid);
    const auto referenceSize = frames.dimensions(canvas.referenceIndex);
    if (canvas.width != referenceSize.width || canvas.height != referenceSize.height ||
        canvas.offsetX != 0 || canvas.offsetY != 0) throw std::runtime_error(kErrGeometryInvalid);

    configureStackBlend(&fusion, config);
    fusion.gains.assign(frames.count(), 1.f);
    if (fusion.normalizeExposure) {
        const auto reference = frames.full(canvas.referenceIndex);
        for (size_t i = 0; i < frames.count(); ++i) {
            if (i == size_t(canvas.referenceIndex)) continue;
            fusion.gains[i] = exposureGain(*reference, *frames.full(i), transforms[i].inverse(), cancel);
        }
    }
    return fusion;
}

float stackWeight(const StackFusion& fusion, float* rgba,
                  float gain, const float* reference, bool isReference) {

    const float luma = linearLuma(rgba);
    float weight = 1.f;
    if (fusion.normalizeExposure) {
        const float maximum = std::max({rgba[0], rgba[1], rgba[2]});
        weight = clampf(luma / 0.04f, 0, 1) * clampf((1.f - maximum) / 0.10f, 0, 1);
        for (int c = 0; c < 3; ++c) rgba[c] *= gain;
    }
    if (!isReference && !fusion.lighten && wellExposed(reference)) {
        const float baseline = linearLuma(reference);
        const float limit = 0.045f + 0.18f * baseline;
        const float delta = std::abs(linearLuma(rgba) - baseline);
        weight *= clampf((2.f * limit - delta) / limit, 0, 1);
    }
    return weight;
}

}
