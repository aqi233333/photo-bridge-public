#include "dcp_kernel.h"
#include "dcp_compile.h"
#include "libraw/libraw.h"
#include "preview_resample.h"
#include "raw_recipe.h"
#include "pb_log.h"
#include <algorithm>
#include <android/bitmap.h>
#include <cmath>
#include <cstring>
#include <jni.h>
#include <memory>
#include <limits>
#include <string>
#include <strings.h>
#include <stdexcept>

namespace {
using Raw = std::unique_ptr<libraw_data_t, decltype(&libraw_close)>;

struct MatrixFallback {
    unsigned maker;
    unsigned tableMaker;
    const char *model;
};

constexpr MatrixFallback kMatrixFallbacks[] = {
    {LIBRAW_CAMERAMAKER_Sony, LIBRAW_CAMERAMAKER_Sony, "ILCE-7M4"},
    {LIBRAW_CAMERAMAKER_Canon, LIBRAW_CAMERAMAKER_Canon, "EOS R3"},
    {LIBRAW_CAMERAMAKER_Nikon, LIBRAW_CAMERAMAKER_Nikon, "Z 9"},
    {LIBRAW_CAMERAMAKER_Fujifilm, LIBRAW_CAMERAMAKER_Fujifilm, "X-H2S"},
    {LIBRAW_CAMERAMAKER_Panasonic, LIBRAW_CAMERAMAKER_Panasonic, "DC-S5"},
    {LIBRAW_CAMERAMAKER_Olympus, LIBRAW_CAMERAMAKER_Olympus, "OM-1"},
    {LIBRAW_CAMERAMAKER_OmDigital, LIBRAW_CAMERAMAKER_Olympus, "OM-1"},
    {LIBRAW_CAMERAMAKER_Pentax, LIBRAW_CAMERAMAKER_Pentax, "K-3 Mark III"},
    {LIBRAW_CAMERAMAKER_Leica, LIBRAW_CAMERAMAKER_Leica, "Q2"},
    {LIBRAW_CAMERAMAKER_Samsung, LIBRAW_CAMERAMAKER_Samsung, "NX1"},
    {LIBRAW_CAMERAMAKER_Sigma, LIBRAW_CAMERAMAKER_Sigma, "sd Quattro"},
    {LIBRAW_CAMERAMAKER_PhaseOne, LIBRAW_CAMERAMAKER_PhaseOne, "IQ3 100MP"},
};

bool sameBrand(const char *listEntry, const std::string &brand) {
    const char *end = std::strchr(listEntry, ' ');
    if (!end || brand.empty()) return false;
    return brand.size() == size_t(end - listEntry) &&
           strncasecmp(listEntry, brand.c_str(), brand.size()) == 0;
}

void applyFallbackMatrix(libraw_data_t *raw) {
    if (!raw || raw->idata.colors < 3 || raw->idata.colors > 4) return;
    bool identity = true;
    for (int c = 0; c < 3 && identity; ++c) {
        for (int i = 0; i < 4; ++i) {
            const float expected = c == i ? 1.f : 0.f;
            if (std::abs(raw->color.rgb_cam[c][i] - expected) > 1e-6f) {
                identity = false;
                break;
            }
        }
    }
    if (!identity) return;
    auto *lr = static_cast<LibRaw *>(raw->parent_class);
    if (!lr) return;

    const unsigned savedBlack = raw->color.black;
    const unsigned savedMaximum = raw->color.maximum;
    unsigned savedCblack[LIBRAW_CBLACK_SIZE];
    std::memcpy(savedCblack, raw->color.cblack, sizeof(savedCblack));

    auto restore = [&]() {
        raw->color.black = savedBlack;
        raw->color.maximum = savedMaximum;
        std::memcpy(raw->color.cblack, savedCblack, sizeof(savedCblack));
    };

    std::string used;
    for (const auto &entry : kMatrixFallbacks) {
        if (entry.maker != raw->idata.maker_index) continue;
        if (lr->adobe_coeff(entry.tableMaker, entry.model)) {
            restore();
            used = entry.model;
            break;
        }
    }

    if (used.empty()) {
        std::string make = raw->idata.normalized_make[0] ? raw->idata.normalized_make : raw->idata.make;
        const auto space = make.find(' ');
        if (space != std::string::npos) make.resize(space);
        const char **list = LibRaw::cameraList();
        const int count = LibRaw::cameraCount();
        for (int i = count - 1; list && i >= 0; --i) {
            const char *item = list[i];
            if (!item || !sameBrand(item, make)) continue;
            std::string model = item + make.size() + 1;
            const auto note = model.find(" (");
            if (note != std::string::npos) model.resize(note);
            if (model.empty()) continue;
            if (lr->adobe_coeff(raw->idata.maker_index, model.c_str())) {
                restore();
                used = model;
                break;
            }
        }
    }

    if (!used.empty()) {
        PB_LOGW("PBRaw", "no matrix for %s %s; using %s matrix",
                raw->idata.normalized_make, raw->idata.normalized_model, used.c_str());
    }
}

Raw open(JNIEnv *env, jstring path) {
    if (!path || libraw_versionNumber() != LIBRAW_VERSION)
        return Raw(nullptr, libraw_close);
    const char *text = env->GetStringUTFChars(path, nullptr);
    if (!text)
        return Raw(nullptr, libraw_close);
    Raw raw(libraw_init(0), libraw_close);
    const int result = raw ? libraw_open_file(raw.get(), text) : -1;
    env->ReleaseStringUTFChars(path, text);
    if (result != 0 || !raw || !raw->idata.raw_count || !raw->sizes.width || !raw->sizes.height)
        raw.reset();
    if (raw) applyFallbackMatrix(raw.get());
    return raw;
}
struct Cancel {
    JNIEnv *env;
    jobject callback;
    jmethodID method;
    bool current() { return !env->ExceptionCheck() && env->CallBooleanMethod(callback, method) && !env->ExceptionCheck(); }
};
int progress(void *data, enum LibRaw_progress, int, int) { return static_cast<Cancel *>(data)->current() ? 0 : 1; }
bool validRawGain(double gain) {
    return std::isfinite(gain) && gain >= 0.2 && gain <= 40.0;
}

struct Stopped {};
void dataError(void *data, const char *, int) { ++*static_cast<int *>(data); }

constexpr int kDcpInvalid = 4;
constexpr int kDcpCameraMismatch = 5;
constexpr int kDcpFourChannel = 6;
constexpr int kDcpMatrixShape = 7;

int compileDcp(JNIEnv* env, jobjectArray fields, const jint* meta, float mix, float baselineEv,
               jlong budget, Cancel& cancel, std::vector<float>& storage, photobridge_dcp::Kernel& kernel) {
    constexpr int kFields = 8;
    constexpr int kInvalid = kDcpInvalid;
    if (env->GetArrayLength(fields) != kFields || budget <= 0) return kInvalid;

    std::array<std::vector<float>, kFields> input;
    uint64_t inputCount = 0;
    for (int i = 0; i < kFields; ++i) {
        if (!cancel.current()) return 2;
        const auto field = static_cast<jfloatArray>(env->GetObjectArrayElement(fields, i));
        if (!field) {
            if (env->ExceptionCheck()) return kInvalid;
            continue;
        }
        const int size = env->GetArrayLength(field);
        const bool validLength = i < 4 ? size == 9 : i == 7 ? size >= 4 && size <= 8192 && size % 2 == 0
                                                         : size > 0 && size <= 1'000'000;
        if (!validLength) {
            env->DeleteLocalRef(field);
            if (i < 4) return size == 12 ? kDcpFourChannel : kDcpMatrixShape;
            return kInvalid;
        }
        inputCount += size;
        if (budget <= 0 || inputCount * sizeof(float) > uint64_t(budget)) {
            env->DeleteLocalRef(field);
            return 1;
        }
        try {
            input[i].resize(size);
        } catch (const std::bad_alloc&) {
            env->DeleteLocalRef(field);
            return 1;
        }
        env->GetFloatArrayRegion(field, 0, size, input[i].data());
        env->DeleteLocalRef(field);
        if (env->ExceptionCheck() ||
            !std::all_of(input[i].begin(), input[i].end(), [](float v) { return std::isfinite(v); })) return kInvalid;
    }
    if (input[0].empty()) return kInvalid;
    for (int i = 0; i < 4; ++i) {
        if (input[i].empty()) continue;
        photobridge_dcp::Matrix matrix{};
        std::copy(input[i].begin(), input[i].end(), matrix.begin());
        if (!std::all_of(matrix.begin(), matrix.end(), [](float v) { return std::abs(v) < 100.f; }) ||
            !(std::abs(double(photobridge_dcp::determinant(matrix))) > 1e-10)) return kInvalid;
    }
    for (int i = 4; i < 7; ++i) {
        const auto& table = input[i];
        if (table.size() % 3 != 0) return kInvalid;
        for (size_t j = 0; j < table.size(); j += 3) {
            if (j % 3072 == 0 && !cancel.current()) return 2;
            if (std::abs(table[j]) > 360 || table[j+1] < 0 || table[j+1] > 100 ||
                table[j+2] < 0 || table[j+2] > 100) return kInvalid;
        }
    }
    const auto dimensionsMatch = [](const jint* dims, size_t entries) {
        if (!entries) return dims[0] == 0 && dims[1] == 0 && dims[2] == 0;
        return dims[0] >= 2 && dims[0] <= 360 && dims[1] >= 2 && dims[1] <= 256 &&
               dims[2] >= 1 && dims[2] <= 256 && size_t(dims[0]) * dims[1] * dims[2] * 3 == entries;
    };
    const auto hs = input[4].size();
    const auto look = input[6].size();
    const auto curve = input[7].empty() ? 0 : photobridge_dcp::kEncN;
    if (!dimensionsMatch(meta + 2, hs) || !dimensionsMatch(meta + 6, look) ||
        (!input[5].empty() && input[5].size() != hs)) return kInvalid;
    const auto& points = input[7];
    if (!std::all_of(points.begin(), points.end(), [](float v) { return v >= 0 && v <= 1; })) return kInvalid;
    for (size_t i = 2; i < points.size(); i += 2) if (points[i] <= points[i - 2]) return kInvalid;

    const bool hasForward = !input[2].empty() || !input[3].empty();
    const bool matrix2 = hasForward ? !input[2].empty() && !input[3].empty()
                                    : !input[1].empty() && meta[0] != 0;
    if (!matrix2 || (hs && input[5].empty())) {
        if (mix > 0.f && meta[1] == 0) return 3;
        mix = 0.f;
    }
    const auto optionalField = [&](int i) { return input[i].empty() ? nullptr : input[i].data(); };
    if (!photobridge_dcp::compileMatrices(input[0].data(), optionalField(1), optionalField(2), optionalField(3),
                                mix, kernel.pre, kernel.post)) return kInvalid;

    if ((31 + hs + look + curve) * 24 > uint64_t(budget)) return 1;
    try {
        storage.resize(31 + hs + look + curve);
    } catch (const std::bad_alloc&) {
        return 1;
    }
    float* tables = storage.data() + 31;
    if (hs) {
        if (input[5].empty()) std::copy(input[4].begin(), input[4].end(), tables);
        else photobridge_dcp::blend(input[4].data(), input[5].data(), mix, tables, hs);
        kernel.hs = tables;
    }
    if (look) {
        std::copy(input[6].begin(), input[6].end(), tables + hs);
        kernel.lk = tables + hs;
    }
    if (curve) {
        photobridge_dcp::compileCurve(points.data(), points.size(), tables + hs + look, curve);
        kernel.curve = tables + hs + look;
    }
    kernel.be = float(std::pow(2.0, double(baselineEv)));
    kernel.hsH = meta[2];
    kernel.hsS = meta[3];
    kernel.hsV = meta[4];
    kernel.hsGamma = meta[5] != 0;
    kernel.lkH = meta[6];
    kernel.lkS = meta[7];
    kernel.lkV = meta[8];
    kernel.lkGamma = meta[9] != 0;
    return cancel.current() ? 0 : 2;
}

struct PendingJava {};

void checkJava(JNIEnv* env) {
    if (env->ExceptionCheck()) throw PendingJava{};
}

std::u16string readText(JNIEnv* env, jstring value) {
    if (!value) return {};
    const jsize length = env->GetStringLength(value);
    const auto* chars = env->GetStringChars(value, nullptr);
    if (!chars) throw PendingJava{};
    struct StringChars {
        JNIEnv* env;
        jstring value;
        const jchar* chars;
        ~StringChars() { env->ReleaseStringChars(value, chars); }
    } lease{env, value, chars};
    return std::u16string(chars, chars + length);
}

jstring javaText(JNIEnv* env, std::u16string_view text) {
    const auto result = env->NewString(reinterpret_cast<const jchar*>(text.data()), jsize(text.size()));
    if (!result) throw PendingJava{};
    return result;
}

std::u16string cameraText(JNIEnv* env, const char* value) {
    jstring text = env->NewStringUTF(value);
    if (!text) throw PendingJava{};
    const auto result = readText(env, text);
    env->DeleteLocalRef(text);
    return result;
}

jfieldID profileField(JNIEnv* env, jclass type, const char* name, const char* descriptor) {
    auto field = env->GetFieldID(type, name, descriptor);
    if (!field) throw PendingJava{};
    return field;
}

int compileReportedDcp(JNIEnv* env, jobject asset, const pbraw::DcpReference& reference,
                       const Raw& raw, jlong budget, Cancel& cancel,
                       std::vector<float>& storage, photobridge_dcp::Kernel& kernel) {
    constexpr int kFlags = 7;
    jclass type = env->GetObjectClass(asset);
    if (!type) throw PendingJava{};
    const auto namesField = profileField(env, type, "names", "[Ljava/lang/String;");
    const auto dimsField = profileField(env, type, "dimensions", "[[I");
    const auto fieldsField = profileField(env, type, "fields", "[[F");
    const auto flagsField = profileField(env, type, "flags", "[I");
    const auto exposuresField = profileField(env, type, "baseline", "[F");
    env->DeleteLocalRef(type);

    const auto names = static_cast<jobjectArray>(env->GetObjectField(asset, namesField));
    const auto dimensions = static_cast<jobjectArray>(env->GetObjectField(asset, dimsField));
    const auto fields = static_cast<jobjectArray>(env->GetObjectField(asset, fieldsField));
    const auto flags = static_cast<jintArray>(env->GetObjectField(asset, flagsField));
    const auto exposures = static_cast<jfloatArray>(env->GetObjectField(asset, exposuresField));
    checkJava(env);
    if (!names || !dimensions || !fields || !flags || !exposures ||
        env->GetArrayLength(names) != 3 || env->GetArrayLength(dimensions) != 2 ||
        env->GetArrayLength(flags) != kFlags || env->GetArrayLength(exposures) != 3) return kDcpInvalid;
    const auto readName = [&](int index) {
        auto str = static_cast<jstring>(env->GetObjectArrayElement(names, index));
        checkJava(env);
        auto name = readText(env, str);
        if (str) env->DeleteLocalRef(str);
        return name;
    };
    const auto model = readName(1);
    if (!pbraw::cameraMatches(reference, model, cameraText(env, raw->idata.make), cameraText(env, raw->idata.model))) {
        return kDcpCameraMismatch;
    }
    if (!pbraw::nonBlank(readName(0), 512) || !pbraw::nonBlank(model, 512) || readName(2).size() > 1024) {
        return kDcpInvalid;
    }

    jint tags[kFlags];
    jfloat baselines[3];
    env->GetIntArrayRegion(flags, 0, kFlags, tags);
    checkJava(env);
    env->GetFloatArrayRegion(exposures, 0, 3, baselines);
    checkJava(env);
    for (int bit : {0, 1, 2, 4}) if (tags[bit] != 0 && tags[bit] != 1) return kDcpInvalid;
    if (tags[3] != 0 || (tags[4] && tags[5] != 1) || tags[6] < 0 || tags[6] > 7) return kDcpInvalid;
    for (int i = 0; i < 3; ++i) {
        if ((tags[6] & (1 << i)) && (!std::isfinite(baselines[i]) || baselines[i] < -16 || baselines[i] > 16)) {
            return kDcpInvalid;
        }
    }
    const float ev = (tags[6] & 2) ? baselines[1] : (tags[6] & 1) ? baselines[0] : 0.f;
    jint meta[10] = {tags[0], reference.historicalMix ? 1 : 0, 0, 0, 0, tags[1], 0, 0, 0, tags[2]};
    for (int i = 0; i < 2; ++i) {
        const auto size = static_cast<jintArray>(env->GetObjectArrayElement(dimensions, i));
        checkJava(env);
        if (!size) continue;
        if (env->GetArrayLength(size) != 3) {
            env->DeleteLocalRef(size);
            return kDcpInvalid;
        }
        env->GetIntArrayRegion(size, 0, 3, meta + 2 + i * 4);
        env->DeleteLocalRef(size);
        checkJava(env);
        if (meta[2 + i * 4] <= 0) return kDcpInvalid;
    }
    return compileDcp(env, fields, meta, reference.mix, ev, budget, cancel, storage, kernel);
}

}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_photobridge_engine_raw_NativeRaw_probeNative(JNIEnv *env, jobject, jstring path) {
    auto raw = open(env, path);
    if (!raw)
        return nullptr;
    const bool rotate = (raw->sizes.flip & 4) != 0;
    const std::string values[] = {std::to_string(rotate ? raw->sizes.height : raw->sizes.width), std::to_string(rotate ? raw->sizes.width : raw->sizes.height),
                                  std::to_string(raw->sizes.raw_width), std::to_string(raw->sizes.raw_height), std::to_string(raw->sizes.flip), raw->idata.make, raw->idata.model, libraw_version()};
    auto result = env->NewObjectArray(8, env->FindClass("java/lang/String"), nullptr);
    if (!result)
        return nullptr;
    for (int i = 0; i < 8; ++i) {
        auto text = env->NewStringUTF(values[i].c_str());
        env->SetObjectArrayElement(result, i, text);
        env->DeleteLocalRef(text);
    }
    return result;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_photobridge_engine_raw_NativeRaw_validateNative(JNIEnv *env, jobject, jstring path, jlong budget, jobject callback) {
    auto raw = open(env, path);
    if (!raw || !callback)
        return -1;
    const uint64_t estimate = uint64_t(raw->sizes.raw_width) * raw->sizes.raw_height * 4 + 16 * 1024 * 1024;
    if (budget <= 0 || estimate > uint64_t(budget))
        return 1;
    Cancel cancel{env, callback, env->GetMethodID(env->GetObjectClass(callback), "current", "()Z")};
    if (!cancel.method || !cancel.current())
        return 2;
    libraw_set_progress_handler(raw.get(), progress, &cancel);
    int errors = 0;
    libraw_set_dataerror_handler(raw.get(), dataError, &errors);
    raw->rawparams.max_raw_memory_mb = unsigned(std::min<jlong>(budget / (1024 * 1024), std::numeric_limits<unsigned>::max()));
    const int result = libraw_unpack(raw.get());
    if (!cancel.current())
        return 2;
    if (result == LIBRAW_UNSUFFICIENT_MEMORY)
        return 1;
    return result == 0 && errors == 0 ? 0 : -3;
}

namespace {

struct DevelopPlan {
    bool half;
    uint64_t estimate;
};

DevelopPlan planDevelop(const Raw& raw, int width, int height, bool lowLight, size_t dcpFloats) {
    const int longest = std::max(raw->sizes.width, raw->sizes.height);
    const bool half = !lowLight && longest / 2 >= std::max(width, height);
    const uint64_t sensor = uint64_t(raw->sizes.raw_width) * raw->sizes.raw_height;
    const uint64_t developed = uint64_t(raw->sizes.width) * raw->sizes.height / (half ? 4 : 1);
    const uint64_t estimate = sensor * 4 + developed * 32 + uint64_t(width) * height * 4 +
                              16 * 1024 * 1024 + dcpFloats * 24;
    return {half, estimate};
}

int renderPixels(JNIEnv* env, const Raw& raw, jobject bitmap, const AndroidBitmapInfo& info, jlong budget,
                 const pbraw::DevelopRecipe& spec, DevelopPlan plan, Cancel& cancel, const photobridge_dcp::Kernel* dcp) {
    const double ev = spec.exposure, red = spec.red, green = spec.green, blue = spec.blue;
    const bool lowLight = spec.lowLight;
    libraw_set_progress_handler(raw.get(), progress, &cancel);
    int errors = 0;
    libraw_set_dataerror_handler(raw.get(), dataError, &errors);
    raw->rawparams.max_raw_memory_mb = unsigned(std::min<jlong>(budget / (1024 * 1024), std::numeric_limits<unsigned>::max()));
    libraw_set_output_color(raw.get(), dcp ? 0 : 1);
    libraw_set_output_bps(raw.get(), 16);
    libraw_set_gamma(raw.get(), 0, 1.f);
    libraw_set_gamma(raw.get(), 1, 1.f);
    libraw_set_no_auto_bright(raw.get(), 1);
    libraw_set_demosaic(raw.get(), 3);
    libraw_set_highlight(raw.get(), 0);
    libraw_set_fbdd_noiserd(raw.get(), lowLight ? 2 : 0);
    raw->params.med_passes = lowLight ? 1 : 0;
    raw->params.half_size = plan.half;
    raw->params.use_camera_wb = 1;
    if (red != 1 || green != 1 || blue != 1) {
        const double relative[] = {red, green, blue, green};
        for (int c = 0; c < 4; ++c) {
            const int channel = c == 3 ? 1 : c;
            const double base = raw->color.cam_mul[c] > 0 ? raw->color.cam_mul[c] : (raw->color.cam_mul[channel] > 0 ? raw->color.cam_mul[channel] : raw->color.pre_mul[channel]);
            if (!(base > 0) || !std::isfinite(base))
                return -8;
            raw->params.user_mul[c] = float(base * relative[c]);
        }
        raw->params.use_camera_wb = 0;
    }
    int rc = libraw_unpack(raw.get());
    if (rc == 0 && cancel.current())
        rc = libraw_dcraw_process(raw.get());
    if (!cancel.current())
        return 2;
    if (rc == LIBRAW_UNSUFFICIENT_MEMORY)
        return 1;
    if (rc != 0 || errors)
        return rc != 0 ? rc : -6;
    int error = 0;
    std::unique_ptr<libraw_processed_image_t, decltype(&libraw_dcraw_clear_mem)> image(libraw_dcraw_make_mem_image(raw.get(), &error), libraw_dcraw_clear_mem);
    if (!image || error || image->type != LIBRAW_IMAGE_BITMAP || image->bits != 16 || image->colors != 3 || info.width > image->width || info.height > image->height || uint64_t(image->width) * image->height * 6 > image->data_size)
        return -3;
    void *output = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &output) != 0)
        return -4;
    int result = 0;
    const float gain = float(std::exp2(ev));
    try {
        const auto *input = reinterpret_cast<const uint16_t *>(image->data);
        pbpreview::area(image->width, image->height, info.width, info.height, 3, [&](int x, int y, int channel) { return float(input[(size_t(y) * image->width + x) * 3 + channel]); }, [&](int y, const float *row) {
 if(!cancel.current()) throw Stopped{};
 auto* out=static_cast<uint8_t*>(output)+size_t(y)*info.stride;
 for(unsigned x=0;x<info.width;++x) {
 float channels[3];
 for(int c=0;c<3;++c) {
 float value=row[x*3+c]/65535.f*gain;
 if(ev>0 && value>.75f) value=.75f+.25f*(1.f-std::exp(-(value-.75f)/.25f));
 channels[c]=value;
 if(!dcp) out[x*4+c]=uint8_t(std::clamp(std::lround(pbpreview::srgb(std::clamp(value,0.f,1.f))*255),0L,255L));
 }
 if(dcp) { const auto pixel=photobridge_dcp::shade(*dcp,channels[0],channels[1],channels[2]); out[x*4]=uint8_t(pixel>>16); out[x*4+1]=uint8_t(pixel>>8); out[x*4+2]=uint8_t(pixel); }
 out[x*4+3]=255;
 } });
    } catch (const Stopped &) {
        result = 2;
    } catch (const std::bad_alloc &) {
        result = 1;
    } catch (...) {
        result = -5;
    }
    AndroidBitmap_unlockPixels(env, bitmap);
    return result;
}

}

extern "C" JNIEXPORT jint JNICALL
Java_com_photobridge_engine_raw_NativeRaw_renderNative(JNIEnv *env, jobject, jstring path, jobject bitmap, jlong budget, jdouble ev, jdouble red, jdouble green, jdouble blue, jboolean lowLight, jfloatArray dcp, jobject callback) {
    AndroidBitmapInfo info{};
    if (!bitmap || !callback || AndroidBitmap_getInfo(env, bitmap, &info) != 0 || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || !info.width || !info.height)
        return -1;
    auto raw = open(env, path);
    if (!raw)
        return -2;
    if (!std::isfinite(ev) || ev < -3 || ev > 3 || !validRawGain(red) || !validRawGain(green) || !validRawGain(blue))
        return -7;
    jclass callbackClass = env->GetObjectClass(callback);
    if (!callbackClass) return 2;
    Cancel cancel{env, callback, env->GetMethodID(callbackClass, "current", "()Z")};
    env->DeleteLocalRef(callbackClass);
    if (!cancel.method || !cancel.current()) return 2;
    std::vector<float> packet;
    photobridge_dcp::Kernel kernel{};
    if (dcp) {
        const int count = env->GetArrayLength(dcp);
        if (count < 31 || count > 2100000)
            return -10;
        if (budget <= 0 || uint64_t(count) * 24 > uint64_t(budget))
            return 1;
        try {
            packet.resize(count);
        } catch (...) {
            return 1;
        }
        env->GetFloatArrayRegion(dcp, 0, count, packet.data());
        if (env->ExceptionCheck())
            return -10;
        for (float value : packet)
            if (!std::isfinite(value))
                return -10;
        if (packet[0] != 1 || packet[1] <= 0)
            return -10;
        auto table = [&](int at, int length) {
            if (length == 0)
                return packet[at] == 0 && packet[at + 1] == 0 && packet[at + 2] == 0;
            for (int i = 0; i < 3; ++i)
                if (packet[at + i] != std::floor(packet[at + i]) || packet[at + i] < 1 || packet[at + i] > 360)
                    return false;
            return packet[at] >= 2 && packet[at + 1] >= 2 && packet[at] * packet[at + 1] * packet[at + 2] * 3 == length && (packet[at + 3] == 0 || packet[at + 3] == 1);
        };
        for (int i = 28; i < 31; ++i)
            if (packet[i] != std::floor(packet[i]) || packet[i] < 0 || packet[i] > 1000000)
                return -10;
        const int hs = int(packet[28]), look = int(packet[29]), curve = int(packet[30]);
        if (31 + hs + look + curve != count || !table(20, hs) || !table(24, look) || (curve != 0 && curve != 4096))
            return -10;
        kernel.be = packet[1];
        std::copy(packet.begin() + 2, packet.begin() + 11, kernel.pre);
        std::copy(packet.begin() + 11, packet.begin() + 20, kernel.post);
        kernel.hsH = int(packet[20]);
        kernel.hsS = int(packet[21]);
        kernel.hsV = int(packet[22]);
        kernel.hsGamma = packet[23] != 0;
        kernel.lkH = int(packet[24]);
        kernel.lkS = int(packet[25]);
        kernel.lkV = int(packet[26]);
        kernel.lkGamma = packet[27] != 0;
        kernel.hs = hs ? packet.data() + 31 : nullptr;
        kernel.lk = look ? packet.data() + 31 + hs : nullptr;
        kernel.curve = curve ? packet.data() + 31 + hs + look : nullptr;
    }
    if (dcp) kernel.buildEnc();
    pbraw::DevelopRecipe settings;
    settings.exposure = ev;
    settings.red = red;
    settings.green = green;
    settings.blue = blue;
    settings.lowLight = lowLight != JNI_FALSE;
    const auto plan = planDevelop(raw, info.width, info.height, settings.lowLight, packet.size());
    if (budget <= 0 || plan.estimate > uint64_t(budget)) return 1;
    return renderPixels(env, raw, bitmap, info, budget, settings, plan, cancel, dcp ? &kernel : nullptr);
}


extern "C" JNIEXPORT jstring JNICALL
Java_com_photobridge_engine_raw_NativeRaw_rawSourceIdentityNative(JNIEnv* env, jobject, jstring revision,
                                                                   jint schema, jstring developNode) {
    try {
        const auto source = readText(env, revision);
        const auto prefix = std::to_string(source.size()) + ":";
        const auto format = std::to_string(schema) + ":";
        std::u16string key(prefix.begin(), prefix.end());
        key += source;
        key.append(format.begin(), format.end());
        key += readText(env, developNode);
        return javaText(env, key);
    } catch (const PendingJava&) {
        return nullptr;
    } catch (const std::bad_alloc&) {
        jclass error = env->FindClass("java/lang/OutOfMemoryError");
        if (error) env->ThrowNew(error, "RAW source cache identity could not be allocated");
        return nullptr;
    }
}

extern "C" JNIEXPORT jobject JNICALL
Java_com_photobridge_engine_raw_NativeRaw_renderRecipeNative(JNIEnv* env, jobject, jstring path, jint schema,
                                                              jstring developNode, jlong budget, jlong maxPixels,
                                                              jobject callbacks) {
    if (!callbacks) return nullptr;
    jclass callbackType = env->GetObjectClass(callbacks);
    if (!callbackType) return nullptr;
    const auto fail = env->GetMethodID(callbackType, "fail", "(Ljava/lang/String;Ljava/lang/String;)V");
    if (!fail) return nullptr;
    const auto reject = [&](const char* code, const char* message) -> jobject {
        PB_LOGW("PBRaw", "renderRecipe rejected %s: %s", code, message);
        if (env->ExceptionCheck()) return nullptr;
        const auto javaCode = env->NewStringUTF(code);
        if (!javaCode) return nullptr;
        const auto javaMessage = env->NewStringUTF(message);
        if (!javaMessage) return nullptr;
        env->CallVoidMethod(callbacks, fail, javaCode, javaMessage);
        return nullptr;
    };
    const auto rejectStatus = [&](int status) -> jobject {
        switch (status) {
            case 1: return reject("MEMORY_BUDGET_EXCEEDED", "RAW development exceeds native working memory budget");
            case 2: return reject("RAW_CANCELLED", "RAW development was cancelled");
            case 3: return reject("DCP_SECOND_ILLUMINANT_MISSING", "The selected camera profile has no complete second illuminant");
            case kDcpInvalid: return reject("DCP_INVALID", "DCP is invalid or cannot be compiled");
            case kDcpCameraMismatch: return reject("DCP_CAMERA_BINDING_MISMATCH", "Selected DCP does not describe this camera");
            case kDcpFourChannel: return reject("DCP_FOUR_CHANNEL_UNSUPPORTED", "RAW development requires a three-channel DCP matrix");
            case kDcpMatrixShape: return reject("DCP_MATRIX_SHAPE_UNSUPPORTED", "DCP matrices must have nine values");
            default: return reject("RAW_DECODE_FAILED", ("LibRaw development failed (" + std::to_string(status) + ")").c_str());
        }
    };
    try {
        const auto method = [&](const char* name, const char* descriptor) {
            const auto id = env->GetMethodID(callbackType, name, descriptor);
            if (!id) throw PendingJava{};
            return id;
        };
        Cancel cancel{env, callbacks, method("current", "()Z")};
        if (!cancel.current()) return rejectStatus(2);
        auto raw = open(env, path);
        if (!raw) return reject("SOURCE_FORMAT_UNSUPPORTED", "LibRaw did not recognize a supported RAW file");
        if (developNode && env->GetStringLength(developNode) > 32768) {
            return reject("RAW_RECIPE_INVALID", "RAW recipe exceeds size limit");
        }
        const auto node = readText(env, developNode);
        const auto spec = pbraw::parseRecipe(schema, developNode ? std::optional<std::u16string_view>(node) : std::nullopt);
        if (budget <= 0 || maxPixels <= 0) return rejectStatus(1);
        std::vector<float> packet;
        photobridge_dcp::Kernel kernel{};
        if (spec.profile) {
            const auto lookup = method("resolveProfile", "(Ljava/lang/String;Ljava/lang/String;)Lcom/photobridge/engine/raw/RawDcpInput;");
            const auto version = javaText(env, spec.profile->versionId);
            const auto hash = javaText(env, spec.profile->hash);
            const auto asset = env->CallObjectMethod(callbacks, lookup, version, hash);
            checkJava(env);
            if (!asset) {
                return reject("ASSET_MISSING_OR_INVALID", "DCP asset unavailable or unreadable; restore the selected version");
            }
            const int code = compileReportedDcp(env, asset, *spec.profile, raw, budget, cancel, packet, kernel);
            if (code) return rejectStatus(code);
            kernel.buildEnc();
        }
        if (!cancel.current()) return rejectStatus(2);
        const bool rotate = (raw->sizes.flip & 4) != 0;
        const auto target = method("size", "(II)J");
        const auto packed = uint64_t(env->CallLongMethod(callbacks, target,
            jint(rotate ? raw->sizes.height : raw->sizes.width),
            jint(rotate ? raw->sizes.width : raw->sizes.height)));
        checkJava(env);
        const int width = int32_t(packed >> 32);
        const int height = int32_t(packed & 0xffffffffu);
        if (width <= 0 || height <= 0) return reject("RAW_SIZE_INVALID", "Invalid RAW output dimensions");
        if (int64_t(width) * height > maxPixels || uint64_t(width) * height > uint64_t(budget) / 4) {
            return rejectStatus(1);
        }
        const auto plan = planDevelop(raw, width, height, spec.lowLight, packet.size());
        if (plan.estimate > uint64_t(budget)) return rejectStatus(1);
        if (!cancel.current()) return rejectStatus(2);
        const auto allocator = method("allocate", "(II)Landroid/graphics/Bitmap;");
        auto bitmap = env->CallObjectMethod(callbacks, allocator, jint(width), jint(height));
        checkJava(env);
        AndroidBitmapInfo info{};
        if (!bitmap || AndroidBitmap_getInfo(env, bitmap, &info) != 0 || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
            info.width != uint32_t(width) || info.height != uint32_t(height)) return rejectStatus(-1);
        const int result = renderPixels(env, raw, bitmap, info, budget, spec, plan, cancel, spec.profile ? &kernel : nullptr);
        checkJava(env);
        if (result) return rejectStatus(result);
        return cancel.current() ? bitmap : rejectStatus(2);
    } catch (const PendingJava&) {
        return nullptr;
    } catch (const std::invalid_argument& error) {
        return reject("RAW_RECIPE_INVALID", error.what());
    } catch (const std::bad_alloc&) {
        return rejectStatus(1);
    } catch (const std::exception& error) {
        PB_LOGE("PBRaw", "renderRecipe exception: %s", error.what());
        return reject("RAW_DECODE_FAILED", "Unexpected native RAW development failure");
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_com_photobridge_engine_raw_NativeRaw_renderLinearNative(JNIEnv *env, jobject, jstring path, jshortArray out, jint width, jint height, jlong budget, jdouble red, jdouble green, jdouble blue, jboolean cameraRgb, jobject callback) {
    if (!out || !callback || width <= 0 || height <= 0)
        return -1;
    if (uint64_t(width) * uint64_t(height) * 3 > uint64_t(env->GetArrayLength(out)))
        return -11;
    auto raw = open(env, path);
    if (!raw)
        return -2;
    if (!validRawGain(red) || !validRawGain(green) || !validRawGain(blue))
        return -7;
    Cancel cancel{env, callback, env->GetMethodID(env->GetObjectClass(callback), "current", "()Z")};
    if (!cancel.method || !cancel.current())
        return 2;
    const bool half = std::max(raw->sizes.width, raw->sizes.height) / 2 >= std::max(int(width), int(height));
    const uint64_t sensor = uint64_t(raw->sizes.raw_width) * raw->sizes.raw_height;
    const uint64_t developed = uint64_t(raw->sizes.width) * raw->sizes.height / (half ? 4 : 1);
    const uint64_t estimate = sensor * 4 + developed * 32 + uint64_t(width) * height * 6 + 16 * 1024 * 1024;
    if (budget <= 0 || estimate > uint64_t(budget))
        return 1;
    libraw_set_progress_handler(raw.get(), progress, &cancel);
    int errors = 0;
    libraw_set_dataerror_handler(raw.get(), dataError, &errors);
    raw->rawparams.max_raw_memory_mb = unsigned(std::min<jlong>(budget / (1024 * 1024), std::numeric_limits<unsigned>::max()));
    libraw_set_output_color(raw.get(), cameraRgb ? 0 : 1);
    libraw_set_output_bps(raw.get(), 16);
    libraw_set_gamma(raw.get(), 0, 1.f);
    libraw_set_gamma(raw.get(), 1, 1.f);
    libraw_set_no_auto_bright(raw.get(), 1);
    libraw_set_demosaic(raw.get(), 3);
    libraw_set_highlight(raw.get(), 0);
    libraw_set_fbdd_noiserd(raw.get(), 0);
    raw->params.half_size = half;
    raw->params.use_camera_wb = 1;
    if (red != 1 || green != 1 || blue != 1) {
        const double relative[] = {red, green, blue, green};
        for (int c = 0; c < 4; ++c) {
            const int channel = c == 3 ? 1 : c;
            const double base = raw->color.cam_mul[c] > 0 ? raw->color.cam_mul[c] : (raw->color.cam_mul[channel] > 0 ? raw->color.cam_mul[channel] : raw->color.pre_mul[channel]);
            if (!(base > 0) || !std::isfinite(base))
                return -8;
            raw->params.user_mul[c] = float(base * relative[c]);
        }
        raw->params.use_camera_wb = 0;
    }
    int rc = libraw_unpack(raw.get());
    if (rc == 0 && cancel.current())
        rc = libraw_dcraw_process(raw.get());
    if (!cancel.current())
        return 2;
    if (rc == LIBRAW_UNSUFFICIENT_MEMORY)
        return 1;
    if (errors)
        return -6;
    if (rc != 0)
        return rc;
    int error = 0;
    std::unique_ptr<libraw_processed_image_t, decltype(&libraw_dcraw_clear_mem)> image(libraw_dcraw_make_mem_image(raw.get(), &error), libraw_dcraw_clear_mem);
    if (!image || error || image->type != LIBRAW_IMAGE_BITMAP || image->bits != 16 || image->colors != 3 || uint64_t(image->width) * image->height * 6 > image->data_size)
        return -3;
    jshort *data = env->GetShortArrayElements(out, nullptr);
    if (!data)
        return -4;
    int result = 0;
    try {
        const auto *input = reinterpret_cast<const uint16_t *>(image->data);
        if (image->width == unsigned(width) && image->height == unsigned(height)) {
            const size_t count = size_t(width) * height * 3;
            for (size_t i = 0; i < count; ++i)
                data[i] = jshort(input[i]);
            if (!cancel.current())
                result = 2;
        } else {
            pbpreview::area(image->width, image->height, width, height, 3, [&](int x, int y, int channel) { return float(input[(size_t(y) * image->width + x) * 3 + channel]); }, [&](int y, const float *row) {
 if(!cancel.current()) throw Stopped{};
 for(int x=0;x<width;++x) for(int c=0;c<3;++c) {
 float value=row[x*3+c];
 if(!(value>=0.f)) value=0.f;
 if(value>65535.f) value=65535.f;
 data[(size_t(y)*width+x)*3+c]=jshort(std::lround(value));
 } });
        }
    } catch (const Stopped &) {
        result = 2;
    } catch (...) {
        result = -5;
    }
    env->ReleaseShortArrayElements(out, data, 0);
    return result;
}
