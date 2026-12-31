
#include "pbstitch/stitch.h"
#include "pb_composite.h"
#include "pb_astro_session.h"
#include "pb_gpu_composite.h"
#include "pb_png_tiles.h"
#include "pb_panorama.h"
#include "pb_stack.h"
#include "pb_log.h"

#include <jni.h>
#include <android/bitmap.h>

#include <chrono>
#include <cmath>
#include <cstdint>
#include <mutex>
#include <new>
#include <stdexcept>
#include <string_view>
#include <unordered_map>
#include <string>
#include <vector>

namespace {

using namespace pbstitch;

constexpr const char* kJniInvalidArgument = "STITCH_JNI_INVALID_ARGUMENT";

struct CallbackBridge {
    JNIEnv* env = nullptr;
    jobject callbacks = nullptr;
    jmethodID progressId = nullptr;
    jmethodID cancelledId = nullptr;

    CallbackBridge(JNIEnv* jniEnv, jobject object) : env(jniEnv), callbacks(object) {
        if (!callbacks) return;
        jclass cls = env->GetObjectClass(callbacks);
        if (!cls) return;
        progressId = env->GetMethodID(cls, "onProgress", "(Ljava/lang/String;D)V");
        if (progressId) cancelledId = env->GetMethodID(cls, "isCancelled", "()Z");
        env->DeleteLocalRef(cls);
    }

    bool valid() const { return callbacks && progressId && cancelledId; }

    ProgressFn progress() const {
        if (!valid()) return nullptr;
        JNIEnv* jniEnv = env;
        jobject target = callbacks;
        jmethodID method = progressId;
        return [jniEnv, target, method](const char* stage, double fraction) {
            if (jniEnv->ExceptionCheck()) return;
            jstring name = jniEnv->NewStringUTF(stage ? stage : "");
            if (name) {
                jniEnv->CallVoidMethod(target, method, name, static_cast<jdouble>(fraction));
                jniEnv->DeleteLocalRef(name);
            }
            if (jniEnv->ExceptionCheck()) throw std::runtime_error(kErrCancelled);
        };
    }

    CancelFn cancel() const {
        if (!valid()) return nullptr;
        JNIEnv* jniEnv = env;
        jobject target = callbacks;
        jmethodID method = cancelledId;
        return [jniEnv, target, method]() -> bool {
            if (jniEnv->ExceptionCheck()) return true;
            const jboolean value = jniEnv->CallBooleanMethod(target, method);
            return jniEnv->ExceptionCheck() || value == JNI_TRUE;
        };
    }
};

struct NativeResultFields {
    jclass cls = nullptr;
    jmethodID ctor = nullptr;
    jfieldID code = nullptr;
    jfieldID message = nullptr;
    jfieldID argb = nullptr;
    jfieldID width = nullptr;
    jfieldID height = nullptr;
    jfieldID frames = nullptr;
    jfieldID frameWidths = nullptr;
    jfieldID frameHeights = nullptr;
    jfieldID transforms = nullptr;
    jfieldID pairs = nullptr;
    jfieldID canvasWidth = nullptr;
    jfieldID canvasHeight = nullptr;
    jfieldID referenceIndex = nullptr;
    jfieldID rejectedMask = nullptr;
    jfieldID offsetX = nullptr;
    jfieldID offsetY = nullptr;
    jfieldID workingWidth = nullptr;
    jfieldID workingHeight = nullptr;
    jfieldID totalMs = nullptr;
    jfieldID backend = nullptr;
    jfieldID fallbackReason = nullptr;

    bool init(JNIEnv* env) {
        cls = env->FindClass("com/photobridge/stitch/nativebridge/NativeResult");
        if (!cls) return false;
        ctor = env->GetMethodID(cls, "<init>", "()V");
        code = env->GetFieldID(cls, "code", "Ljava/lang/String;");
        message = env->GetFieldID(cls, "message", "Ljava/lang/String;");
        argb = env->GetFieldID(cls, "argb", "[I");
        width = env->GetFieldID(cls, "width", "I");
        height = env->GetFieldID(cls, "height", "I");
        frames = env->GetFieldID(cls, "frames", "[[I");
        frameWidths = env->GetFieldID(cls, "frameWidths", "[I");
        frameHeights = env->GetFieldID(cls, "frameHeights", "[I");
        transforms = env->GetFieldID(cls, "transforms", "[D");
        pairs = env->GetFieldID(cls, "pairs", "[D");
        canvasWidth = env->GetFieldID(cls, "canvasWidth", "I");
        canvasHeight = env->GetFieldID(cls, "canvasHeight", "I");
        referenceIndex = env->GetFieldID(cls, "referenceIndex", "I");
        rejectedMask = env->GetFieldID(cls, "rejectedMask", "J");
        offsetX = env->GetFieldID(cls, "offsetX", "D");
        offsetY = env->GetFieldID(cls, "offsetY", "D");
        workingWidth = env->GetFieldID(cls, "workingWidth", "I");
        workingHeight = env->GetFieldID(cls, "workingHeight", "I");
        totalMs = env->GetFieldID(cls, "totalMs", "D");
        backend = env->GetFieldID(cls, "backend", "Ljava/lang/String;");
        fallbackReason = env->GetFieldID(cls, "fallbackReason", "Ljava/lang/String;");
        return !env->ExceptionCheck() && ctor && code && message && argb && width && height &&
               frames && frameWidths && frameHeights && transforms && pairs && canvasWidth &&
               canvasHeight && referenceIndex && rejectedMask && offsetX && offsetY && workingWidth && workingHeight && totalMs &&
               backend && fallbackReason;
    }

    jobject create(JNIEnv* env) const { return env->NewObject(cls, ctor); }
};

void setString(JNIEnv* env, jobject obj, jfieldID field, const std::string& value) {
    if (env->ExceptionCheck()) return;
    jstring str = env->NewStringUTF(value.c_str());
    if (!str) return;
    env->SetObjectField(obj, field, str);
    env->DeleteLocalRef(str);
}

jintArray toIntArray(JNIEnv* env, const std::vector<uint32_t>& values) {
    jintArray array = env->NewIntArray(static_cast<jsize>(values.size()));
    if (!array) return nullptr;
    if (!values.empty()) {
        env->SetIntArrayRegion(
            array, 0, static_cast<jsize>(values.size()),
            reinterpret_cast<const jint*>(values.data()));
    }
    return array;
}

jdoubleArray toDoubleArray(JNIEnv* env, const std::vector<double>& values) {
    jdoubleArray array = env->NewDoubleArray(static_cast<jsize>(values.size()));
    if (!array) return nullptr;
    if (!values.empty()) {
        env->SetDoubleArrayRegion(array, 0, static_cast<jsize>(values.size()), values.data());
    }
    return array;
}

jobject makeResult(JNIEnv* env, NativeResultFields& fields) {
    if (env->ExceptionCheck() || !fields.init(env)) return nullptr;
    return fields.create(env);
}

jobject errorResult(JNIEnv* env, NativeResultFields& fields, const char* code, const char* message) {
    PB_LOGW("PBStitch", "native error %s: %s", code, message);
    jobject obj = makeResult(env, fields);
    if (!obj) return nullptr;
    setString(env, obj, fields.code, code);
    setString(env, obj, fields.message, message);
    return obj;
}

void setImage(JNIEnv* env, jobject obj, const NativeResultFields& fields, const ArgbImage& image) {
    env->SetIntField(obj, fields.width, image.width);
    env->SetIntField(obj, fields.height, image.height);
    jintArray argb = toIntArray(env, image.argb);
    if (env->ExceptionCheck()) return;
    env->SetObjectField(obj, fields.argb, argb);
    env->DeleteLocalRef(argb);
}

void setCanvas(JNIEnv* env, jobject obj, const NativeResultFields& fields, const CanvasPlan& canvas) {
    env->SetIntField(obj, fields.canvasWidth, canvas.width);
    env->SetIntField(obj, fields.canvasHeight, canvas.height);
    env->SetIntField(obj, fields.referenceIndex, canvas.referenceIndex);
    env->SetLongField(obj, fields.rejectedMask, static_cast<jlong>(canvas.rejectedMask));
    env->SetDoubleField(obj, fields.offsetX, canvas.offsetX);
    env->SetDoubleField(obj, fields.offsetY, canvas.offsetY);
}

std::vector<double> flattenTransforms(const std::vector<Affine>& transforms) {
    std::vector<double> out;
    out.reserve(transforms.size() * 6);
    for (const Affine& m : transforms) {
        out.push_back(m.a);
        out.push_back(m.b);
        out.push_back(m.tx);
        out.push_back(m.c);
        out.push_back(m.d);
        out.push_back(m.ty);
    }
    return out;
}

std::vector<double> flattenPairs(const std::vector<AlignStats>& pairs) {
    std::vector<double> out;
    out.reserve(pairs.size() * 8);
    for (const AlignStats& s : pairs) {
        out.push_back(s.featuresRef);
        out.push_back(s.featuresMov);
        out.push_back(s.matches);
        out.push_back(s.inliers);
        out.push_back(s.inlierRatio);
        out.push_back(s.ncc);
        out.push_back(s.trusted ? 1.0 : 0.0);
        out.push_back(s.refinementRms);
    }
    return out;
}

bool parseAlignConfig(
    JNIEnv* env,
    jintArray ints,
    jdoubleArray doubles,
    AlignConfig* out,
    std::string* error) {
    if (!ints || !doubles) {
        *error = "align config arrays are required";
        return false;
    }
    jsize intCount = env->GetArrayLength(ints);
    jsize doubleCount = env->GetArrayLength(doubles);
    if (intCount != 8 || doubleCount != 4) {
        *error = "align config has the wrong length";
        return false;
    }
    jint iv[8];
    jdouble dv[4];
    env->GetIntArrayRegion(ints, 0, 8, iv);
    env->GetDoubleArrayRegion(doubles, 0, 4, dv);
    if (env->ExceptionCheck()) {
        *error = "align config copy failed";
        return false;
    }
    out->maxFeatures = iv[0];
    out->pyramidLevels = iv[1];
    out->fastThreshold = iv[2];
    out->descriptorBytes = iv[3];
    out->ransacIterations = iv[4];
    out->minInliers = iv[5];
    out->seed = (static_cast<uint64_t>(static_cast<uint32_t>(iv[7])) << 32) |
                static_cast<uint32_t>(iv[6]);
    out->matchRatio = static_cast<float>(dv[0]);
    out->ransacThresholdPx = dv[1];
    out->minInlierRatio = dv[2];
    out->minNcc = dv[3];
    if (out->maxFeatures < 16 || out->pyramidLevels < 1 || out->descriptorBytes < 8 ||
        out->ransacIterations < 32 || out->minInliers < 4 || !(out->matchRatio > 0.0f) ||
        !(out->ransacThresholdPx > 0.0) || !(out->minInlierRatio > 0.0) || !(out->minNcc >= 0.0)) {
        *error = "align config values are out of range";
        return false;
    }
    return true;
}

bool readFusionConfig(jint mode, jint blend, jint astroBlend, StitchConfig& config) {
    if (mode < int(StitchMode::Panorama) || mode > int(StitchMode::StarStack) ||
        blend < int(ExposureBlend::Average) || blend > int(ExposureBlend::Multiply) ||
        astroBlend < int(AstroBlend::Mean) || astroBlend > int(AstroBlend::SigmaClip)) return false;
    config.mode = static_cast<StitchMode>(mode);
    config.exposureBlend = static_cast<ExposureBlend>(blend);
    config.astroBlend = static_cast<AstroBlend>(astroBlend);
    return true;
}

bool parseConfig(
    JNIEnv* env,
    jint workingLongEdge,
    jint maxFrames,
    jdouble featherFraction,
    jdouble featherMinPx,
    jint fillArgb,
    jlong maxOutputPixels,
    jint mode,
    jint exposureBlend,
    jint astroBlend,
    jintArray alignInts,
    jdoubleArray alignDoubles,
    StitchConfig* out,
    std::string* error) {
    if (workingLongEdge < 64 || maxFrames < 2 || maxFrames > detail::kMaxAstroBatch ||
        !std::isfinite(featherFraction) || !std::isfinite(featherMinPx) ||
        featherFraction < 0.0 || featherMinPx < 0.0 ||
        maxOutputPixels <= 0 || !readFusionConfig(mode, exposureBlend, astroBlend, *out) ||
        (!detail::isAstro(out->mode) && maxFrames > 32)) {
        *error = "stitch config values are out of range";
        return false;
    }
    out->workingLongEdge = workingLongEdge;
    out->maxFrames = maxFrames;
    out->featherFraction = featherFraction;
    out->featherMinPx = featherMinPx;
    out->fillArgb = static_cast<uint32_t>(fillArgb);
    out->maxOutputPixels = maxOutputPixels;
    if (!parseAlignConfig(env, alignInts, alignDoubles, &out->align, error)) return false;
    if (env->ExceptionCheck()) {
        *error = "align config copy failed";
        return false;
    }
    return true;
}

bool readFrames(
    JNIEnv* env,
    jobjectArray framesArray,
    jintArray widths,
    jintArray heights,
    std::vector<ArgbImage>* frames,
    std::string* error) {
    if (!framesArray || !widths || !heights) {
        *error = "frames are required";
        return false;
    }
    const jsize count = env->GetArrayLength(framesArray);
    if (count < 1 || count > detail::kMaxAstroBatch || env->GetArrayLength(widths) != count ||
        env->GetArrayLength(heights) != count) {
        *error = "frames/size arrays disagree";
        return false;
    }
    std::vector<jint> w(static_cast<size_t>(count));
    std::vector<jint> h(static_cast<size_t>(count));
    env->GetIntArrayRegion(widths, 0, count, w.data());
    env->GetIntArrayRegion(heights, 0, count, h.data());
    if (env->ExceptionCheck()) {
        *error = "frame sizes could not be read";
        return false;
    }
    frames->clear();
    frames->reserve(static_cast<size_t>(count));
    for (jsize i = 0; i < count; ++i) {
        const jint width = w[static_cast<size_t>(i)];
        const jint height = h[static_cast<size_t>(i)];
        if (width <= 0 || height <= 0) {
            *error = "frame size is not positive";
            return false;
        }
        jintArray pixels = static_cast<jintArray>(env->GetObjectArrayElement(framesArray, i));
        if (!pixels) {
            *error = "frame pixels are missing";
            return false;
        }
        const jsize length = env->GetArrayLength(pixels);
        if (static_cast<int64_t>(width) * height != length) {
            env->DeleteLocalRef(pixels);
            *error = "frame buffer does not match its size";
            return false;
        }
        ArgbImage image;
        image.width = width;
        image.height = height;
        image.argb.resize(static_cast<size_t>(length));
        env->GetIntArrayRegion(pixels, 0, length, reinterpret_cast<jint*>(image.argb.data()));
        env->DeleteLocalRef(pixels);
        if (env->ExceptionCheck()) {
            *error = "frame pixels could not be read";
            return false;
        }
        frames->push_back(std::move(image));
    }
    return true;
}

bool readArgb(
    JNIEnv* env,
    jintArray pixels,
    int width,
    int height,
    ArgbImage* image,
    std::string* error) {
    if (!pixels || width <= 0 || height <= 0) {
        *error = "image buffer is missing or has a non-positive size";
        return false;
    }
    const int64_t expected = static_cast<int64_t>(width) * height;
    if (expected != env->GetArrayLength(pixels)) {
        *error = "image buffer does not match its size";
        return false;
    }
    image->width = width;
    image->height = height;
    image->argb.resize(static_cast<size_t>(expected));
    env->GetIntArrayRegion(pixels, 0, static_cast<jsize>(expected),
                           reinterpret_cast<jint*>(image->argb.data()));
    if (env->ExceptionCheck()) {
        *error = "image buffer could not be read";
        return false;
    }
    return true;
}

bool readTransforms(
    JNIEnv* env,
    jdoubleArray array,
    int expected,
    std::vector<Affine>* out,
    std::string* error) {
    if (!array || env->GetArrayLength(array) != expected * 6) {
        *error = "transforms array has the wrong length";
        return false;
    }
    std::vector<double> values(static_cast<size_t>(expected) * 6);
    env->GetDoubleArrayRegion(array, 0, static_cast<jsize>(values.size()), values.data());
    if (env->ExceptionCheck()) {
        *error = "transforms could not be read";
        return false;
    }
    out->clear();
    out->reserve(static_cast<size_t>(expected));
    for (int i = 0; i < expected; ++i) {
        const double* v = values.data() + static_cast<size_t>(i) * 6;
        Affine m;
        m.a = v[0];
        m.b = v[1];
        m.tx = v[2];
        m.c = v[3];
        m.d = v[4];
        m.ty = v[5];
        out->push_back(m);
    }
    return true;
}

std::mutex sessionsMutex;
std::unordered_map<jlong, std::shared_ptr<detail::AstroSession>> sessions;
jlong nextSession = 1;

std::shared_ptr<detail::AstroSession> lookupSession(jlong id) {
    std::lock_guard lock(sessionsMutex);
    const auto item = sessions.find(id);
    return item == sessions.end() ? nullptr : item->second;
}

class AstroOperation {
public:
    explicit AstroOperation(detail::AstroSession& session)
        : session_(session), acquired_(!session.busy.test_and_set(std::memory_order_acquire)) {}
    ~AstroOperation() {
        if (acquired_) session_.busy.clear(std::memory_order_release);
    }
    AstroOperation(const AstroOperation&) = delete;
    AstroOperation& operator=(const AstroOperation&) = delete;
    explicit operator bool() const { return acquired_ && !session_.closed; }

private:
    detail::AstroSession& session_;
    bool acquired_;
};

std::string outputPath(JNIEnv* env, jbyteArray path) {
    if (!path) return {};
    const auto length = env->GetArrayLength(path);
    if (length <= 0 || length > 4096) throw std::runtime_error("STITCH_OUTPUT_IO_FAILED");
    std::string value(size_t(length), '\0');
    env->GetByteArrayRegion(path, 0, length, reinterpret_cast<jbyte*>(value.data()));
    if (env->ExceptionCheck() || value.find('\0') != std::string::npos)
        throw std::runtime_error("STITCH_OUTPUT_IO_FAILED");
    return value;
}

jobject stitchObject(JNIEnv* env, NativeResultFields& fields, const StitchResult& result,
                     const char* backend, const std::string& fallback) {
    if (!result.ok()) return errorResult(env, fields, result.code.c_str(), result.message.c_str());
    if (!fallback.empty()) PB_LOGW("PBStitch", "compositor fallback: %s", fallback.c_str());
    jobject obj = makeResult(env, fields);
    if (!obj) return nullptr;
    if (!result.image.argb.empty()) setImage(env, obj, fields, result.image);
    if (env->ExceptionCheck()) return nullptr;
    const auto& info = result.diagnostics;
    setCanvas(env, obj, fields, info.canvas);
    jdoubleArray transformArray = toDoubleArray(env, flattenTransforms(info.transforms));
    if (env->ExceptionCheck()) return nullptr;
    jdoubleArray pairArray = toDoubleArray(env, flattenPairs(info.pairs));
    if (env->ExceptionCheck()) return nullptr;
    env->SetObjectField(obj, fields.transforms, transformArray);
    env->SetObjectField(obj, fields.pairs, pairArray);
    env->DeleteLocalRef(transformArray);
    env->DeleteLocalRef(pairArray);
    env->SetIntField(obj, fields.workingWidth, info.workingWidth);
    env->SetIntField(obj, fields.workingHeight, info.workingHeight);
    env->SetDoubleField(obj, fields.totalMs, info.totalMs);
    setString(env, obj, fields.backend, backend);
    if (!fallback.empty()) setString(env, obj, fields.fallbackReason, fallback);
    return obj;
}

jobject sessionError(JNIEnv* env, NativeResultFields& fields, const std::exception& error) {
    if (env->ExceptionCheck()) return nullptr;
    const std::string_view code(error.what());
    if (code.substr(0, 7) == "STITCH_") return errorResult(env, fields, error.what(), "");
    return errorResult(env, fields, kErrInternal, error.what());
}

}

extern "C" JNIEXPORT jobject JNICALL
Java_com_photobridge_stitch_nativebridge_NativeStitch_nativeStitch(
    JNIEnv* env,
    jclass,
    jobjectArray framesArray,
    jintArray widths,
    jintArray heights,
    jint workingLongEdge,
    jint maxFrames,
    jdouble featherFraction,
    jdouble featherMinPx,
    jint fillArgb,
    jlong maxOutputPixels,
    jint mode,
    jint exposureBlend,
    jint astroBlend,
    jintArray alignInts,
    jdoubleArray alignDoubles,
    jboolean useGpu,
    jboolean requireGpu,
    jlong gpuMinOutputPixels,
    jobject callbacks) {
    NativeResultFields fields;
    try {
        StitchConfig config;
        std::string error;
        if (!parseConfig(env, workingLongEdge, maxFrames, featherFraction, featherMinPx, fillArgb,
                     maxOutputPixels, mode, exposureBlend, astroBlend, alignInts, alignDoubles, &config, &error)) {
            return errorResult(env, fields, kJniInvalidArgument, error.c_str());
        }
        std::vector<ArgbImage> frames;
        if (!readFrames(env, framesArray, widths, heights, &frames, &error)) {
            return errorResult(env, fields, kJniInvalidArgument, error.c_str());
        }
        CallbackBridge bridge(env, callbacks);
        if (env->ExceptionCheck()) return nullptr;
        const char* backend = "cpu";
        std::string fallbackReason;
        const auto composite = [&](const std::vector<ArgbImage>& inputs, const std::vector<Affine>& transforms,
                                   const CanvasPlan& canvas, const StitchConfig& settings,
                                   const ProgressFn& progress, const CancelFn& cancel) {
            if (useGpu == JNI_TRUE) {
                if (int64_t(canvas.width) * canvas.height < gpuMinOutputPixels) {
                    fallbackReason = "canvas " + std::to_string(canvas.width) + "x" +
                                     std::to_string(canvas.height) + " below gpuMinOutputPixels";
                } else {
                    try {
                        auto output = detail::compositeGpu(inputs, transforms, canvas, settings, progress, cancel);
                        backend = "gpu";
                        return output;
                    } catch (const detail::GpuUnavailable& error) {
                        fallbackReason = error.what();
                    }
                }
            }
            if (cancel && cancel()) throw std::runtime_error(kErrCancelled);
            if (requireGpu == JNI_TRUE) throw std::runtime_error("STITCH_GPU_UNAVAILABLE");
            return compositeCpu(inputs, transforms, canvas, settings, progress, cancel);
        };
        const StitchResult result = detail::stitchWithCompositor(frames, config, bridge.progress(), bridge.cancel(), composite);
        return stitchObject(env, fields, result, backend, fallbackReason);
    } catch (const std::bad_alloc&) {
        return errorResult(env, fields, kErrBudgetExceeded, "insufficient native working memory");
    } catch (const std::exception& e) {
        return errorResult(env, fields, kErrInternal, e.what());
    }
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_photobridge_stitch_nativebridge_NativeStitch_nativePlan(
    JNIEnv* env,
    jclass,
    jobjectArray framesArray,
    jintArray widths,
    jintArray heights,
    jint workingLongEdge,
    jint maxFrames,
    jdouble featherFraction,
    jdouble featherMinPx,
    jint fillArgb,
    jlong maxOutputPixels,
    jint mode,
    jint exposureBlend,
    jint astroBlend,
    jintArray alignInts,
    jdoubleArray alignDoubles,
    jobject callbacks) {
    NativeResultFields fields;
    try {
        StitchConfig config;
        std::string error;
        if (!parseConfig(env, workingLongEdge, maxFrames, featherFraction, featherMinPx, fillArgb,
                     maxOutputPixels, mode, exposureBlend, astroBlend, alignInts, alignDoubles, &config, &error)) {
            return errorResult(env, fields, kJniInvalidArgument, error.c_str());
        }
        std::vector<ArgbImage> frames;
        if (!readFrames(env, framesArray, widths, heights, &frames, &error)) {
            return errorResult(env, fields, kJniInvalidArgument, error.c_str());
        }
        CallbackBridge bridge(env, callbacks);
        if (env->ExceptionCheck()) return nullptr;
        StitchPlan plan = planStitch(frames, config, bridge.progress(), bridge.cancel());
        jobject obj = makeResult(env, fields);
        if (!obj) return nullptr;
        if (!plan.ok()) {
            setString(env, obj, fields.code, plan.code);
            setString(env, obj, fields.message, plan.message);
            return obj;
        }
        const std::vector<double> transforms = flattenTransforms(plan.transforms);
        const std::vector<double> pairs = flattenPairs(plan.pairs);
        jdoubleArray transformArray = toDoubleArray(env, transforms);
        if (env->ExceptionCheck()) return nullptr;
        jdoubleArray pairArray = toDoubleArray(env, pairs);
        if (env->ExceptionCheck()) return nullptr;
        env->SetObjectField(obj, fields.transforms, transformArray);
        env->SetObjectField(obj, fields.pairs, pairArray);
        env->DeleteLocalRef(transformArray);
        env->DeleteLocalRef(pairArray);
        setCanvas(env, obj, fields, plan.canvas);
        env->SetIntField(obj, fields.workingWidth, plan.workingWidth);
        env->SetIntField(obj, fields.workingHeight, plan.workingHeight);
        return obj;
    } catch (const std::bad_alloc&) {
        return errorResult(env, fields, kErrBudgetExceeded, "insufficient native working memory");
    } catch (const std::exception& e) {
        return errorResult(env, fields, kErrInternal, e.what());
    }
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_photobridge_stitch_nativebridge_NativeStitch_nativeComposite(
    JNIEnv* env,
    jclass,
    jobjectArray framesArray,
    jintArray widths,
    jintArray heights,
    jdoubleArray transformsArray,
    jint canvasWidth,
    jint canvasHeight,
    jdouble offsetX,
    jdouble offsetY,
    jint referenceIndex,
    jlong rejectedMask,
    jint mode,
    jint exposureBlend,
    jint astroBlend,
    jdouble featherFraction,
    jdouble featherMinPx,
    jint fillArgb,
    jobject callbacks) {
    NativeResultFields fields;
    try {
        std::string error;
        std::vector<ArgbImage> frames;
        if (!readFrames(env, framesArray, widths, heights, &frames, &error)) {
            return errorResult(env, fields, kJniInvalidArgument, error.c_str());
        }
        std::vector<Affine> transforms;
        if (!readTransforms(env, transformsArray, static_cast<int>(frames.size()), &transforms, &error)) {
            return errorResult(env, fields, kJniInvalidArgument, error.c_str());
        }
        if (canvasWidth <= 0 || canvasHeight <= 0 ||
            !std::isfinite(offsetX) || !std::isfinite(offsetY) ||
            !std::isfinite(featherFraction) || !std::isfinite(featherMinPx) ||
            featherFraction < 0.0 || featherMinPx < 0.0) {
            return errorResult(env, fields, kJniInvalidArgument, "canvas or feather values are out of range");
        }
        CanvasPlan canvas;
        canvas.width = canvasWidth;
        canvas.height = canvasHeight;
        canvas.offsetX = offsetX;
        canvas.offsetY = offsetY;
        canvas.valid = true;
        canvas.referenceIndex = referenceIndex;
        canvas.rejectedMask = static_cast<uint64_t>(rejectedMask);
        StitchConfig config;
        if (!readFusionConfig(mode, exposureBlend, astroBlend, config)) {
            return errorResult(env, fields, kJniInvalidArgument, "invalid fusion configuration");
        }
        config.featherFraction = featherFraction;
        config.featherMinPx = featherMinPx;
        config.fillArgb = static_cast<uint32_t>(fillArgb);
        CallbackBridge bridge(env, callbacks);
        if (env->ExceptionCheck()) return nullptr;
        const ArgbImage image = compositeCpu(frames, transforms, canvas, config, bridge.progress(), bridge.cancel());
        jobject obj = makeResult(env, fields);
        if (!obj) return nullptr;
        setImage(env, obj, fields, image);
        if (env->ExceptionCheck()) return nullptr;
        setCanvas(env, obj, fields, canvas);
        return obj;
    } catch (const std::bad_alloc&) {
        return errorResult(env, fields, kErrBudgetExceeded, "insufficient native working memory");
    } catch (const std::exception& e) {
        const std::string what = e.what();
        if (what.rfind("STITCH_", 0) == 0) {
            return errorResult(env, fields, what.c_str(), "composite failed");
        }
        return errorResult(env, fields, kErrInternal, what.c_str());
    }
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_photobridge_stitch_nativebridge_NativeStitch_nativeAlign(
    JNIEnv* env,
    jclass,
    jintArray referencePixels,
    jint referenceWidth,
    jint referenceHeight,
    jintArray movingPixels,
    jint movingWidth,
    jint movingHeight,
    jintArray alignInts,
    jdoubleArray alignDoubles) {
    NativeResultFields fields;
    try {
        std::string error;
        AlignConfig alignConfig;
        if (!parseAlignConfig(env, alignInts, alignDoubles, &alignConfig, &error)) {
            return errorResult(env, fields, kJniInvalidArgument, error.c_str());
        }
        ArgbImage reference;
        ArgbImage moving;
        if (!readArgb(env, referencePixels, referenceWidth, referenceHeight, &reference, &error) ||
            !readArgb(env, movingPixels, movingWidth, movingHeight, &moving, &error)) {
            return errorResult(env, fields, kJniInvalidArgument, error.c_str());
        }
        const AlignResult result = estimateAffine(reference, moving, alignConfig);
        jobject obj = makeResult(env, fields);
        if (!obj) return nullptr;
        if (!result.ok()) {
            setString(env, obj, fields.code, result.code);
            setString(env, obj, fields.message, result.message);
        }
        const std::vector<double> transform = flattenTransforms({result.transform});
        if (env->ExceptionCheck()) return nullptr;
        jdoubleArray transformArray = toDoubleArray(env, transform);
        if (env->ExceptionCheck()) return nullptr;
        env->SetObjectField(obj, fields.transforms, transformArray);
        env->DeleteLocalRef(transformArray);
        const std::vector<double> stats = flattenPairs({result.stats});
        jdoubleArray statsArray = toDoubleArray(env, stats);
        if (env->ExceptionCheck()) return nullptr;
        env->SetObjectField(obj, fields.pairs, statsArray);
        env->DeleteLocalRef(statsArray);
        return obj;
    } catch (const std::bad_alloc&) {
        return errorResult(env, fields, kErrBudgetExceeded, "insufficient native working memory");
    } catch (const std::exception& e) {
        return errorResult(env, fields, kErrInternal, e.what());
    }
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_photobridge_stitch_nativebridge_NativeStitch_nativeOpenAstro(
    JNIEnv* env, jclass, jstring path, jint mode, jint exposureBlend, jint astroBlend,
    jint maxFrames, jint workingLongEdge, jdouble featherFraction, jdouble featherMinPx, jint fillArgb,
    jlong maxOutputPixels, jlong maxScratchBytes, jboolean preferGpu, jboolean requireGpu, jlong minGpuPixels,
    jintArray alignInts, jdoubleArray alignDoubles) {
    StitchConfig config;
    if (!path || maxScratchBytes <= 0 || minGpuPixels < 0) return 0;
    const char* chars = env->GetStringUTFChars(path, nullptr);
    if (!chars) return 0;
    struct PathChars {
        JNIEnv* env;
        jstring string;
        const char* chars;
        ~PathChars() { env->ReleaseStringUTFChars(string, chars); }
    } pinned{env, path, chars};
    try {
        std::string error;
        if (!parseConfig(env, workingLongEdge, maxFrames, featherFraction, featherMinPx, fillArgb, maxOutputPixels,
                         mode, exposureBlend, astroBlend, alignInts, alignDoubles, &config, &error)) return 0;
        auto session = std::make_shared<detail::AstroSession>(chars, config, maxScratchBytes,
                                                              preferGpu == JNI_TRUE, minGpuPixels, requireGpu == JNI_TRUE);
        std::lock_guard lock(sessionsMutex);
        if (nextSession == std::numeric_limits<jlong>::max()) return 0;
        const jlong id = nextSession++;
        sessions.emplace(id, std::move(session));
        return id;
    } catch (const std::exception&) {
        return 0;
    }
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_photobridge_stitch_nativebridge_NativeStitch_nativeAddAstro(
    JNIEnv* env, jclass, jlong id, jint width, jint height, jintArray pixels) {
    NativeResultFields fields;
    try {
        const auto session = lookupSession(id);
        if (!session) return errorResult(env, fields, kErrSessionState, "session is closed");
        const AstroOperation operation(*session);
        if (!operation) return errorResult(env, fields, kErrSessionState, "session is busy or closed");
        if (!pixels || width <= 0 || height <= 0 || int64_t(width) * height != env->GetArrayLength(pixels)) {
            return errorResult(env, fields, kErrFrameInvalid, "streamed frame dimensions do not match");
        }
        session->append(width, height, [&](size_t at, size_t count, uint32_t* out) {
            env->GetIntArrayRegion(pixels, jsize(at), jsize(count), reinterpret_cast<jint*>(out));
            if (env->ExceptionCheck()) throw std::runtime_error(kErrCancelled);
        });
        return makeResult(env, fields);
    } catch (const std::bad_alloc&) {
        return errorResult(env, fields, kErrBudgetExceeded, "insufficient native working memory");
    } catch (const std::exception& error) {
        return sessionError(env, fields, error);
    }
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_photobridge_stitch_nativebridge_NativeStitch_nativeAddBitmap(
    JNIEnv* env, jclass, jlong id, jobject bitmap, jint width, jint height, jobject callbacks) {
    NativeResultFields fields;
    try {
        const auto session = lookupSession(id);
        if (!session) return errorResult(env, fields, kErrSessionState, "session is closed");
        const AstroOperation operation(*session);
        if (!operation) return errorResult(env, fields, kErrSessionState, "session is busy or closed");
        AndroidBitmapInfo info{};
        if (bitmap && width > 0 && height > 0) {
            info.width = width;
            info.height = height;
        } else if (!bitmap || AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
            info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || !info.width || !info.height ||
            info.width > INT32_MAX || info.height > INT32_MAX) {
            return errorResult(env, fields, kErrFrameInvalid, "bitmap must be a software RGBA image");
        }
        const auto type = env->GetObjectClass(bitmap);
        if (!type) return nullptr;
        const auto read = env->GetMethodID(type, "getPixels", "([IIIIIII)V");
        if (!read) return nullptr;
        const auto transfer = env->NewIntArray(detail::AstroSession::kTransferPixels);
        if (!transfer) return nullptr;
        CallbackBridge bridge(env, callbacks);
        if (env->ExceptionCheck()) return nullptr;
        const auto cancel = bridge.cancel();
        session->append(info.width, info.height, [&](size_t at, size_t count, uint32_t* output) {
            if (cancel && cancel()) throw std::runtime_error(kErrCancelled);
            while (count) {
                const auto x = int(at % info.width);
                const auto y = int(at / info.width);
                const int columns = std::min<size_t>(info.width - x, count);
                const int rows = columns == int(info.width) ? int(count / info.width) : 1;
                const int pixels = columns * rows;
                env->CallVoidMethod(bitmap, read, transfer, 0, columns, x, y, columns, rows);
                if (env->ExceptionCheck()) throw std::runtime_error(kErrCancelled);
                env->GetIntArrayRegion(transfer, 0, pixels, reinterpret_cast<jint*>(output));
                if (env->ExceptionCheck()) throw std::runtime_error(kErrCancelled);
                output += pixels;
                at += pixels;
                count -= pixels;
            }
        });
        return makeResult(env, fields);
    } catch (const std::bad_alloc&) {
        return errorResult(env, fields, kErrBudgetExceeded, "insufficient native working memory");
    } catch (const std::exception& error) {
        return sessionError(env, fields, error);
    }
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_photobridge_stitch_nativebridge_NativeStitch_nativeFinishAstro(
    JNIEnv* env, jclass, jlong id, jbyteArray pngPath, jobject callbacks) {
    NativeResultFields fields;
    try {
        const auto path = outputPath(env, pngPath);
        const auto session = lookupSession(id);
        if (!session) return errorResult(env, fields, kErrSessionState, "session is closed");
        const AstroOperation operation(*session);
        if (!operation) return errorResult(env, fields, kErrSessionState, "session is busy or closed");
        if (session->count() < 2) return errorResult(env, fields, kErrTooFewFrames, "need at least two streamed frames");
        CallbackBridge bridge(env, callbacks);
        if (env->ExceptionCheck()) return nullptr;
        const auto isCancelled = bridge.cancel();
        const CancelFn cancel = [&] { return session->closed || (isCancelled && isCancelled()); };
        const auto userProgress = bridge.progress();
        ProgressFn reportPlan, reportPixels;
        if (userProgress) {
            reportPlan = [&](const char* stage, double fraction) { userProgress(stage, fraction * 0.65); };
            reportPixels = [&](const char* stage, double fraction) { userProgress(stage, 0.65 + fraction * 0.35); };
        }
        const auto start = std::chrono::steady_clock::now();
        const bool astronomy = detail::isAstro(session->config.mode);
        if (!astronomy && !pngPath) return errorResult(env, fields, kJniInvalidArgument, "staged stitch needs PNG output");
        if (pngPath && session->config.mode == StitchMode::Panorama) {
            auto result = detail::panorama(*session, session->config, path, userProgress, cancel);
            result.diagnostics.totalMs = std::chrono::duration<double, std::milli>(
                std::chrono::steady_clock::now() - start).count();
            return stitchObject(env, fields, result, "cpu", "");
        }
        auto plan = detail::planRegions(*session, session->config, reportPlan, cancel);
        if (!plan.ok()) return errorResult(env, fields, plan.code.c_str(), plan.message.c_str());
        const auto fusion = astronomy ? detail::StackFusion{} :
            detail::prepareStackFusion(*session, plan.transforms, plan.canvas, session->config, cancel);
        StitchResult result;
        std::string fallback;
        const char* backend = "cpu";
        const auto& canvas = plan.canvas;
        std::unique_ptr<detail::PngTileWriter> writer;
        if (session->useGpu) {
            if (int64_t(canvas.width) * canvas.height < session->minGpuPixels) {
                fallback = "astronomy canvas below gpuMinOutputPixels";
            } else {
                try {
                    detail::GpuTileSink sink;
                    if (pngPath) {
                        writer = std::make_unique<detail::PngTileWriter>(path, canvas.width, canvas.height);
                        sink = [&](const detail::GpuTile& tile, const CancelFn& current) { writer->write(tile, current); };
                    }
                    if (astronomy) {
                        result.image = detail::compositeAstroGpu(*session, plan.transforms, canvas, session->config,
                                                                 reportPixels, cancel, sink);
                    } else {
                        result.image = detail::compositeRegionsGpu(*session, plan.transforms, canvas, session->config,
                                                                    fusion, reportPixels, cancel, sink);
                    }
                    backend = "gpu";
                } catch (const detail::GpuUnavailable& error) {
                    writer.reset();
                    fallback = error.what();
                }
            }
        }
        if (result.image.width == 0) {
            if (cancel()) throw std::runtime_error(kErrCancelled);
            if (pngPath || session->requireGpu) {
                return errorResult(env, fields, "STITCH_GPU_UNAVAILABLE", fallback.c_str());
            }
            result.image = detail::compositeAstroCpu(*session, plan.transforms, canvas, session->config,
                                                     reportPixels, cancel);
        }
        if (cancel()) throw std::runtime_error(kErrCancelled);
        result.diagnostics.transforms = std::move(plan.transforms);
        result.diagnostics.pairs = std::move(plan.pairs);
        result.diagnostics.canvas = canvas;
        result.diagnostics.workingWidth = plan.workingWidth;
        result.diagnostics.workingHeight = plan.workingHeight;
        result.diagnostics.totalMs = std::chrono::duration<double, std::milli>(
            std::chrono::steady_clock::now() - start).count();
        auto object = stitchObject(env, fields, result, backend, fallback);
        if (!object || env->ExceptionCheck()) return nullptr;
        if (writer) writer->finish(userProgress, cancel);
        return object;
    } catch (const std::bad_alloc&) {
        return errorResult(env, fields, kErrBudgetExceeded, "insufficient native working memory");
    } catch (const std::exception& error) {
        return sessionError(env, fields, error);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_photobridge_stitch_nativebridge_NativeStitch_nativeCloseAstro(JNIEnv*, jclass, jlong id) {
    std::lock_guard lock(sessionsMutex);
    const auto item = sessions.find(id);
    if (item == sessions.end()) return;
    item->second->closed = true;
    sessions.erase(item);
}
