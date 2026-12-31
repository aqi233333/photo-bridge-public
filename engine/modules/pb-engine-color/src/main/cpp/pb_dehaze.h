#pragma once
#include <algorithm>
#include <cmath>
#include <cstddef>
#include <vector>

#include "pb_local_tone.h"
#include <cstdint>

namespace pb {


struct DehazeCtx {
    std::vector<float> t;
    int tw = 0, th = 0;
    float A[3] = {1.f, 1.f, 1.f};
    float strength = 1.f;
    bool ok = false;
};

inline void minFilter3(std::vector<float> &v, int w, int h) {
    std::vector<float> tmp(v.size());
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            float m = 1e9f;
            for (int dx = -1; dx <= 1; ++dx) {
                int xx = std::clamp(x + dx, 0, w - 1);
                m = std::min(m, v[(size_t)y * w + xx]);
            }
            tmp[(size_t)y * w + x] = m;
        }
    }
    for (int x = 0; x < w; ++x) {
        for (int y = 0; y < h; ++y) {
            float m = 1e9f;
            for (int dy = -1; dy <= 1; ++dy) {
                int yy = std::clamp(y + dy, 0, h - 1);
                m = std::min(m, tmp[(size_t)yy * w + x]);
            }
            v[(size_t)y * w + x] = m;
        }
    }
}

inline bool buildDehaze(const std::vector<float> &rgbSmall, int w, int h, float strength,
                        DehazeCtx &out) {
    if (strength <= 0.001f || w < 8 || h < 8)
        return false;
    const size_t n = (size_t)w * h;

    std::vector<float> dark(n);
    for (size_t i = 0; i < n; ++i) {
        const float *c = &rgbSmall[i * 3];
        dark[i] = std::min(c[0], std::min(c[1], c[2]));
    }
    minFilter3(dark, w, h);

    double sumDark = 0.0;
    for (size_t i = 0; i < n; ++i)
        sumDark += dark[i];
    const float meanDark = (float)(sumDark / (double)n);
    const float hazeGate = std::clamp((meanDark - 0.04f) / 0.30f, 0.f, 1.f);
    const float eff = strength * hazeGate;
    if (eff < 0.02f)
        return false;


    const size_t sample = std::max<size_t>(1, n / 1000);
    std::vector<size_t> idx(n);
    for (size_t i = 0; i < n; ++i)
        idx[i] = i;
    std::nth_element(idx.begin(), idx.begin() + (n - sample), idx.end(),
                     [&](size_t a, size_t b) { return dark[a] < dark[b]; });
    double ar = 0, ag = 0, ab = 0;
    for (size_t k = n - sample; k < n; ++k) {
        const float *c = &rgbSmall[idx[k] * 3];
        ar += c[0];
        ag += c[1];
        ab += c[2];
    }
    float A[3] = {(float)(ar / sample), (float)(ag / sample), (float)(ab / sample)};
    for (int c = 0; c < 3; ++c)
        A[c] = std::clamp(A[c], 0.04f, 1.0f);

    const float omega = 0.92f * std::clamp(eff, 0.f, 1.f);
    std::vector<float> tx(n);
    for (size_t i = 0; i < n; ++i) {
        const float *c = &rgbSmall[i * 3];
        const float m = std::min(c[0] / A[0], std::min(c[1] / A[1], c[2] / A[2]));
        tx[i] = m;
    }
    minFilter3(tx, w, h);
    for (auto &t : tx)
        t = 1.f - omega * t;

    std::vector<float> t2(n);
    boxBlur(tx, t2, w, h, std::max(2, std::min(w, h) / 60));

    out.t.resize(n);
    for (size_t i = 0; i < n; ++i)
        out.t[i] = std::clamp(t2[i], 0.12f, 1.f);
    out.tw = w;
    out.th = h;
    out.A[0] = A[0];
    out.A[1] = A[1];
    out.A[2] = A[2];
    out.strength = std::clamp(eff, 0.f, 1.f);
    out.ok = true;
    return true;
}

inline void applyDehaze(float rgb[3], float t, const float A[3], float strength) {
    const float tt = std::max(t, 0.12f);
    const float k = std::clamp(strength, 0.f, 1.f);
    for (int c = 0; c < 3; ++c) {
        float v = std::clamp((rgb[c] - A[c]) / tt + A[c], 0.f, 1.f);
        v = std::max(v, rgb[c] * 0.30f);
        rgb[c] = rgb[c] + (v - rgb[c]) * k;
    }
}


inline void bilateralDenoise(const uint32_t *src, uint32_t *dst, int w, int h, float strength) {
    const float s = std::clamp(strength, 0.f, 1.f);
    const int r = (s > 0.55f) ? 2 : 1;
    const float sigmaR = 0.012f + 0.075f * s;
    const float invR = 1.f / (2.f * sigmaR * sigmaR);
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            const uint32_t v0 = src[(size_t)y * w + x];
            const float r0 = ((v0 >> 16) & 0xFF) / 255.f;
            const float g0 = ((v0 >> 8) & 0xFF) / 255.f;
            const float b0 = (v0 & 0xFF) / 255.f;
            const float y0 = 0.2126f * r0 + 0.7152f * g0 + 0.0722f * b0;
            float sr = 0, sg = 0, sb = 0, sw = 0;
            for (int dy = -r; dy <= r; ++dy) {
                const int yy = std::clamp(y + dy, 0, h - 1);
                for (int dx = -r; dx <= r; ++dx) {
                    const int xx = std::clamp(x + dx, 0, w - 1);
                    const uint32_t v = src[(size_t)yy * w + xx];
                    const float rr = ((v >> 16) & 0xFF) / 255.f;
                    const float gg = ((v >> 8) & 0xFF) / 255.f;
                    const float bb = (v & 0xFF) / 255.f;
                    const float yy2 = 0.2126f * rr + 0.7152f * gg + 0.0722f * bb;
                    const float d = yy2 - y0;
                    const float wgt = std::exp(-d * d * invR);
                    sr += rr * wgt;
                    sg += gg * wgt;
                    sb += bb * wgt;
                    sw += wgt;
                }
            }
            const float inv = 1.f / std::max(sw, 1e-6f);
            const float cr = sr * inv * 255.f, cg = sg * inv * 255.f, cb = sb * inv * 255.f;
            const float mix = 0.35f + 0.5f * s;
            const uint32_t out =
                    ((uint32_t)(uint8_t)std::lround(std::clamp(r0 * 255.f + (cr - r0 * 255.f) * mix, 0.f, 255.f)) << 16) | ((uint32_t)(uint8_t)std::lround(std::clamp(g0 * 255.f + (cg - g0 * 255.f) * mix, 0.f, 255.f)) << 8) | (uint32_t)(uint8_t)std::lround(std::clamp(b0 * 255.f + (cb - b0 * 255.f) * mix, 0.f, 255.f)) | (v0 & 0xFF000000u);
            dst[(size_t)y * w + x] = out;
        }
    }
}

}
