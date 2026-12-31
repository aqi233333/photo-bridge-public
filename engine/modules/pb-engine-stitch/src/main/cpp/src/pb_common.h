#pragma once

#include "pbstitch/stitch.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <limits>
#include <optional>
#include <stdexcept>
#include <vector>

namespace pbstitch {
namespace detail {

constexpr double kPi = 3.14159265358979323846;

inline double clampd(double v, double lo, double hi) { return v < lo ? lo : (v > hi ? hi : v); }
inline float clampf(float v, float lo, float hi) { return v < lo ? lo : (v > hi ? hi : v); }
inline int clampi(int v, int lo, int hi) { return v < lo ? lo : (v > hi ? hi : v); }

inline int popcount64(uint64_t v) {
    v = v - ((v >> 1) & 0x5555555555555555ULL);
    v = (v & 0x3333333333333333ULL) + ((v >> 2) & 0x3333333333333333ULL);
    v = (v + (v >> 4)) & 0x0F0F0F0F0F0F0F0FULL;
    return static_cast<int>((v * 0x0101010101010101ULL) >> 56);
}

struct GrayImage {
    int w = 0;
    int h = 0;
    std::vector<float> v;

    GrayImage() = default;
    GrayImage(int width, int height) : w(width), h(height), v(static_cast<size_t>(width) * height, 0.0f) {}

    float at(int x, int y) const { return v[static_cast<size_t>(y) * w + x]; }
    float& at(int x, int y) { return v[static_cast<size_t>(y) * w + x]; }
};

struct LinearRgbaImage {
    int w = 0;
    int h = 0;
    std::vector<float> v;
};

struct Pt {
    double x = 0.0;
    double y = 0.0;
};

float srgbToLinear8(int v);
uint8_t linearToSrgb8(float v);
uint32_t packArgb(uint8_t a, uint8_t r, uint8_t g, uint8_t b);
void unpackArgb(uint32_t p, uint8_t* a, uint8_t* r, uint8_t* g, uint8_t* b);
float luma(const uint32_t argb);

GrayImage toGray(const ArgbImage& image);
LinearRgbaImage toLinear(const ArgbImage& image);

std::vector<GrayImage> buildPyramid(const GrayImage& base, int levels);

GrayImage blur3x3(const GrayImage& src);

double bilinearGray(const GrayImage& image, double x, double y, bool* inside = nullptr);

bool bilinearLinear(const LinearRgbaImage& image, double x, double y, float out[4]);

double nccOverlap(const GrayImage& reference, const GrayImage& moving, const Affine& movingToReference, int step);

bool solveDense(int n, double* a, double* b, double* x);

}
}
