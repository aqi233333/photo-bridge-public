#include "portrait_skin_core.h"
#include "pb_log.h"
#include <android/bitmap.h>
#include <cstdint>
#include <jni.h>
#include <new>

namespace {
struct PixelLock {
    JNIEnv *env;
    jobject bitmap;
    void *pixels = nullptr;
    PixelLock(JNIEnv *e, jobject b) : env(e), bitmap(b) {
        if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != 0)
            throw std::runtime_error("lock");
    }
    ~PixelLock() { AndroidBitmap_unlockPixels(env, bitmap); }
};
struct CheckGuard {
    ~CheckGuard() { photobridge_skin::checkCurrent = nullptr; }
};
}

extern "C" JNIEXPORT jint JNICALL
Java_com_photobridge_engine_color_NativePortraitSkin_nativeSkin(JNIEnv *env, jclass, jobject bitmap, jfloatArray xyzArray,
                                                                 jfloatArray maskArray, jint mw, jint mh, jdoubleArray parameterArray, jintArray boundsArray, jlong budget, jobject current) {
    using namespace photobridge_skin;
    AndroidBitmapInfo info{};
    if (!bitmap || !xyzArray || !maskArray || !parameterArray || !boundsArray || !current || budget <= 0 ||
        AndroidBitmap_getInfo(env, bitmap, &info) != 0 || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || info.width < 32 || info.height < 32 ||
        info.width > 32768 || info.height > 32768 || (uint64_t)info.width * info.height > 100000000 || info.stride < info.width * 4u ||
        mw < 32 || mh < 32 || mw > 2048 || mh > 2048 || env->GetArrayLength(xyzArray) != 1434 ||
        env->GetArrayLength(maskArray) != (jlong)mw * mh || env->GetArrayLength(parameterArray) != 10 || env->GetArrayLength(boundsArray) != 4)
        return -1;
    try {
        float xyz[1434];
        double p[10];
        int box[4];
        env->GetFloatArrayRegion(xyzArray, 0, 1434, xyz);
        env->GetDoubleArrayRegion(parameterArray, 0, 10, p);
        env->GetIntArrayRegion(boundsArray, 0, 4, box);
        if (env->ExceptionCheck())
            return -1;
        for (float v : xyz)
            if (!std::isfinite(v) || std::abs(v) > 16)
                return -1;
        for (int i = 0; i < 10; ++i)
            if (!std::isfinite(p[i]) || p[i] > (double)1 || p[i] < (double)((i == 4 || i == 7) ? -1 : 0))
                return -1;
        const int x0 = box[0], y0 = box[1], w = box[2], h = box[3];
        if (x0 < 0 || y0 < 0 || w < 0 || h < 0 || (uint64_t)x0 + w > info.width || (uint64_t)y0 + h > info.height)
            return -1;
        const uint64_t cost = (uint64_t)info.width * info.height * 12 + (uint64_t)mw * mh * 64 + 2u * 1024 * 1024 + (uint64_t)w * h * 192;
        if (cost > (uint64_t)budget)
            return -4;
        jclass type = env->GetObjectClass(current);
        const jmethodID get = env->GetMethodID(type, "getAsBoolean", "()Z");
        if (!get || env->ExceptionCheck())
            return -1;
        CheckGuard guard;
        checkCurrent = [&] { if(env->ExceptionCheck() || !env->CallBooleanMethod(current,get) || env->ExceptionCheck()) throw Cancelled{}; };
        checkpoint();
        if (w < 3 || h < 3)
            return 0;
        std::vector<float> raw((size_t)mw * mh);
        env->GetFloatArrayRegion(maskArray, 0, (jsize)raw.size(), raw.data());
        if (env->ExceptionCheck())
            return -1;
        for (float v : raw)
            if (!std::isfinite(v) || v < 0 || v > 1)
                return -13;
        Landmarks lm;
        lm.x.resize(478);
        lm.y.resize(478);
        for (int i = 0; i < 478; ++i) {
            lm.x[i] = xyz[i * 3] * info.width - .5f - x0;
            lm.y[i] = xyz[i * 3 + 1] * info.height - .5f - y0;
        }
        const float fw = faceWidthOf(lm), chin0 = lm.y[152] - fw * .04f, chin1 = lm.y[152] + fw * .12f;
        const float faceAmount = (float)p[8], neckAmount = (float)p[9];
        Image input;
        input.w = w;
        input.h = h;
        input.px.resize((size_t)w * h * 3);
        std::vector<float> skin((size_t)w * h);
        PixelLock locked(env, bitmap);
        const bool premul = (info.flags & ANDROID_BITMAP_FLAGS_ALPHA_MASK) == ANDROID_BITMAP_FLAGS_ALPHA_PREMUL;
        for (int y = 0; y < h; ++y) {
            if ((y & 15) == 0)
                checkpoint();
            const auto *row = (const uint8_t *)locked.pixels + (size_t)(y + y0) * info.stride + (size_t)x0 * 4;
            for (int x = 0; x < w; ++x) {
                const auto *px = row + x * 4;
                const float alpha = px[3] / 255.f;
                for (int c = 0; c < 3; ++c)
                    input.px[((size_t)y * w + x) * 3 + c] = premul ? (alpha > 0 ? std::clamp(px[c] / 255.f / alpha, 0.f, 1.f) : 0.f) : px[c] / 255.f;
                float fx = (x + x0 + .5f) * mw / info.width - .5f, fy = (y + y0 + .5f) * mh / info.height - .5f;
                fx = std::clamp(fx, 0.f, float(mw - 1));
                fy = std::clamp(fy, 0.f, float(mh - 1));
                int sx = (int)fx, sy = (int)fy, sx1 = std::min(mw - 1, sx + 1), sy1 = std::min(mh - 1, sy + 1);
                float tx = fx - sx, ty = fy - sy;
                const float weight = (raw[(size_t)sy * mw + sx] * (1 - tx) + raw[(size_t)sy * mw + sx1] * tx) * (1 - ty) + (raw[(size_t)sy1 * mw + sx] * (1 - tx) + raw[(size_t)sy1 * mw + sx1] * tx) * ty;
                const float neck = smoothstepf(chin0, chin1, (float)y);
                skin[(size_t)y * w + x] = alpha > 0 ? weight * (faceAmount * (1 - neck) + neckAmount * neck) : 0.f;
            }
        }
        const auto protect = featureProtection(lm, w, h);
        for (size_t i = 0; i < skin.size(); ++i)
            skin[i] *= 1.f - protect[i];
        checkpoint();
        Image result = input;
        if (p[0] > 0)
            result = smoothSkin(result, skin, (float)p[0], (float)p[1], scaledRadius(fw, 14));
        checkpoint();
        if (p[2] > 0)
            result = skinTone(result, skin, 0, (float)p[2]);
        checkpoint();
        if (p[3] > 0)
            result = skinTone(result, skin, 1, (float)p[3]);
        checkpoint();
        if (p[4] != 0)
            result = skinTone(result, skin, p[4] > 0 ? 3 : 2, (float)std::abs(p[4]));
        checkpoint();
        if (p[5] > 0)
            result = skinUnify(result, skin, (float)p[5], fw);
        checkpoint();
        if (p[6] > 0 || p[7] != 0)
            result = skinFinish(result, skin, (float)p[6], (float)p[7], fw);
        checkpoint();
        for (int y = 0; y < h; ++y) {
            if ((y & 15) == 0)
                checkpoint();
            auto *row = (uint8_t *)locked.pixels + (size_t)(y + y0) * info.stride + (size_t)x0 * 4;
            for (int x = 0; x < w; ++x) {
                auto *px = row + x * 4;
                if (px[3] == 0)
                    continue;
                const float factor = premul ? px[3] / 255.f : 1.f;
                for (int c = 0; c < 3; ++c)
                    px[c] = (uint8_t)std::lround(std::clamp(result.px[((size_t)y * w + x) * 3 + c], 0.f, 1.f) * factor * 255.f);
            }
        }
        return 0;
    } catch (const Cancelled &) {
        PB_LOGD("PBColor", "portrait skin render cancelled");
        return -2;
    } catch (const std::bad_alloc &) {
        PB_LOGE("PBColor", "portrait skin render out of memory");
        return -4;
    } catch (...) {
        PB_LOGE("PBColor", "portrait skin render failed");
        return -1;
    }
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_photobridge_engine_color_NativePortraitSkin_nativeSkinProtection(JNIEnv *env, jclass, jfloatArray xyzArray, jint width, jint height) {
    using namespace photobridge_skin;
    if (!xyzArray || env->GetArrayLength(xyzArray) != 1434 || width < 1 || height < 1 || width > 32768 || height > 32768 || (int64_t)width * height > 100000000)
        return nullptr;
    try {
        float xyz[1434];
        env->GetFloatArrayRegion(xyzArray, 0, 1434, xyz);
        if (env->ExceptionCheck())
            return nullptr;
        for (float v : xyz)
            if (!std::isfinite(v) || std::abs(v) > 16)
                return nullptr;
        Landmarks lm;
        lm.x.resize(478);
        lm.y.resize(478);
        for (int i = 0; i < 478; ++i) {
            lm.x[i] = xyz[i * 3] * (float)width - .5f;
            lm.y[i] = xyz[i * 3 + 1] * (float)height - .5f;
        }
        auto protect = featureProtection(lm, (int)width, (int)height);
        jfloatArray out = env->NewFloatArray((jsize)protect.size());
        if (!out)
            return nullptr;
        env->SetFloatArrayRegion(out, 0, (jsize)protect.size(), protect.data());
        return out;
    } catch (...) {
        PB_LOGE("PBColor", "portrait skin protection failed");
        return nullptr;
    }
}
