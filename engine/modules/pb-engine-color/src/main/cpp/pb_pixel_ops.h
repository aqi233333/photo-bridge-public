#pragma once
#include <algorithm>
#include <cmath>

namespace pb {

struct Params {
    double exposure = 0, temperature = 0, tint = 0;
    double blackPoint = 0, whitePoint = 1, gamma = 1;
    double contrast = 0, saturation = 1, vibrance = 0, sharpen = 0;
    int monochrome = 0;
    double fade = 0;
};

inline float clamp01(float v) { return v < 0.f ? 0.f : (v > 1.f ? 1.f : v); }
inline double clampd(double v, double lo, double hi) { return v < lo ? lo : (v > hi ? hi : v); }

inline float srgbToLinear(float c) {
    return (c <= 0.04045f) ? c / 12.92f : std::pow((c + 0.055f) / 1.055f, 2.4f);
}
inline float linearToSrgb(float c) {
    return (c <= 0.0031308f) ? c * 12.92f : 1.055f * std::pow(c, 1.0f / 2.4f) - 0.055f;
}
inline float luma709(float r, float g, float b) { return 0.2126f * r + 0.7152f * g + 0.0722f * b; }

inline float vignetteGain(int x, int y, int w, int h, float amount) {
    const float nx = 2.f * (x + 0.5f) / std::max(w, 1) - 1.f;
    const float ny = 2.f * (y + 0.5f) / std::max(h, 1) - 1.f;
    const float radius = std::sqrt((nx * nx + ny * ny) * 0.5f);
    const float t = std::clamp((radius - 0.45f) / 0.55f, 0.f, 1.f);
    const float weight = t * t * (3.f - 2.f * t);
    return 1.f + std::clamp(amount / 100.f, -1.f, 1.f) * weight * 0.6f;
}

inline double sCurve(double x, double a) {
    x = clampd(x, 0.0, 1.0);
    double p = std::pow(x, a), q = std::pow(1.0 - x, a);
    return p / (p + q + 1e-12);
}

inline float toneChannel(float v, int c, const Params &p) {
    double gain = std::pow(2.0, p.exposure +
                                        (c == 0 ? 0.22 * p.temperature / 100.0
                                                : (c == 1 ? -0.12 * p.tint / 100.0
                                                          : -0.22 * p.temperature / 100.0)));
    float o = linearToSrgb(srgbToLinear(v) * (float)gain);
    if (p.blackPoint != 0.0 || p.whitePoint != 1.0 || p.gamma != 1.0) {
        const double range = p.whitePoint - p.blackPoint;
        if (range > 1e-6) {
            const double invG = 1.0 / std::max(p.gamma, 1e-4);
            o = (float)std::pow(clampd((o - p.blackPoint) / range, 0.0, 1.0), invG);
        }
    }
    if (p.contrast != 0.0) {
        const double a = std::pow(2.0, p.contrast / 100.0);
        o = (float)sCurve(o, a);
    }
    if (p.fade > 0.0)
        o = (float)(p.fade + (1.0 - p.fade) * (double)o);
    return o;
}

inline void toneOp(float rgb[3], const Params &p) {
    for (int c = 0; c < 3; ++c)
        rgb[c] = toneChannel(rgb[c], c, p);
}

inline double sampleCurveLut(const double *lut, int n, double x) {
    if (!lut || n < 2) return x;
    const double f = clampd(x, 0.0, 1.0) * (n - 1);
    int i = (int)f;
    if (i > n - 2) i = n - 2;
    return lut[i] + (lut[i + 1] - lut[i]) * (f - i);
}

struct ToneLut {
    static constexpr int N = 2048;
    float t[3][N];

    void build(const Params &p, const double *curve = nullptr, int curveSize = 0,
               const double *channelCurves = nullptr, int channelCurveSize = 0) {
        for (int c = 0; c < 3; ++c)
            for (int i = 0; i < N; ++i) {
                double o = toneChannel((float)i / (N - 1), c, p);
                if (curve && curveSize >= 2) o = sampleCurveLut(curve, curveSize, o);
                if (channelCurves && channelCurveSize >= 2)
                    o = sampleCurveLut(channelCurves + (size_t)c * channelCurveSize, channelCurveSize, o);
                t[c][i] = (float)clampd(o, 0.0, 1.0);
            }
    }
    inline float map(int c, float x) const {
        float f = clamp01(x) * (N - 1);
        int i = (int)f;
        if (i > N - 2)
            i = N - 2;
        const float *row = t[c];
        return row[i] + (row[i + 1] - row[i]) * (f - i);
    }
};

inline void toneOpFast(float rgb[3], const ToneLut &lut) {
    for (int c = 0; c < 3; ++c)
        rgb[c] = lut.map(c, rgb[c]);
}

inline void colorOp(float rgb[3], const Params &p) {
    if (p.monochrome) {
        double y = 0.2126 * srgbToLinear(rgb[0]) + 0.7152 * srgbToLinear(rgb[1]) +
                   0.0722 * srgbToLinear(rgb[2]);
        float v = linearToSrgb((float)clampd(y, 0.0, 1.0));
        rgb[0] = rgb[1] = rgb[2] = v;
        return;
    }
    if (p.saturation != 1.0) {
        float Y = luma709(rgb[0], rgb[1], rgb[2]);
        for (int c = 0; c < 3; ++c)
            rgb[c] = (float)clampd(Y + (rgb[c] - Y) * p.saturation, 0.0, 1.0);
    }
    if (p.vibrance != 0.0) {
        float Y = luma709(rgb[0], rgb[1], rgb[2]);
        float mx = std::max(rgb[0], std::max(rgb[1], rgb[2]));
        float mn = std::min(rgb[0], std::min(rgb[1], rgb[2]));
        float sat = mx - mn;
        double w = 1.0 + (p.vibrance / 100.0) * (1.0 - sat);
        for (int c = 0; c < 3; ++c)
            rgb[c] = (float)clampd(Y + (rgb[c] - Y) * w, 0.0, 1.0);
    }
}

inline void pixelOp(float rgb[3], const Params &p) {
    toneOp(rgb, p);
    colorOp(rgb, p);
}

}
