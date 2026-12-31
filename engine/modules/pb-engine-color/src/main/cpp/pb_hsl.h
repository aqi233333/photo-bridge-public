#pragma once
#include <algorithm>
#include <cmath>
#include <cstddef>

namespace pb {

constexpr int kHslBands = 8;

struct HslParams {
    float v[kHslBands][3] = {};
    bool active() const {
        for (int i = 0; i < kHslBands; ++i)
            for (int j = 0; j < 3; ++j)
                if (std::fabs(v[i][j]) > 0.01f)
                    return true;
        return false;
    }
};

inline float hslBandCenter(int i) {
    static const float c[kHslBands] = {0.f, 30.f, 60.f, 120.f, 180.f, 240.f, 270.f, 300.f};
    return c[i];
}

inline float hueDist(float a, float b) {
    float d = a - b;
    if (d < 0.f)
        d = -d;
    if (d > 180.f)
        d = 360.f - d;
    return d;
}

inline void hslWeights(float hueDeg, float w[kHslBands]) {
    const float support = 60.f;
    float sum = 0.f;
    for (int i = 0; i < kHslBands; ++i) {
        float d = hueDist(hueDeg, hslBandCenter(i));
        float k = 1.f - d / support;
        if (k <= 0.f) {
            w[i] = 0.f;
            continue;
        }
        w[i] = k * k * (3.f - 2.f * k);
        sum += w[i];
    }
    if (sum > 1e-6f)
        for (int i = 0; i < kHslBands; ++i)
            w[i] /= sum;
}

inline void rgb2hsl(float r, float g, float b, float &h, float &s, float &l) {
    float mx = std::max(r, std::max(g, b));
    float mn = std::min(r, std::min(g, b));
    l = 0.5f * (mx + mn);
    float d = mx - mn;
    if (d < 1e-6f) {
        h = 0.f;
        s = 0.f;
        return;
    }
    s = (l > 0.5f) ? d / std::max(2.f - mx - mn, 1e-6f) : d / std::max(mx + mn, 1e-6f);
    if (mx == r)
        h = 60.f * ((g - b) / d + (g < b ? 6.f : 0.f));
    else if (mx == g)
        h = 60.f * ((b - r) / d + 2.f);
    else
        h = 60.f * ((r - g) / d + 4.f);
    if (h < 0.f)
        h += 360.f;
    if (h >= 360.f)
        h -= 360.f;
}

inline float hue2rgb(float p, float q, float t) {
    if (t < 0.f)
        t += 1.f;
    if (t > 1.f)
        t -= 1.f;
    if (t < 1.f / 6.f)
        return p + (q - p) * 6.f * t;
    if (t < 1.f / 2.f)
        return q;
    if (t < 2.f / 3.f)
        return p + (q - p) * (2.f / 3.f - t) * 6.f;
    return p;
}

inline void hsl2rgb(float h, float s, float l, float &r, float &g, float &b) {
    if (s < 1e-6f) {
        r = g = b = l;
        return;
    }
    float q = (l < 0.5f) ? l * (1.f + s) : l + s - l * s;
    float p = 2.f * l - q;
    float hn = h / 360.f;
    r = hue2rgb(p, q, hn + 1.f / 3.f);
    g = hue2rgb(p, q, hn);
    b = hue2rgb(p, q, hn - 1.f / 3.f);
}

struct HslLut {
    float dh[361];
    float ks[361];
    float kl[361];

    void build(const HslParams &p) {
        for (int i = 0; i <= 360; ++i) {
            float w[kHslBands];
            hslWeights((float)(i % 360), w);
            float a = 0.f, b = 0.f, c = 0.f;
            for (int k = 0; k < kHslBands; ++k) {
                a += w[k] * p.v[k][0];
                b += w[k] * p.v[k][1];
                c += w[k] * p.v[k][2];
            }
            dh[i] = a * 0.30f;
            ks[i] = std::clamp(1.f + b * 0.008f, 0.f, 2.0f);
            kl[i] = std::clamp(1.f + c * 0.008f, 0.35f, 2.2f);
        }
    }

    inline void apply(float &r, float &g, float &b) const {
        float h, s, l;
        rgb2hsl(r, g, b, h, s, l);
        if (s < 1e-5f)
            return;
        int i = (int)h;
        if (i > 359)
            i = 359;
        float f = h - i, f1 = 1.f - f;
        float d = dh[i] * f1 + dh[i + 1] * f;
        float kS = ks[i] * f1 + ks[i + 1] * f;
        float kL = kl[i] * f1 + kl[i + 1] * f;
        float h2 = h + d;
        if (h2 < 0.f)
            h2 += 360.f;
        if (h2 >= 360.f)
            h2 -= 360.f;
        float s2 = std::clamp(s * kS, 0.f, 1.f);
        float l2 = (kL == 1.f) ? l : std::pow(std::clamp(l, 0.f, 1.f), 1.f / kL);
        hsl2rgb(h2, s2, l2, r, g, b);
    }
};

}
