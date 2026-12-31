#include "viewport_raster.h"
#include "pb_log.h"

#include <algorithm>
#include <android/bitmap.h>
#include <array>
#include <cmath>
#include <cstdint>

namespace {

jobject fail(JNIEnv* env, const char* type, const char* message) {
    PB_LOGE("PBColor", "%s: %s", type, message);
    if (env->ExceptionCheck()) return nullptr;
    const auto cls = env->FindClass(type);
    if (cls) env->ThrowNew(cls, message);
    return nullptr;
}

struct LockedPixels {
    JNIEnv* env;
    jobject bitmap;
    uint8_t* pixels = nullptr;

    bool lock() {
        void* address = nullptr;
        if (AndroidBitmap_lockPixels(env, bitmap, &address) != ANDROID_BITMAP_RESULT_SUCCESS) return false;
        if (!address) {
            AndroidBitmap_unlockPixels(env, bitmap);
            return false;
        }
        pixels = static_cast<uint8_t*>(address);
        return true;
    }

    ~LockedPixels() {
        if (!pixels) return;
        const auto pending = env->ExceptionOccurred();
        if (pending) env->ExceptionClear();
        AndroidBitmap_unlockPixels(env, bitmap);
        if (pending) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            env->Throw(pending);
            env->DeleteLocalRef(pending);
        }
    }
};

struct BitmapTarget {
    JNIEnv* env;
    jobject bitmap;
    jmethodID recycle;

    ~BitmapTarget() {
        if (!bitmap) return;
        const auto pending = env->ExceptionOccurred();
        if (pending) env->ExceptionClear();
        env->CallVoidMethod(bitmap, recycle);
        if (pending) {
            if (env->ExceptionCheck()) env->ExceptionClear();
            env->Throw(pending);
            env->DeleteLocalRef(pending);
        }
    }
};

jobject createSrgbBitmap(JNIEnv* env, jclass bitmapType, int width, int height) {
    const auto configType = env->FindClass("android/graphics/Bitmap$Config");
    if (!configType) return nullptr;
    const auto argbField = env->GetStaticFieldID(configType, "ARGB_8888", "Landroid/graphics/Bitmap$Config;");
    if (!argbField) return nullptr;
    const auto config = env->GetStaticObjectField(configType, argbField);
    if (!config || env->ExceptionCheck()) return nullptr;
    const auto create = env->GetStaticMethodID(bitmapType, "createBitmap", "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;");
    if (!create) return nullptr;
    return env->CallStaticObjectMethod(bitmapType, create, width, height, config);
}

bool bitmapInfo(JNIEnv* env, jobject bitmap, AndroidBitmapInfo& info) {
    return AndroidBitmap_getInfo(env, bitmap, &info) == ANDROID_BITMAP_RESULT_SUCCESS &&
        info.format == ANDROID_BITMAP_FORMAT_RGBA_8888 && info.width && info.height &&
        info.width <= 32768 && info.height <= 32768 && info.stride >= info.width * 4 &&
        uint64_t(info.width) * info.height <= 100000000;
}

struct Tap {
    int low, high;
    double fraction;
};

struct Axis {
    double first, step;
    int samples;

    Tap at(int position) const {
        const auto coordinate = std::clamp(first + step * position, 0.0, samples - 1.0);
        const int low = static_cast<int>(coordinate);
        return {low, std::min(low + 1, samples - 1), coordinate - low};
    }
};

Axis makeAxis(int cropLow, int cropHigh, int rotatedSize, int outputSize, int samples, bool reversed) {
    const double step = static_cast<double>(cropHigh - cropLow) / outputSize;
    const double scale = static_cast<double>(samples) / rotatedSize;
    const double first = cropLow + 0.5 * step;
    return {(reversed ? rotatedSize - first : first) * scale - 0.5, (reversed ? -step : step) * scale, samples};
}

int alignedBoundary(double normalized, int size, bool end) {
    const double value = normalized * size;
    const double nearest = std::round(value);
    const double aligned = std::abs(value - nearest) < 1e-7 ? nearest : value;
    return static_cast<int>(end ? std::ceil(aligned) : std::floor(aligned));
}

void sample(uint8_t* out, const uint8_t* input, size_t stride, Tap x, Tap y, bool straight) {
    const auto* top = input + y.low * stride;
    const auto* bottom = input + y.high * stride;
    const auto* a = top + x.low * 4;
    const auto* b = top + x.high * 4;
    const auto* c = bottom + x.low * 4;
    const auto* d = bottom + x.high * 4;
    const auto value = [straight](const uint8_t* pixel, int channel) {
        return straight && channel < 3 ? (pixel[channel] * pixel[3] + 127) / 255 : pixel[channel];
    };
    for (int channel = 0; channel < 4; ++channel) {
        const double upper = value(a, channel) * (1 - x.fraction) + value(b, channel) * x.fraction;
        const double lower = value(c, channel) * (1 - x.fraction) + value(d, channel) * x.fraction;
        out[channel] = static_cast<uint8_t>(std::floor(upper * (1 - y.fraction) + lower * y.fraction + 0.5));
    }
}
}

jobject renderCpuViewport(JNIEnv* env, jobject source, jintArray geometry, jdoubleArray bounds,
                         jboolean hasAspect, jobject progress, jmethodID current) {
    constexpr auto invalid = "java/lang/IllegalArgumentException";
    constexpr auto state = "java/lang/IllegalStateException";
    if (!geometry || !bounds || env->GetArrayLength(geometry) != 7 || env->GetArrayLength(bounds) != 4)
        return fail(env, invalid, "Invalid CPU viewport packet");
    std::array<jint, 7> fields{};
    std::array<jdouble, 4> crop{};
    env->GetIntArrayRegion(geometry, 0, fields.size(), fields.data());
    env->GetDoubleArrayRegion(bounds, 0, crop.size(), crop.data());
    if (env->ExceptionCheck()) return nullptr;
    const auto [baseWidth, baseHeight, width, height, turns, flipH, flipV] = fields;
    const auto [left, top, right, bottom] = crop;
    const auto dimension = [](int size) { return size > 0 && size <= 32768; };
    if (!dimension(baseWidth) || !dimension(baseHeight) || !dimension(width) || !dimension(height) ||
        int64_t(width) * height > 100000000 || turns < 0 || turns > 3 || (flipH & ~1) || (flipV & ~1) ||
        !std::all_of(crop.begin(), crop.end(), [](double v) { return std::isfinite(v); }) ||
        left < 0 || top < 0 || right > 1 || bottom > 1 || left >= right || top >= bottom)
        return fail(env, invalid, "Invalid CPU viewport geometry");

    AndroidBitmapInfo inputInfo{};
    if (!bitmapInfo(env, source, inputInfo)) return fail(env, state, "Unable to access CPU viewport input");
    if (!hasAspect && !turns && !flipH && !flipV && left == 0 && !std::signbit(left) && top == 0 &&
        !std::signbit(top) && right == 1 && bottom == 1 &&
        inputInfo.width == uint32_t(width) && inputInfo.height == uint32_t(height)) return source;

    const bool swapped = turns % 2 != 0;
    const int rw = swapped ? baseHeight : baseWidth, rh = swapped ? baseWidth : baseHeight;
    const int x0 = std::clamp(alignedBoundary(left, rw, false), 0, rw - 1);
    const int y0 = std::clamp(alignedBoundary(top, rh, false), 0, rh - 1);
    const int x1 = std::clamp(alignedBoundary(right, rw, true), x0 + 1, rw);
    const int y1 = std::clamp(alignedBoundary(bottom, rh, true), y0 + 1, rh);
    const auto horizontal = makeAxis(x0, x1, rw, width, swapped ? inputInfo.height : inputInfo.width,
                                    bool(flipH) != (turns == 1 || turns == 2));
    const auto vertical = makeAxis(y0, y1, rh, height, swapped ? inputInfo.width : inputInfo.height,
                                  bool(flipV) != (turns == 2 || turns == 3));

    const auto type = env->GetObjectClass(source);
    if (!type) return nullptr;
    const auto recycle = env->GetMethodID(type, "recycle", "()V");
    if (!recycle) return nullptr;
    BitmapTarget target{env, createSrgbBitmap(env, type, width, height), recycle};
    if (!target.bitmap || env->ExceptionCheck()) return nullptr;
    AndroidBitmapInfo outputInfo{};
    if (!bitmapInfo(env, target.bitmap, outputInfo)) return fail(env, state, "Unable to access CPU viewport output");
    LockedPixels input{env, source}, output{env, target.bitmap};
    if (!input.lock() || !output.lock()) return fail(env, state, "Unable to lock CPU viewport pixels");

    const bool straight = (inputInfo.flags & ANDROID_BITMAP_FLAGS_ALPHA_MASK) == ANDROID_BITMAP_FLAGS_ALPHA_UNPREMUL;
    for (int y = 0; y < height; ++y) {
        if (y % 32 == 0 && (env->CallBooleanMethod(progress, current) != JNI_TRUE || env->ExceptionCheck()))
            return fail(env, "java/util/concurrent/CancellationException", "CPU viewport cancelled");
        auto* row = output.pixels + size_t(y) * outputInfo.stride;
        const auto v = vertical.at(y);
        for (int x = 0; x < width; ++x) {
            const auto u = horizontal.at(x);
            sample(row + x * 4, input.pixels, inputInfo.stride, swapped ? v : u, swapped ? u : v, straight);
        }
    }
    const auto result = target.bitmap;
    target.bitmap = nullptr;
    return result;
}
