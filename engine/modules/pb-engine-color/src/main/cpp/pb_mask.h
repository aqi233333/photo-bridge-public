#pragma once
#include <algorithm>
#include <cmath>
#include <vector>

namespace pb {

constexpr int kMaskFloats = 14;

struct Mask {
    std::vector<unsigned char> brush;
    int type = 0;
    float cx = 0.5f, cy = 0.5f, rx = 0.25f, ry = 0.25f;
    float feather = 0.5f;
    float angle = 0.f;
    float amount = 1.f;
    float exposure = 0.f, temperature = 0.f, tint = 0.f;
    float saturation = 0.f, highlights = 0.f, shadows = 0.f;
};

inline float smoothstepf(float a, float b, float x) {
    float t = (x - a) / std::max(b - a, 1e-6f);
    t = std::clamp(t, 0.f, 1.f);
    return t * t * (3.f - 2.f * t);
}

inline float maskWeight(const Mask &m, float x, float y) {
    if (m.type == 3) {
        const float gx = std::clamp(x * 256.f - 0.5f, 0.f, 255.f), gy = std::clamp(y * 256.f - 0.5f, 0.f, 255.f);
        const int ix = (int)gx, iy = (int)gy, jx = std::min(ix + 1, 255), jy = std::min(iy + 1, 255);
        const float tx = gx - ix, ty = gy - iy;
        return ((m.brush[iy * 256 + ix] * (1 - tx) + m.brush[iy * 256 + jx] * tx) * (1 - ty) + (m.brush[jy * 256 + ix] * (1 - tx) + m.brush[jy * 256 + jx] * tx) * ty) / 255.f;
    }
    if (m.type == 0 || m.type == 2) {
        const float th = -m.angle * 3.14159265f / 180.f;
        const float ct = std::cos(th), st = std::sin(th);
        const float ox = x - m.cx, oy = y - m.cy;
        const float lx = ox * ct - oy * st;
        const float ly = ox * st + oy * ct;
        const float dx = lx / std::max(m.rx, 1e-4f);
        const float dy = ly / std::max(m.ry, 1e-4f);
        const float d = std::sqrt(dx * dx + dy * dy);
        const float f = std::clamp(m.feather, 0.f, 0.99f);
        if (m.type == 0) {
            return 1.f - smoothstepf(1.f - f, 1.f, d);
        }
        return 1.f - smoothstepf(f, 1.f, d);
    }
    const float a = m.angle * 3.14159265f / 180.f;
    const float nx = std::cos(a), ny = std::sin(a);
    const float t = (x - m.cx) * nx + (y - m.cy) * ny + 0.5f;
    const float soft = std::max(m.feather, 0.01f);
    return smoothstepf(0.5f - soft, 0.5f + soft, t);
}

inline bool maskActive(const Mask &m) {
    if (m.amount <= 0.001f)
        return false;
    return std::fabs(m.exposure) > 0.001f || std::fabs(m.temperature) > 0.01f ||
           std::fabs(m.tint) > 0.01f || std::fabs(m.saturation) > 0.01f ||
           std::fabs(m.highlights) > 0.01f || std::fabs(m.shadows) > 0.01f;
}

inline void applyMaskAdjust(float rgb[3], const Mask &m, float w) {
    if (w <= 0.001f)
        return;
    const float gR = std::pow(2.f, m.exposure * w + 0.22f * m.temperature / 100.f * w);
    const float gG = std::pow(2.f, m.exposure * w - 0.12f * m.tint / 100.f * w);
    const float gB = std::pow(2.f, m.exposure * w - 0.22f * m.temperature / 100.f * w);
    rgb[0] = std::clamp(rgb[0] * gR, 0.f, 1.f);
    rgb[1] = std::clamp(rgb[1] * gG, 0.f, 1.f);
    rgb[2] = std::clamp(rgb[2] * gB, 0.f, 1.f);

    const float Y = 0.2126f * rgb[0] + 0.7152f * rgb[1] + 0.0722f * rgb[2];
    if (std::fabs(m.saturation) > 0.01f) {
        const float s = 1.f + (m.saturation / 100.f) * w;
        for (int c = 0; c < 3; ++c)
            rgb[c] = std::clamp(Y + (rgb[c] - Y) * s, 0.f, 1.f);
    }
    if (std::fabs(m.highlights) > 0.01f || std::fabs(m.shadows) > 0.01f) {
        const float h = m.highlights / 100.f * w, s = m.shadows / 100.f * w;
        float Y2 = Y + s * 0.55f * (1.f - Y) * (1.f - Y) + h * 0.55f * Y * Y;
        Y2 = std::clamp(Y2, 0.f, 1.f);
        const float k = Y2 / std::max(Y, 1e-3f);
        for (int c = 0; c < 3; ++c)
            rgb[c] = std::clamp(rgb[c] * k, 0.f, 1.f);
    }
}

}
