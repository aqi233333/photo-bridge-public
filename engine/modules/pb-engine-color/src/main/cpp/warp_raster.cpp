#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <jni.h>
#include <new>
#include <vector>
#include "pb_log.h"

namespace {

struct Grid {
    double left, top, width, height, cellW, cellH;
    int columns, rows;
    std::vector<double> values;

    void inverse(double& x, double& y) const {
        if (x <= left || y <= top || x >= left + width || y >= top + height) return;
        const double gx = (x - left) / cellW;
        const double gy = (y - top) / cellH;
        const int ix = std::clamp(int(gx), 0, columns - 2);
        const int iy = std::clamp(int(gy), 0, rows - 2);
        const double tx = std::clamp(gx - ix, 0.0, 1.0);
        const double ty = std::clamp(gy - iy, 0.0, 1.0);
        const int i = 2 * (iy * columns + ix), below = i + 2 * columns;
        const auto component = [&](int c) {
            return (values[i+c] * (1 - tx) + values[i+2+c] * tx) * (1 - ty) +
                   (values[below+c] * (1 - tx) + values[below+2+c] * tx) * ty;
        };
        x -= component(0);
        y -= component(1);
    }
};

struct ReadPixels {
    JNIEnv* env;
    jintArray input;
    jint* pixels;
    ~ReadPixels() {
        if (pixels) env->ReleaseIntArrayElements(input, pixels, JNI_ABORT);
    }
};

uint32_t sample(const jint* input, int width, int height, double x, double y) {
    const double px = std::clamp(x, 0.0, width - 1.0);
    const double py = std::clamp(y, 0.0, height - 1.0);
    const int ix = int(px), iy = int(py);
    const int jx = std::min(ix + 1, width - 1), jy = std::min(iy + 1, height - 1);
    const double fx = px - ix, fy = py - iy;
    const uint32_t p0 = uint32_t(input[size_t(iy) * width + ix]);
    const uint32_t p1 = uint32_t(input[size_t(iy) * width + jx]);
    const uint32_t p2 = uint32_t(input[size_t(jy) * width + ix]);
    const uint32_t p3 = uint32_t(input[size_t(jy) * width + jx]);
    const double a0 = p0 >> 24, a1 = p1 >> 24, a2 = p2 >> 24, a3 = p3 >> 24;
    const auto mix = [&](double v0, double v1, double v2, double v3) {
        return (v0 * (1 - fx) + v1 * fx) * (1 - fy) + (v2 * (1 - fx) + v3 * fx) * fy;
    };
    const auto encode = [](double v) { return uint32_t(std::clamp(std::floor(v + 0.5), 0.0, 255.0)); };
    const double alpha = mix(a0, a1, a2, a3);
    const uint32_t a = encode(alpha);
    if (a == 0) return 0;
    const auto channel = [&](int shift) {
        return encode(mix(((p0 >> shift) & 255) * a0, ((p1 >> shift) & 255) * a1,
                          ((p2 >> shift) & 255) * a2, ((p3 >> shift) & 255) * a3) / alpha);
    };
    return (a << 24) | (channel(16) << 16) | (channel(8) << 8) | channel(0);
}

}

extern "C" JNIEXPORT jint JNICALL
Java_com_photobridge_engine_color_NativePortraitWarp_renderNative(JNIEnv* env, jclass, jintArray input,
    jintArray output, jint width, jint height, jint baseWidth, jint baseHeight, jdoubleArray metadata,
    jobjectArray samples, jobject progress) {
    constexpr int cancelled = 1, invalid = -2, allocation = -4;
    const int64_t pixels = int64_t(width) * height;
    if (!input || !output || !metadata || !samples || !progress ||
        width <= 0 || height <= 0 || baseWidth < width || baseHeight < height ||
        baseWidth > 32768 || baseHeight > 32768 || pixels > 100000000 ||
        env->GetArrayLength(input) != pixels || env->GetArrayLength(output) != pixels ||
        env->IsSameObject(input, output)) {
        return invalid;
    }
    const int count = env->GetArrayLength(samples);
    constexpr int maxGrids = 8, fields = 6;
    if (count > maxGrids || env->GetArrayLength(metadata) != count * fields) return invalid;
    jclass type = env->GetObjectClass(progress);
    if (!type) return cancelled;
    const auto method = env->GetMethodID(type, "current", "()Z");
    env->DeleteLocalRef(type);
    if (!method) return cancelled;
    const auto current = [&] {
        return !env->ExceptionCheck() && env->CallBooleanMethod(progress, method) == JNI_TRUE && !env->ExceptionCheck();
    };

    try {
        std::array<jdouble, maxGrids * fields> raw{};
        env->GetDoubleArrayRegion(metadata, 0, count * fields, raw.data());
        if (env->ExceptionCheck()) return invalid;
        std::vector<Grid> grids;
        grids.reserve(count);
        for (int n = 0; n < count; ++n) {
            if (!current()) return cancelled;
            const auto* v = raw.data() + n * fields;
            if (!std::all_of(v, v + fields, [](double x) { return std::isfinite(x); }) ||
                std::abs(v[0]) > 131072 || std::abs(v[1]) > 131072 ||
                v[2] < 1e-6 || v[2] > 131072 || v[3] < 1e-6 || v[3] > 131072 ||
                v[4] < 2 || v[4] > 128 || v[4] != std::floor(v[4]) ||
                v[5] < 2 || v[5] > 160 || v[5] != std::floor(v[5])) return invalid;
            auto values = static_cast<jdoubleArray>(env->GetObjectArrayElement(samples, n));
            if (!values) return invalid;
            const int cols = int(v[4]), rows = int(v[5]), length = cols * rows * 2;
            if (env->GetArrayLength(values) != length) {
                env->DeleteLocalRef(values);
                return invalid;
            }
            Grid grid{v[0], v[1], v[2], v[3], v[2] / (cols - 1), v[3] / (rows - 1), cols, rows, {}};
            grid.values.resize(length);
            env->GetDoubleArrayRegion(values, 0, length, grid.values.data());
            env->DeleteLocalRef(values);
            if (env->ExceptionCheck() || !std::all_of(grid.values.begin(), grid.values.end(),
                [](double x) { return std::isfinite(x) && std::abs(x) <= 32768; })) return invalid;
            grids.push_back(std::move(grid));
        }

        if (!current()) return cancelled;
        ReadPixels source{env, input, env->GetIntArrayElements(input, nullptr)};
        if (!source.pixels) return allocation;
        std::vector<jint> row(width);
        const double sx = double(baseWidth) / width, sy = double(baseHeight) / height;
        for (int y = 0; y < height; ++y) {
            for (int x = 0; x < width; ++x) {
                if (x % 256 == 0 && !current()) return cancelled;
                double gx = 0.5 * sx + x * sx, gy = (y + 0.5) * sy;
                for (auto grid = grids.rbegin(); grid != grids.rend(); ++grid) grid->inverse(gx, gy);
                row[x] = jint(sample(source.pixels, width, height, gx / sx - 0.5, gy / sy - 0.5));
            }
            env->SetIntArrayRegion(output, y * width, width, row.data());
            if (env->ExceptionCheck()) return invalid;
        }
        return current() ? 0 : cancelled;
    } catch (const std::bad_alloc&) {
        PB_LOGE("PBColor", "warp raster out of memory");
        return allocation;
    }
}
