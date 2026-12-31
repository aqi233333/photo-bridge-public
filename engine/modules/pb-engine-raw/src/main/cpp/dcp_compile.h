#pragma once

#include <algorithm>
#include <array>
#include <cmath>

namespace photobridge_dcp {

using Matrix = std::array<float, 9>;

constexpr Matrix kXyzToSrgb = {
    3.1338561f, -1.6168667f, -0.4906146f,
    -0.9787684f, 1.9161415f, 0.0334540f,
    0.0719453f, -0.2289914f, 1.4052427f,
};
constexpr Matrix kXyzToProPhoto = {
    1.3459433f, -0.2556075f, -0.0511118f,
    -0.5445989f, 1.5081673f, 0.0205351f,
    0.f, 0.f, 1.2118128f,
};
constexpr Matrix kProPhotoToXyz = {
    0.7976749f, 0.1351917f, 0.0313534f,
    0.2880402f, 0.7118741f, 0.0000857f,
    0.f, 0.f, 0.8252100f,
};

inline void blend(const float* first, const float* second, float mix, float* output, int count) {
#ifdef __clang__
#pragma clang fp contract(off)
#endif
    for (int i = 0; i < count; ++i) output[i] = first[i] * (1.f - mix) + second[i] * mix;
}

inline void multiply(const Matrix& a, const Matrix& b, float* output) {
#ifdef __clang__
#pragma clang fp contract(off)
#endif
    for (int row = 0; row < 3; ++row) {
        for (int column = 0; column < 3; ++column) {
            float value = 0.f;
            for (int k = 0; k < 3; ++k) value += a[row * 3 + k] * b[k * 3 + column];
            output[row * 3 + column] = value;
        }
    }
}

inline float determinant(const Matrix& matrix) {
#ifdef __clang__
#pragma clang fp contract(off)
#endif
    const auto [a, b, c, d, e, f, g, h, i] = matrix;
    return a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g);
}

inline bool invert(Matrix& matrix) {
#ifdef __clang__
#pragma clang fp contract(off)
#endif
    const auto [a, b, c, d, e, f, g, h, i] = matrix;
    const float det = determinant(matrix);
    if (!std::isfinite(det) || std::abs(det) < 1e-10f) return false;
    const float inverse = 1.f / det;
    matrix = {
        (e * i - f * h) * inverse, (c * h - b * i) * inverse, (b * f - c * e) * inverse,
        (f * g - d * i) * inverse, (a * i - c * g) * inverse, (c * d - a * f) * inverse,
        (d * h - e * g) * inverse, (b * g - a * h) * inverse, (a * e - b * d) * inverse,
    };
    return true;
}

inline bool compileMatrices(const float* color1, const float* color2, const float* forward1,
                            const float* forward2, float mix, float* pre, float* post) {
    Matrix cameraToXyz{};
    if (forward1 && forward2) {
        blend(forward1, forward2, mix, cameraToXyz.data(), cameraToXyz.size());
    } else if (forward1 || forward2) {
        std::copy_n(forward1 ? forward1 : forward2, cameraToXyz.size(), cameraToXyz.data());
    } else {
        if (color2) blend(color1, color2, mix, cameraToXyz.data(), cameraToXyz.size());
        else std::copy_n(color1, cameraToXyz.size(), cameraToXyz.data());
        if (!invert(cameraToXyz)) return false;
    }
    multiply(kXyzToProPhoto, cameraToXyz, pre);
    multiply(kXyzToSrgb, kProPhotoToXyz, post);
    return true;
}

inline void compileCurve(const float* points, int count, float* output, int outputCount) {
#ifdef __clang__
#pragma clang fp contract(off)
#endif
    int i = 0;
    for (int j = 0; j < outputCount; ++j) {
        const float x = j / float(outputCount - 1);
        while (i + 5 < count && x > points[i + 2]) i += 2;
        const float t = std::clamp((x - points[i]) / (points[i + 2] - points[i]), 0.f, 1.f);
        output[j] = points[i + 1] + (points[i + 3] - points[i + 1]) * t;
    }
}

}
