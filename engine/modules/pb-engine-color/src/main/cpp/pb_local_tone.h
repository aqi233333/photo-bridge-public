#pragma once
#include <algorithm>
#include <cmath>
#include <cstddef>
#include <vector>

namespace pb {

inline void boxBlur1D(const float *src, float *dst, int n, int stride, int r) {
    if (r <= 0) {
        for (int i = 0; i < n; ++i)
            dst[(size_t)i * stride] = src[(size_t)i * stride];
        return;
    }
    const float inv = 1.0f / (float)(2 * r + 1);
    double acc = 0;
    for (int i = -r; i <= r; ++i)
        acc += src[(size_t)std::clamp(i, 0, n - 1) * stride];
    for (int i = 0; i < n; ++i) {
        dst[(size_t)i * stride] = (float)(acc * inv);
        int add = std::min(i + r + 1, n - 1), sub = std::max(i - r, 0);
        acc += src[(size_t)add * stride] - src[(size_t)sub * stride];
    }
}

inline void boxBlur(const std::vector<float> &src, std::vector<float> &dst, int w, int h, int r) {
    std::vector<float> tmp(src.size());
    for (int y = 0; y < h; ++y)
        boxBlur1D(&src[(size_t)y * w], &tmp[(size_t)y * w], w, 1, r);
    for (int x = 0; x < w; ++x)
        boxBlur1D(&tmp[x], &dst[x], h, w, r);
}

inline void guidedFilterSelf(const std::vector<float> &I, int w, int h, int r, float eps,
                             std::vector<float> &base) {
    const size_t n = (size_t)w * h;
    std::vector<float> II(n), mA(n), mB(n), a(n), b(n);
    for (size_t i = 0; i < n; ++i)
        II[i] = I[i] * I[i];
    boxBlur(I, mA, w, h, r);
    boxBlur(II, mB, w, h, r);
    for (size_t i = 0; i < n; ++i) {
        float var = mB[i] - mA[i] * mA[i];
        if (var < 0.f)
            var = 0.f;
        a[i] = var / (var + eps);
        b[i] = (1.f - a[i]) * mA[i];
    }
    std::vector<float> ma(n), mb(n);
    boxBlur(a, ma, w, h, r);
    boxBlur(b, mb, w, h, r);
    base.resize(n);
    for (size_t i = 0; i < n; ++i)
        base[i] = ma[i] * I[i] + mb[i];
}

struct LocalToneParams {
    float shadows = 0.f;
    float highlights = 0.f;
    float clarity = 0.f;
    int radius = 0;
    float eps = 0.010f;
};

inline bool localToneActive(const LocalToneParams &p) {
    return std::fabs(p.shadows) > 0.01f || std::fabs(p.highlights) > 0.01f ||
           std::fabs(p.clarity) > 0.01f;
}

inline float toneCurveBase(float b, float s, float h) {
    const float ks = 0.55f, kh = 0.55f;
    float v = b + s * ks * (1.f - b) * (1.f - b) + h * kh * b * b;
    return std::clamp(v, 0.f, 1.f);
}

inline bool buildGainFromSmall(const std::vector<float> &Ys, int gw, int gh,
                               const LocalToneParams &p, std::vector<float> &gain) {
    if (!localToneActive(p) || gw < 2 || gh < 2 || Ys.size() < (size_t)gw * gh)
        return false;
    int r = p.radius > 0 ? std::max(1, p.radius)
                         : std::max(2, (int)std::lround(std::min(gw, gh) / 24.0));
    std::vector<float> base;
    guidedFilterSelf(Ys, gw, gh, r, p.eps, base);

    const float s = p.shadows / 100.f, hh = p.highlights / 100.f;
    gain.resize((size_t)gw * gh);
    for (size_t i = 0; i < gain.size(); ++i) {
        float b2 = toneCurveBase(base[i], s, hh);
        float d = Ys[i] - base[i];
        float y2 = b2 + d * (1.f + p.clarity / 100.f * 1.5f);
        gain[i] = std::clamp(y2 / std::max(Ys[i], 1e-3f), 0.05f, 4.0f);
    }
    return true;
}

inline float sampleGain(const std::vector<float> &g, int gw, int gh, float fx, float fy) {
    float x = std::clamp(fx, 0.f, (float)(gw - 1)), y = std::clamp(fy, 0.f, (float)(gh - 1));
    int x0 = (int)x, y0 = (int)y, x1 = std::min(x0 + 1, gw - 1), y1 = std::min(y0 + 1, gh - 1);
    float tx = x - x0, ty = y - y0;
    float v00 = g[(size_t)y0 * gw + x0], v10 = g[(size_t)y0 * gw + x1];
    float v01 = g[(size_t)y1 * gw + x0], v11 = g[(size_t)y1 * gw + x1];
    return (v00 * (1 - tx) + v10 * tx) * (1 - ty) + (v01 * (1 - tx) + v11 * tx) * ty;
}

inline void applyGain(float rgb[3], float g) {
    float Y = 0.2126f * rgb[0] + 0.7152f * rgb[1] + 0.0722f * rgb[2];
    float Y2 = Y * g;
    float k = std::sqrt(g * std::sqrt(g));
    for (int c = 0; c < 3; ++c)
        rgb[c] = std::clamp(Y2 + (rgb[c] - Y) * k, 0.f, 1.f);
}

inline bool buildLightLift(const std::vector<float> &Ys, int gw, int gh,
                           float amount, std::vector<float> &gain,
                           const std::vector<float> *faceW = nullptr) {
    if (amount <= 0.01f || gw < 4 || gh < 4)
        return false;
    const int r = std::max(4, (int)std::lround(std::min(gw, gh) / 6.0));
    std::vector<float> L;
    guidedFilterSelf(Ys, gw, gh, r, 2.0e-3f, L);
    const float s = std::clamp(amount / 100.f, 0.f, 1.f);
    gain.resize(L.size());
    for (size_t i = 0; i < L.size(); ++i) {
        const float l = std::clamp(L[i], 1e-3f, 1.f);
        float lift = 1.f + s * 3.0f * std::pow(1.f - l, 1.6f);
        gain[i] = std::clamp(lift, 1.0f, 4.0f);
        if (faceW && i < faceW->size()) {
            const float w = std::clamp((*faceW)[i], 0.f, 1.f);
            gain[i] = 1.f + (gain[i] - 1.f) * w;
        }
    }
    return true;
}

inline void guidedFilterMask(const std::vector<float> &guide, const std::vector<float> &p,
                             int w, int h, int r, float eps, std::vector<float> &out) {
    const size_t n = (size_t)w * h;
    if (guide.size() < n || p.size() < n)
        return;
    std::vector<float> mI(n), mP(n), mIp(n), vI(n), a(n), b(n);
    std::vector<float> tmp(n);
    boxBlur(guide, mI, w, h, r);
    boxBlur(p, mP, w, h, r);
    for (size_t i = 0; i < n; ++i)
        tmp[i] = guide[i] * p[i];
    boxBlur(tmp, mIp, w, h, r);
    for (size_t i = 0; i < n; ++i)
        tmp[i] = guide[i] * guide[i];
    boxBlur(tmp, vI, w, h, r);
    for (size_t i = 0; i < n; ++i) {
        const float var = std::max(vI[i] - mI[i] * mI[i], 0.f);
        const float cov = mIp[i] - mI[i] * mP[i];
        a[i] = cov / (var + eps);
        b[i] = mP[i] - a[i] * mI[i];
    }
    std::vector<float> ma(n), mb(n);
    boxBlur(a, ma, w, h, r);
    boxBlur(b, mb, w, h, r);
    out.resize(n);
    for (size_t i = 0; i < n; ++i)
        out[i] = std::clamp(ma[i] * guide[i] + mb[i], 0.f, 1.f);
}
}
