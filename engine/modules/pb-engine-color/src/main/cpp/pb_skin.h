#pragma once
#include <algorithm>
#include <cmath>

namespace pb {

inline float skinScore(float r, float g, float b) {
    if (!(r > 0.22f && g > 0.10f && b > 0.05f))
        return 0.f;
    if (!(r > g && g >= b))
        return 0.f;
    const float rg = r - g, rb = r - b;
    if (rg < 0.015f || rb < 0.03f)
        return 0.f;
    if (rg > 0.42f)
        return 0.f;
    if (b > r * 0.92f)
        return 0.f;

    const float y = 0.299f * r + 0.587f * g + 0.114f * b;
    const float cb = -0.168736f * r - 0.331264f * g + 0.5f * b + 0.5f;
    const float cr = 0.5f * r - 0.418688f * g - 0.081312f * b + 0.5f;
    if (y < 0.06f || y > 0.98f)
        return 0.f;
    if (cb < 0.33f || cb > 0.51f)
        return 0.f;
    if (cr < 0.52f || cr > 0.68f)
        return 0.f;

    const float wCb = 1.f - std::fabs((cb - 0.42f) / 0.09f);
    const float wCr = 1.f - std::fabs((cr - 0.60f) / 0.08f);
    const float wY = std::min(1.f, (y - 0.06f) / 0.12f);
    float w = std::clamp(std::min(wCb, wCr) * wY, 0.f, 1.f);
    return w;
}

}
