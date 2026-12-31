#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <stdexcept>
#include <vector>

namespace pbpreview {
struct Size {
    int width, height;
};
inline Size fit(int w, int h, int limit) {
    if (limit <= 0 || std::max(w, h) <= limit)
        return {w, h};
    const int longEdge = std::max(w, h), shortEdge = std::min(w, h);
    int targetShort = std::max(1, int(std::lround(double(shortEdge) * limit / longEdge)));
    constexpr int ratios[][2] = {{1, 1}, {5, 4}, {4, 3}, {7, 5}, {3, 2}, {16, 10}, {16, 9}, {2, 1}, {21, 9}, {3, 1}};
    if (limit == 3840)
        for (const auto &r : ratios) {
            if (int64_t(longEdge) * r[1] == int64_t(shortEdge) * r[0]) {
                targetShort = int(std::lround(3840. * r[1] / r[0]));
                break;
            }
        }
    return w >= h ? Size{limit, targetShort} : Size{targetShort, limit};
}
template <class Reader, class Writer>
void area(int w, int h, int ow, int oh, int channels, Reader read, Writer write) {
    if (w <= 0 || h <= 0 || ow <= 0 || oh <= 0 || ow > w || oh > h)
        throw std::invalid_argument("area resampler only accepts positive downsampling sizes");
    const double sx = double(w) / ow, sy = double(h) / oh;
    std::vector<float> horizontal(size_t(ow) * channels), row(horizontal.size());
    int lastY = -1;
    for (int y = 0; y < oh; ++y) {
        std::fill(row.begin(), row.end(), 0.f);
        const double top = y * sy, bottom = (y + 1) * sy;
        for (int iy = int(top); iy < std::min(h, int(std::ceil(bottom))); ++iy) {
            if (iy != lastY) {
                std::fill(horizontal.begin(), horizontal.end(), 0.f);
                for (int x = 0; x < ow; ++x) {
                    const double left = x * sx, right = (x + 1) * sx;
                    for (int ix = int(left); ix < std::min(w, int(std::ceil(right))); ++ix) {
                        const float weight = float((std::min(right, double(ix + 1)) - std::max(left, double(ix))) / sx);
                        for (int c = 0; c < channels; ++c)
                            horizontal[size_t(x) * channels + c] += read(ix, iy, c) * weight;
                    }
                }
                lastY = iy;
            }
            const float weight = float((std::min(bottom, double(iy + 1)) - std::max(top, double(iy))) / sy);
            for (size_t i = 0; i < row.size(); ++i)
                row[i] += horizontal[i] * weight;
        }
        write(y, row.data());
    }
}

inline float linear(float v) { return v <= .04045f ? v / 12.92f : std::pow((v + .055f) / 1.055f, 2.4f); }
inline float srgb(float v) { return v <= .0031308f ? 12.92f * v : 1.055f * std::pow(v, 1.f / 2.4f) - .055f; }
}
