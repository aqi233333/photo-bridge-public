#include <jni.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include <android/bitmap.h>
#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>
#include <limits>
#include <cmath>
#include <algorithm>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <thread>
#include <unordered_map>
#include <utility>
#include <vector>
#include <regex>
#include <sstream>
#include "gpu_resources.h"
#include "gpu_kernels.h"
#include "gpu_skin_mask.h"
#include "gpu_pipeline.h"
#include "gpu_details.h"
#include "gpu_skin.h"
#include "gpu_wrinkle.h"
#include "gpu_blemish.h"
#include "gpu_pixels.h"
#include "gpu_digest.h"
#include <type_traits>
#include "gpu_java_worker.h"
#include "pb_log.h"

namespace {
struct Failure : std::runtime_error {
    const char* code;
    Failure(const char* code, const std::string& message) : std::runtime_error(message), code(code) {}
};

void raise(JNIEnv* env, const char* code, const char* message) {
    PB_LOGE("PBGpu", "%s: %s", code, message);
    if (env->ExceptionCheck()) return;
    jclass codeClass = env->FindClass("com/photobridge/engine/gpu/GpuFailure$Code");
    if (!codeClass) return;
    jfieldID field = env->GetStaticFieldID(codeClass, code, "Lcom/photobridge/engine/gpu/GpuFailure$Code;");
    if (!field) return;
    jobject value = env->GetStaticObjectField(codeClass, field);
    if (!value || env->ExceptionCheck()) return;
    jclass cls = env->FindClass("com/photobridge/engine/gpu/GpuFailure");
    if (!cls) return;
    jmethodID ctor = env->GetMethodID(cls, "<init>", "(Lcom/photobridge/engine/gpu/GpuFailure$Code;Ljava/lang/String;Ljava/lang/Throwable;)V");
    if (!ctor) return;
    jstring text = env->NewStringUTF(message);
    if (!text) return;
    jobject exception = env->NewObject(cls, ctor, value, text, nullptr);
    if (exception) env->Throw(static_cast<jthrowable>(exception));
}

template<class F, class T> T guarded(JNIEnv* env, T fallback, F&& fn) {
    try { return fn(); }
    catch (const Failure& error) { raise(env, error.code, error.what()); }
    catch (const pb::gpu::ResourceError& error) { raise(env, error.code, error.what()); }
    catch (const std::bad_alloc&) { raise(env, "RESOURCE_BUDGET", "Native GPU allocation failed"); }
    catch (const std::exception& error) { raise(env, "GL_ERROR", error.what()); }
    catch (...) { raise(env, "GL_ERROR", "Unexpected native GPU failure"); }
    return fallback;
}
template<class F> void guarded(JNIEnv* env, F&& fn) {
    guarded(env, false, [&] { fn(); return true; });
}

std::string utf(JNIEnv* env, jstring value) {
    if (!value) throw Failure("GL_ERROR", "Missing native GPU string");
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (!chars) throw std::bad_alloc();
    std::string result;
    try { result.assign(chars); }
    catch (...) { env->ReleaseStringUTFChars(value, chars); throw; }
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

void checkGl(const std::string& label) {
    GLenum first = GL_NO_ERROR;
    bool lost = false;
    for (GLenum error = glGetError(); error != GL_NO_ERROR; error = glGetError()) {
        if (first == GL_NO_ERROR) first = error;
        lost |= error == 0x0507;
    }
    if (first != GL_NO_ERROR) throw Failure(lost ? "CONTEXT_LOST" : "GL_ERROR", label + ": GL error " + std::to_string(first));
}

struct ProgramCacheState {
    pb::gpu::ProgramCache programs;
    JavaVM* vm = nullptr;
    jobject assetOwner = nullptr;
    AAssetManager* assets = nullptr;
    explicit ProgramCacheState(pb::gpu::ProgramCache::Destroy destroy) : programs(std::move(destroy)) {}
    ~ProgramCacheState() {
        if (!assetOwner || !vm) return;
        JNIEnv* env = nullptr;
        if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK) env->DeleteGlobalRef(assetOwner);
    }
};

class AssetTextureCache {
    struct Entry {
        std::string key;
        GLuint texture;
        size_t bytes;
    };
    static constexpr size_t maxBytes = 16 * 1024 * 1024;
    static constexpr size_t maxEntries = 128;
    std::list<Entry> entries_;
    size_t bytes_ = 0;
public:
    GLuint find(const std::string& key) {
        const auto entry = std::find_if(entries_.begin(), entries_.end(),
            [&](const auto& item) { return item.key == key; });
        if (entry == entries_.end()) return 0;
        const auto texture = entry->texture;
        entries_.splice(entries_.end(), entries_, entry);
        return texture;
    }

    void makeRoom(size_t bytes) {
        if (bytes > maxBytes) throw Failure("RESOURCE_BUDGET", "Asset texture exceeds its cache budget");
        while (bytes_ > maxBytes - bytes || entries_.size() >= maxEntries) {
            const auto& oldest = entries_.front();
            glDeleteTextures(1, &oldest.texture);
            bytes_ -= oldest.bytes;
            entries_.pop_front();
        }
    }

    void insert(const std::string& key, GLuint texture, size_t bytes) {
        entries_.push_back({key, texture, bytes});
        bytes_ += bytes;
    }
};

struct Context {
    std::unordered_map<jlong,std::unique_ptr<pb::gpu::MaskCache>> maskCaches;
    pb::gpu::BlemishState blemish;
    pb::gpu::SkinBoundsCache skinBounds;
    jlong id = 0;
    uint32_t nextResource = 1;
    EGLDisplay display = EGL_NO_DISPLAY;
    EGLContext context = EGL_NO_CONTEXT;
    EGLSurface surface = EGL_NO_SURFACE;
    const std::thread::id owner = std::this_thread::get_id();
    GLuint readbackBuffer = 0;
    size_t readbackCapacity = 0;
    GLint maxTextureUnits = 0;
    std::unordered_map<GLuint, std::unordered_map<std::string, GLint>> uniforms;
    std::unordered_map<uint32_t, std::unique_ptr<pb::gpu::TexturePool>> pools;
    std::unordered_map<uint32_t, std::unique_ptr<pb::gpu::StageCache>> stageCaches;
    std::unordered_map<uint32_t, std::unique_ptr<ProgramCacheState>> programCaches;
    AssetTextureCache lutTextures, warpTextures;

    ~Context() {
        if (display == EGL_NO_DISPLAY) return;
        if (context != EGL_NO_CONTEXT && eglMakeCurrent(display, surface, surface, context) && readbackBuffer)
            glDeleteBuffers(1, &readbackBuffer);
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (surface != EGL_NO_SURFACE) eglDestroySurface(display, surface);
        if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context);
        eglTerminate(display);
        eglReleaseThread();
    }
    void makeCurrent() {
        if (owner != std::this_thread::get_id()) throw Failure("EGL_INIT", "GPU context accessed from a different thread");
        if (!eglMakeCurrent(display, surface, surface, context)) {
            const EGLint error = eglGetError();
            throw Failure(error == EGL_CONTEXT_LOST ? "CONTEXT_LOST" : "EGL_INIT", "eglMakeCurrent failed: " + std::to_string(error));
        }
    }
};

std::mutex contextMutex;
std::unordered_map<jlong, std::unique_ptr<Context>> contexts;
jlong nextContext = 1;

std::mutex workerMutex;
std::unordered_map<jlong, std::shared_ptr<pb::gpu::JavaWorker>> workers;
jlong nextWorker = 1;

std::shared_ptr<pb::gpu::JavaWorker> workerFor(jlong id) {
    std::lock_guard<std::mutex> lock(workerMutex);
    const auto it = workers.find(id);
    return it == workers.end() ? nullptr : it->second;
}
std::string keyUtf8(JNIEnv* env,jstring value) {
    if (!value) throw Failure("GL_ERROR","Missing stage identity");
    const jsize count=env->GetStringLength(value);
    const jchar* chars=env->GetStringChars(value,nullptr);
    if (!chars) throw std::bad_alloc();
    std::string result;
    try {
        for (jsize i=0;i<count;++i) {
            uint32_t c=chars[i];
            if (c>=0xd800 && c<=0xdbff && i+1<count && chars[i+1]>=0xdc00 && chars[i+1]<=0xdfff) {
                c=0x10000+((c-0xd800)<<10)+(chars[++i]-0xdc00);
            } else if (c>=0xd800 && c<=0xdfff) c='?';
            if (c<0x80) result+=static_cast<char>(c);
            else if (c<0x800) {result+=static_cast<char>(0xc0|(c>>6));result+=static_cast<char>(0x80|(c&63));}
            else if (c<0x10000) {result+=static_cast<char>(0xe0|(c>>12));result+=static_cast<char>(0x80|((c>>6)&63));result+=static_cast<char>(0x80|(c&63));}
            else {result+=static_cast<char>(0xf0|(c>>18));result+=static_cast<char>(0x80|((c>>12)&63));result+=static_cast<char>(0x80|((c>>6)&63));result+=static_cast<char>(0x80|(c&63));}
        }
    } catch (...) {env->ReleaseStringChars(value,chars);throw;}
    env->ReleaseStringChars(value,chars);return result;
}
void closeOwnerContexts() {
    std::lock_guard<std::mutex> lock(contextMutex);
    for (auto it = contexts.begin(); it != contexts.end();) {
        if (it->second->owner == std::this_thread::get_id()) it = contexts.erase(it);
        else ++it;
    }
}

template<class F> auto withCurrentResources(F&& fn) {
    std::lock_guard<std::mutex> lock(contextMutex);
    const auto current = eglGetCurrentContext();
    for (auto& entry : contexts) {
        if (entry.second->context == current && entry.second->owner == std::this_thread::get_id()) return fn(*entry.second);
    }
    throw Failure("EGL_INIT", "No current native resource context");
}
template<class F> auto withResource(jlong handle, bool glRequired, F&& fn) {
    std::lock_guard<std::mutex> lock(contextMutex);
    if (handle <= 0) throw Failure("GL_ERROR", "Invalid GPU resource handle");
    const auto contextId = static_cast<jlong>(static_cast<uint64_t>(handle) >> 32);
    const auto resourceId = static_cast<uint32_t>(handle);
    auto it = contexts.find(contextId);
    if (it == contexts.end()) throw Failure("CONTEXT_LOST", "GPU resource context is no longer available");
    auto& context = *it->second;
    if (glRequired && (context.owner != std::this_thread::get_id() || eglGetCurrentContext() != context.context))
        throw Failure("EGL_INIT", "GPU resource mutation requires its owning GL thread");
    return fn(context, resourceId);
}
uint32_t newResourceId(Context& context) {
    if (context.nextResource == std::numeric_limits<uint32_t>::max()) throw Failure("RESOURCE_BUDGET", "GPU resource identifier space exhausted");
    return context.nextResource++;
}
jlong resourceHandle(const Context& context, uint32_t id) {
    return static_cast<jlong>((static_cast<uint64_t>(context.id) << 32) | id);
}
pb::gpu::TexturePool& poolFor(Context& context, uint32_t id) {
    const auto it = context.pools.find(id);
    if (it == context.pools.end()) throw Failure("GL_ERROR", "Unknown native texture pool");
    return *it->second;
}
pb::gpu::StageCache& cacheFor(Context& context, uint32_t id) {
    const auto it = context.stageCaches.find(id);
    if (it == context.stageCaches.end()) throw Failure("GL_ERROR", "Unknown native stage cache");
    return *it->second;
}
ProgramCacheState& programsFor(Context& context, uint32_t id) {
    const auto it = context.programCaches.find(id);
    if (it == context.programCaches.end()) throw Failure("GL_ERROR", "Unknown native program cache");
    return *it->second;
}
jlongArray longArray(JNIEnv* env, const std::vector<jlong>& values) {
    auto result = env->NewLongArray(static_cast<jsize>(values.size()));
    if (!result) throw std::bad_alloc();
    if (!values.empty()) env->SetLongArrayRegion(result, 0, static_cast<jsize>(values.size()), values.data());
    if (env->ExceptionCheck()) throw std::bad_alloc();
    return result;
}
jobjectArray stringArray(JNIEnv* env, const std::vector<std::string>& values) {
    auto result = env->NewObjectArray(static_cast<jsize>(values.size()), env->FindClass("java/lang/String"), nullptr);
    if (!result) throw std::bad_alloc();
    for (size_t i = 0; i < values.size(); ++i) {
        auto value = env->NewStringUTF(values[i].c_str());
        if (!value) throw std::bad_alloc();
        env->SetObjectArrayElement(result, static_cast<jsize>(i), value);
        env->DeleteLocalRef(value);
    }
    return result;
}
std::vector<jlong> descriptor(const pb::gpu::Texture& texture) {
    return {texture.id, static_cast<jlong>(texture.allocation.texture), static_cast<jlong>(texture.allocation.framebuffer),
        texture.width, texture.height, texture.format, texture.bytesPerPixel};
}
jlongArray publishTexturePacket(JNIEnv* env, pb::gpu::TexturePool& pool, std::vector<jlong> values) {
    return pool.publishRetired([&](const auto& retired) {
        values.insert(values.end(), retired.begin(), retired.end());
        return longArray(env, values);
    });
}
int formatBytes(int format) {
    switch (format) {
        case GL_RGBA8: case GL_RG16F: return 4;
        case GL_R16F: return 2;
        case GL_RGBA16F: case GL_RG32F: return 8;
        case GL_RGBA32F: return 16;
        default: throw Failure("UNSUPPORTED", "Unknown pooled texture format");
    }
}
pb::gpu::Allocation allocateTexture(int width, int height, int format) {
    pb::gpu::Allocation result;
    try {
        glGenTextures(1, &result.texture);
        if (!result.texture) throw Failure("GL_ERROR", "Cannot allocate pooled texture");
        glBindTexture(GL_TEXTURE_2D, result.texture);
        glTexStorage2D(GL_TEXTURE_2D, 1, static_cast<GLenum>(format), width, height);
        const GLint filter = format == GL_RGBA8 ? GL_NEAREST : GL_LINEAR;
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filter);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filter);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glBindTexture(GL_TEXTURE_2D, 0);
        checkGl("allocate pooled texture");
        glGenFramebuffers(1, &result.framebuffer);
        glBindFramebuffer(GL_FRAMEBUFFER, result.framebuffer);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, result.texture, 0);
        const auto status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        if (status != GL_FRAMEBUFFER_COMPLETE) { checkGl("allocate pooled framebuffer"); throw Failure("FBO_INCOMPLETE", "Pooled framebuffer incomplete"); }
        checkGl("allocate pooled framebuffer");
        return result;
    } catch (...) {
        glBindTexture(GL_TEXTURE_2D, 0); glBindFramebuffer(GL_FRAMEBUFFER, 0);
        if (result.framebuffer) glDeleteFramebuffers(1, &result.framebuffer);
        if (result.texture) glDeleteTextures(1, &result.texture);
        throw;
    }
}
void destroyTexture(pb::gpu::Allocation allocation) {
    glDeleteFramebuffers(1, &allocation.framebuffer); glDeleteTextures(1, &allocation.texture);
}

Context& currentContext() {
    std::lock_guard<std::mutex> lock(contextMutex);
    const auto egl = eglGetCurrentContext();
    for (auto& entry : contexts) {
        if (entry.second->context == egl && entry.second->owner == std::this_thread::get_id()) return *entry.second;
    }
    throw Failure("EGL_INIT", "No native GPU context on this thread");
}

GLint uniform(Context& context, GLuint program, const std::string& name) {
    auto& locations = context.uniforms[program];
    const auto it = locations.find(name);
    if (it != locations.end()) return it->second;
    const GLint location = glGetUniformLocation(program, name.c_str());
    locations.emplace(name, location);
    return location;
}

std::vector<jint> ints(JNIEnv* env, jintArray values) {
    if (!values) throw Failure("GL_ERROR", "Missing integer packet");
    std::vector<jint> result(static_cast<size_t>(env->GetArrayLength(values)));
    if (!result.empty()) env->GetIntArrayRegion(values, 0, static_cast<jsize>(result.size()), result.data());
    if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Invalid integer packet");
    return result;
}
std::vector<jfloat> floats(JNIEnv* env, jfloatArray values) {
    if (!values) throw Failure("GL_ERROR", "Missing float packet");
    std::vector<jfloat> result(static_cast<size_t>(env->GetArrayLength(values)));
    if (!result.empty()) env->GetFloatArrayRegion(values, 0, static_cast<jsize>(result.size()), result.data());
    if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Invalid float packet");
    return result;
}
std::vector<jdouble> doubles(JNIEnv* env, jdoubleArray values) {
    if (!values) throw Failure("GL_ERROR", "Missing double packet");
    std::vector<jdouble> result(static_cast<size_t>(env->GetArrayLength(values)));
    if (!result.empty()) env->GetDoubleArrayRegion(values, 0, static_cast<jsize>(result.size()), result.data());
    if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Invalid double packet");
    return result;
}
std::vector<std::string> strings(JNIEnv* env, jobjectArray values, bool standardUtf8 = false) {
    if (!values) throw Failure("GL_ERROR", "Missing string packet");
    std::vector<std::string> result;
    const jsize size = env->GetArrayLength(values);
    result.reserve(size);
    for (jsize i = 0; i < size; ++i) {
        auto value = static_cast<jstring>(env->GetObjectArrayElement(values, i));
        try { result.emplace_back(standardUtf8 ? keyUtf8(env, value) : utf(env, value)); }
        catch (...) { if (value) env->DeleteLocalRef(value); throw; }
        env->DeleteLocalRef(value);
    }
    return result;
}

size_t pixelBytes(jint width, jint height, size_t bytesPerPixel) {
    if (width <= 0 || height <= 0 || width > 32768 || height > 32768)
        throw Failure("RESOURCE_BUDGET", "Invalid native GPU image dimensions");
    const size_t size = static_cast<size_t>(width) * height * bytesPerPixel;
    if (size > static_cast<size_t>(std::numeric_limits<jint>::max()))
        throw Failure("RESOURCE_BUDGET", "Native GPU readback exceeds array capacity");
    return size;
}

void requireCurrent(JNIEnv* env, jobject callback) {
    if (!callback) throw Failure("GL_ERROR", "Missing cancellation callback");
    jclass cls = env->GetObjectClass(callback);
    if (!cls) throw Failure("GL_ERROR", "Cannot inspect cancellation callback");
    jmethodID invoke = env->GetMethodID(cls, "invoke", "()Ljava/lang/Object;");
    env->DeleteLocalRef(cls);
    if (!invoke) throw Failure("GL_ERROR", "Invalid cancellation callback");
    jobject result = env->CallObjectMethod(callback, invoke);
    if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Cancellation callback failed");
    if (!result) throw Failure("GL_ERROR", "Null cancellation result");
    jclass booleanClass = env->FindClass("java/lang/Boolean");
    if (!booleanClass) throw Failure("GL_ERROR", "Boolean class unavailable");
    jmethodID value = env->GetMethodID(booleanClass, "booleanValue", "()Z");
    if (!value) throw Failure("GL_ERROR", "Boolean value unavailable");
    const bool current = env->CallBooleanMethod(result, value);
    env->DeleteLocalRef(result);
    env->DeleteLocalRef(booleanClass);
    if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Cancellation callback failed");
    if (!current) {
        auto type = env->FindClass("java/util/concurrent/CancellationException");
        if (type) env->ThrowNew(type, "GPU request superseded");
        throw Failure("GL_ERROR", "GPU request superseded");
    }
}

struct BitmapRecycle {
    JNIEnv* env;
    jobject bitmap;
    jmethodID recycle;
    ~BitmapRecycle() {
        if (!bitmap) return;
        auto pending = env->ExceptionOccurred();
        if (pending) env->ExceptionClear();
        env->CallVoidMethod(bitmap, recycle);
        if (env->ExceptionCheck()) env->ExceptionClear();
        if (pending) {
            env->Throw(pending);
            env->DeleteLocalRef(pending);
        }
        env->DeleteLocalRef(bitmap);
    }
};

struct Readback {
    GLsync fence = nullptr;
    void* data = nullptr;
    ~Readback() {
        if (data) glUnmapBuffer(GL_PIXEL_PACK_BUFFER);
        if (fence) glDeleteSync(fence);
        glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
    }
    void finishMapping() {
        const auto valid = glUnmapBuffer(GL_PIXEL_PACK_BUFFER);
        data = nullptr;
        checkGl("unmap readback PBO");
        if (!valid) throw Failure("GL_ERROR", "Readback PBO data was invalidated");
    }
    void read(JNIEnv* env, jint fbo, jint width, jint height, GLenum type, size_t size, jobject callback) {
        requireCurrent(env, callback);
        auto& context = currentContext();
        if (!context.readbackBuffer) glGenBuffers(1, &context.readbackBuffer);
        if (!context.readbackBuffer) throw Failure("GL_ERROR", "Cannot allocate readback PBO");
        glBindBuffer(GL_PIXEL_PACK_BUFFER, context.readbackBuffer);
        if (size > context.readbackCapacity) {
            glBufferData(GL_PIXEL_PACK_BUFFER, static_cast<GLsizeiptr>(size), nullptr, GL_STREAM_READ);
            checkGl("allocate readback PBO");
            context.readbackCapacity = size;
        }
        glBindFramebuffer(GL_FRAMEBUFFER, static_cast<GLuint>(fbo));
        glReadPixels(0, 0, width, height, GL_RGBA, type, nullptr);
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        checkGl("readback");
        fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        if (!fence) { checkGl("readback fence"); throw Failure("GL_ERROR", "Cannot create readback fence"); }
        while (true) {
            const GLenum status = glClientWaitSync(fence, GL_SYNC_FLUSH_COMMANDS_BIT, 1000000);
            if (status == GL_ALREADY_SIGNALED || status == GL_CONDITION_SATISFIED) break;
            if (status != GL_TIMEOUT_EXPIRED) { checkGl("wait for readback"); throw Failure("GL_ERROR", "Readback fence failed"); }
            requireCurrent(env, callback);
        }
        requireCurrent(env, callback);
        data = glMapBufferRange(GL_PIXEL_PACK_BUFFER, 0, static_cast<GLsizeiptr>(size), GL_MAP_READ_BIT);
        if (!data) { checkGl("map readback PBO"); throw Failure("GL_ERROR", "Cannot map readback PBO"); }
    }
};

struct BitmapLock {
    JNIEnv* env;
    jobject bitmap;
    AndroidBitmapInfo info{};
    void* pixels = nullptr;
    BitmapLock(JNIEnv* env, jobject bitmap) : env(env), bitmap(bitmap) {
        if (!bitmap || AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
            info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || info.stride < info.width * 4 || info.stride % 4)
            throw Failure("GL_ERROR", "Native GPU requires RGBA_8888 Bitmap");
        if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || !pixels)
            throw Failure("GL_ERROR", "Cannot lock Bitmap pixels");
    }
    ~BitmapLock() { if (pixels) AndroidBitmap_unlockPixels(env, bitmap); }
};

void uploadBitmapPixels(JNIEnv* env,GLuint texture,jobject bitmap) {
        BitmapLock lock(env, bitmap);
        glBindTexture(GL_TEXTURE_2D, static_cast<GLuint>(texture));
        glPixelStorei(GL_UNPACK_ROW_LENGTH, static_cast<GLint>(lock.info.stride / 4));
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, static_cast<GLsizei>(lock.info.width), static_cast<GLsizei>(lock.info.height), GL_RGBA, GL_UNSIGNED_BYTE, lock.pixels);
        glPixelStorei(GL_UNPACK_ROW_LENGTH, 0); glBindTexture(GL_TEXTURE_2D, 0);
        checkGl("upload Bitmap");
}
std::unique_ptr<Context> createContext() {
    auto result = std::make_unique<Context>();
    result->display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (result->display == EGL_NO_DISPLAY || !eglInitialize(result->display, nullptr, nullptr))
        throw Failure("EGL_INIT", "Cannot initialize EGL display");
    if (!eglBindAPI(EGL_OPENGL_ES_API)) throw Failure("EGL_INIT", "Cannot bind OpenGL ES API");
    const EGLint attributes[] = {
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR, EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE
    };
    EGLConfig config{};
    EGLint count = 0;
    if (!eglChooseConfig(result->display, attributes, &config, 1, &count) || count == 0)
        throw Failure("UNSUPPORTED", "No ES3 PBuffer config");
    const EGLint contextAttributes[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    result->context = eglCreateContext(result->display, config, EGL_NO_CONTEXT, contextAttributes);
    if (result->context == EGL_NO_CONTEXT) throw Failure("EGL_INIT", "eglCreateContext failed");
    const EGLint surfaceAttributes[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
    result->surface = eglCreatePbufferSurface(result->display, config, surfaceAttributes);
    if (result->surface == EGL_NO_SURFACE) throw Failure("EGL_INIT", "eglCreatePbufferSurface failed");
    result->makeCurrent();
    glGetIntegerv(GL_MAX_TEXTURE_IMAGE_UNITS, &result->maxTextureUnits);
    checkGl("initialize native context");
    return result;
}

std::string glString(GLenum name) {
    const auto* value = glGetString(name);
    return value ? reinterpret_cast<const char*>(value) : "";
}
GLint glInt(GLenum name) { GLint value = 0; glGetIntegerv(name, &value); return value; }
bool extension(const std::string& extensions, const char* name) {
    return (" " + extensions + " ").find(std::string(" ") + name + " ") != std::string::npos;
}

void drawPass(Context& context, GLuint program, GLuint fbo, int width, int height,
    const std::vector<std::string>& textureNames, const std::vector<int>& textures, const std::vector<int>& targets,
    const std::vector<std::string>& names, const std::vector<int>& types, const std::vector<int>& counts,
    const std::vector<int>& integers, const std::vector<float>& values) {
    pixelBytes(width,height,1);
        if (textureNames.size() != textures.size() || textures.size() != targets.size() ||
            names.size() != types.size() || types.size() != counts.size() || textures.size() > static_cast<size_t>(context.maxTextureUnits))
            throw Failure("GL_ERROR", "Invalid GPU pass packet");
        size_t integerCount = 0, floatCount = 0;
        for (size_t i = 0; i < names.size(); ++i) {
            if (counts[i] <= 0) throw Failure("GL_ERROR", "Invalid GPU uniform count");
            switch (types[i]) {
                case 0: integerCount++; break;
                case 1: integerCount += 2; break;
                case 2: case 3: case 4: case 5: floatCount += static_cast<size_t>(types[i] - 1); break;
                case 6: floatCount += 16; break;
                case 7: floatCount += counts[i]; break;
                case 8: floatCount += static_cast<size_t>(counts[i]) * 4; break;
                default: throw Failure("GL_ERROR", "Unknown GPU uniform type");
            }
        }
        if (integerCount != integers.size() || floatCount != values.size()) throw Failure("GL_ERROR", "Invalid GPU uniform payload");
        {
            struct Reset {
                const std::vector<jint>& targets;
                ~Reset() {
                    for (size_t i = 0; i < targets.size(); ++i) {
                        glActiveTexture(GL_TEXTURE0 + static_cast<GLenum>(i)); glBindTexture(static_cast<GLenum>(targets[i]), 0);
                    }
                    glActiveTexture(GL_TEXTURE0); glUseProgram(0); glBindFramebuffer(GL_FRAMEBUFFER, 0);
                }
            } reset{targets};
            glBindFramebuffer(GL_FRAMEBUFFER, static_cast<GLuint>(fbo)); glViewport(0, 0, width, height);
            glUseProgram(static_cast<GLuint>(program));
            for (size_t i = 0; i < textures.size(); ++i) {
                glActiveTexture(GL_TEXTURE0 + static_cast<GLenum>(i));
                glBindTexture(static_cast<GLenum>(targets[i]), static_cast<GLuint>(textures[i]));
                glUniform1i(uniform(context, static_cast<GLuint>(program), textureNames[i]), static_cast<GLint>(i));
            }
            size_t intOffset = 0, floatOffset = 0;
            for (size_t i = 0; i < names.size(); ++i) {
                const GLint location = uniform(context, static_cast<GLuint>(program), names[i]);
                const GLfloat* data = values.empty() ? nullptr : values.data() + floatOffset;
                switch (types[i]) {
                    case 0: glUniform1i(location, integers[intOffset++]); break;
                    case 1: glUniform2i(location, integers[intOffset], integers[intOffset + 1]); intOffset += 2; break;
                    case 2: glUniform1fv(location, 1, data); floatOffset++; break;
                    case 3: glUniform2fv(location, 1, data); floatOffset += 2; break;
                    case 4: glUniform3fv(location, 1, data); floatOffset += 3; break;
                    case 5: glUniform4fv(location, 1, data); floatOffset += 4; break;
                    case 6: glUniformMatrix4fv(location, 1, GL_FALSE, data); floatOffset += 16; break;
                    case 7: glUniform1fv(location, counts[i], data); floatOffset += counts[i]; break;
                    case 8: glUniform4fv(location, counts[i], data); floatOffset += static_cast<size_t>(counts[i]) * 4; break;
                }
            }
            glDrawArrays(GL_TRIANGLES, 0, 3);
        }
        checkGl("draw pass");
}
GLuint compileShader(GLenum type, const std::string& source, const std::string& label) {
    GLuint shader = glCreateShader(type);
    if (!shader) { checkGl(label); throw Failure("SHADER_COMPILE", "glCreateShader failed: " + label); }
    const char* text = source.c_str();
    glShaderSource(shader, 1, &text, nullptr);
    glCompileShader(shader);
    GLint ok = 0;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        GLint size = 0;
        glGetShaderiv(shader, GL_INFO_LOG_LENGTH, &size);
        std::vector<char> log(std::max(1, size));
        glGetShaderInfoLog(shader, static_cast<GLsizei>(log.size()), nullptr, log.data());
        glDeleteShader(shader);
        throw Failure("SHADER_COMPILE", label + ": " + log.data());
    }
    return shader;
}
GLuint linkProgram(const std::string& vertexText, const std::string& fragmentText, const std::string& label) {
    GLuint vs = 0, fs = 0, program = 0;
    try {
        vs = compileShader(GL_VERTEX_SHADER, vertexText, label);
        fs = compileShader(GL_FRAGMENT_SHADER, fragmentText, label);
        program = glCreateProgram();
        if (!program) throw Failure("SHADER_COMPILE", "glCreateProgram failed: " + label);
        glAttachShader(program, vs); glAttachShader(program, fs); glLinkProgram(program);
        GLint ok = 0; glGetProgramiv(program, GL_LINK_STATUS, &ok);
        if (!ok) {
            GLint size = 0; glGetProgramiv(program, GL_INFO_LOG_LENGTH, &size);
            std::vector<char> log(std::max(1, size));
            glGetProgramInfoLog(program, static_cast<GLsizei>(log.size()), nullptr, log.data());
            throw Failure("SHADER_COMPILE", label + ": " + log.data());
        }
        checkGl("link " + label);
    } catch (...) {
        if (program) glDeleteProgram(program);
        if (vs) glDeleteShader(vs);
        if (fs) glDeleteShader(fs);
        throw;
    }
    glDeleteShader(vs); glDeleteShader(fs);
    return program;
}

std::string shaderSource(AAssetManager* assets, const std::string& name, int depth = 0) {
    if (!assets) throw Failure("SHADER_COMPILE", "Shader asset manager unavailable");
    if (depth > 8) throw Failure("SHADER_COMPILE", "Shader include depth exceeded");
    std::unique_ptr<AAsset, decltype(&AAsset_close)> asset(
        AAssetManager_open(assets, ("shaders/" + name).c_str(), AASSET_MODE_BUFFER), AAsset_close);
    if (!asset) throw Failure("SHADER_COMPILE", "Missing shader asset: " + name);
    const auto length = AAsset_getLength64(asset.get());
    if (length < 0 || static_cast<uint64_t>(length) > std::numeric_limits<size_t>::max()) throw Failure("SHADER_COMPILE", "Invalid shader length");
    std::string text(static_cast<size_t>(length), '\0');
    size_t offset = 0;
    while (offset < text.size()) {
        const auto remaining = std::min(text.size() - offset, static_cast<size_t>(std::numeric_limits<int>::max()));
        const int count = AAsset_read(asset.get(), text.data() + offset, remaining);
        if (count <= 0) throw Failure("SHADER_COMPILE", "Cannot read shader asset: " + name);
        offset += static_cast<size_t>(count);
    }
    static const std::regex include(R"shader(^[ \t]*#include[ \t]+"([^"]+)"[ \t]*\r?$)shader");
    std::istringstream lines(text);
    std::string line, expanded;
    while (std::getline(lines, line)) {
        std::smatch match;
        if (std::regex_match(line, match, include)) expanded += shaderSource(assets, match[1].str(), depth + 1);
        else { expanded += line; expanded += '\n'; }
    }
    return expanded;
}
GLuint assetProgram(ProgramCacheState& state,const std::string& base,const std::string& version) {
    const auto key=base+"@"+version;
    if (auto program=state.programs.find(key)) return program;
    const auto vertex=shaderSource(state.assets,"fullscreen.vert");
    const auto fragment=shaderSource(state.assets,base+".glsl");
    const auto program=linkProgram(vertex,fragment,key);
    try { return state.programs.adopt(key,program); }
    catch (...) { glDeleteProgram(program); throw; }
}
}

#define JNI_GPU(name) Java_com_photobridge_engine_gpu_nativebridge_NativeGpu_##name

extern "C" JNIEXPORT jdoubleArray JNICALL JNI_GPU(buildWarpGrid)(JNIEnv* env, jclass,
    jdouble cx, jdouble cy, jdouble fw, jdouble fh, jdoubleArray controls, jobject current) {
#pragma clang fp contract(off)
    return guarded(env, jdoubleArray{nullptr}, [&] {
        const auto anchors = doubles(env, controls);
        if (!(std::abs(cx) <= 32768 && std::abs(cy) <= 32768 &&
            fw >= 1 && fw <= 32768 && fh >= 1 && fh <= 32768 && fh / fw >= .1 && fh / fw <= 10) ||
            anchors.size() % 4 || anchors.size() > 512 * 4)
            throw std::invalid_argument("Invalid warp control packet");
        requireCurrent(env, current);
        for (size_t i = 0; i < anchors.size(); i += 4) {
            if (!(std::abs(anchors[i] - cx) <= fw * .5 && std::abs(anchors[i+1] - cy) <= fh * .5 &&
                std::abs(anchors[i+2]) <= 131072 && std::abs(anchors[i+3]) <= 131072))
                throw std::invalid_argument("Warp anchor outside supported bounds");
        }
        const double radius = fw * .8, left = cx - fw * .5 - radius, top = cy - fh * .5 - radius;
        const double width = fw + 2 * radius, height = fh + 2 * radius;
        const int columns = std::clamp(static_cast<int>(std::ceil(width / (fw / 24.))) + 1, 12, 128);
        const int rows = std::clamp(static_cast<int>(std::ceil(height / (fw / 24.))) + 1, 12, 160);
        const double cellX = width / (columns - 1), cellY = height / (rows - 1);
        const double soften = fw * fw * .0004, limit = fw * .08;
        std::vector<double> packet(6 + columns * rows * 2);
        packet[0] = left; packet[1] = top; packet[2] = width; packet[3] = height;
        packet[4] = columns; packet[5] = rows;
        auto* values = packet.data() + 6;
        for (int y = 1; y < rows - 1; ++y) {
            requireCurrent(env, current);
            for (int x = 1; x < columns - 1; ++x) {
                if ((x & 7) == 0) requireCurrent(env, current);
                const double px = left + x * cellX, py = top + y * cellY;
                double sw = 0, sx = 0, sy = 0, envelope = 0;
                for (size_t i = 0; i < anchors.size(); i += 4) {
                    const double ax = px - anchors[i], ay = py - anchors[i+1];
                    const double t = std::clamp(std::hypot(ax, ay) / radius, 0., 1.);
                    const double fall = 1 - t * t * (3 - 2 * t);
                    const double weight = fall * fall / (ax * ax + ay * ay + soften);
                    sw += weight;
                    sx += anchors[i+2] * weight;
                    sy += anchors[i+3] * weight;
                    envelope = std::max(envelope, fall);
                }
                if (sw > 0) {
                    const double ox = sx / sw * envelope, oy = sy / sw * envelope;
                    const double length = std::hypot(ox, oy);
                    const double scale = length > limit ? limit / length : 1.;
                    const int i = (y * columns + x) * 2;
                    values[i] = ox * scale;
                    values[i+1] = oy * scale;
                }
            }
        }
        double slope = 0;
        for (int y = 0; y < rows - 1; ++y) {
            requireCurrent(env, current);
            for (int x = 0; x < columns - 1; ++x) {
                for (int c = 0; c < 2; ++c) {
                    const int i = (y * columns + x) * 2 + c, below = i + columns * 2;
                    const double dx = std::max(std::abs(values[i+2] - values[i]), std::abs(values[below+2] - values[below])) / cellX;
                    const double dy = std::max(std::abs(values[below] - values[i]), std::abs(values[below+2] - values[i+2])) / cellY;
                    slope = std::max(slope, dx + dy);
                }
            }
        }
        const double scale = std::min(1., .45 * (1 - 1e-12) / std::max(slope, 1e-300));
        if (scale < 1) for (size_t i = 6; i < packet.size(); ++i) packet[i] *= scale;
        requireCurrent(env, current);
        auto result = env->NewDoubleArray(static_cast<jsize>(packet.size()));
        if (!result) throw std::bad_alloc();
        env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(packet.size()), packet.data());
        return result;
    });
}

extern "C" JNIEXPORT void JNICALL JNI_GPU(runRenderSteps)(JNIEnv* env, jclass, jintArray faces,
    jint lutCount, jboolean warp, jboolean viewport, jboolean sharpen, jobject current, jobject action) {
    guarded(env, [&] {
        const auto steps = pb::gpu::renderSteps(ints(env, faces), lutCount, warp, viewport, sharpen);
        const auto cls = env->GetObjectClass(action);
        if (!cls) throw Failure("GL_ERROR", "Missing render stage adapter");
        const auto invoke = env->GetMethodID(cls, "execute", "(III)V");
        env->DeleteLocalRef(cls);
        if (!invoke) throw Failure("GL_ERROR", "Invalid render stage adapter");
        for (size_t rank = 0; rank < steps.size(); ++rank) {
            requireCurrent(env, current);
            const auto& step = steps[rank];
            env->CallVoidMethod(action, invoke, static_cast<jint>(rank),
                static_cast<jint>(step.stage), static_cast<jint>(step.inputIndex));
            if (env->ExceptionCheck()) return;
        }
    });
}

namespace {
using SourceCacheKey = std::tuple<std::string, int, int, std::string>;
struct SourceBitmapEntry {
    SourceCacheKey key;
    jobject bitmap;
    jlong bytes;
};
struct SourceBitmapCache {
    jlong budget;
    uint64_t bytes = 0;
    std::list<SourceBitmapEntry> entries;

    void erase(JNIEnv* env, std::list<SourceBitmapEntry>::iterator entry) {
        bytes -= entry->bytes;
        env->DeleteGlobalRef(entry->bitmap);
        entries.erase(entry);
    }
};
std::mutex sourceCachesMutex;
std::unordered_map<jlong, SourceBitmapCache> sourceCaches;
jlong nextSourceCache = 1;
}

extern "C" JNIEXPORT jlong JNICALL JNI_GPU(createSourceCache)(JNIEnv* env, jclass, jlong budget) {
    return guarded(env, jlong{0}, [&] {
        std::lock_guard<std::mutex> lock(sourceCachesMutex);
        if (budget <= 0 || nextSourceCache == std::numeric_limits<jlong>::max())
            throw Failure("RESOURCE_BUDGET", "Invalid source cache budget or identifier");
        const auto id = nextSourceCache++;
        sourceCaches.emplace(id, SourceBitmapCache{budget, 0, {}});
        return id;
    });
}

extern "C" JNIEXPORT jobject JNICALL JNI_GPU(getSourceBitmap)(JNIEnv* env, jclass, jlong id,
    jstring revision, jint width, jint height, jstring decoder) {
    return guarded(env, jobject{nullptr}, [&]() -> jobject {
        const SourceCacheKey key{utf(env, revision), width, height, utf(env, decoder)};
        std::lock_guard<std::mutex> lock(sourceCachesMutex);
        auto& entries = sourceCaches.at(id).entries;
        for (auto it = entries.begin(); it != entries.end(); ++it) {
            if (it->key != key) continue;
            entries.splice(entries.end(), entries, it);
            return env->NewLocalRef(it->bitmap);
        }
        return nullptr;
    });
}

extern "C" JNIEXPORT void JNICALL JNI_GPU(putSourceBitmap)(JNIEnv* env, jclass, jlong id,
    jstring revision, jint width, jint height, jstring decoder, jobject bitmap, jlong bytes) {
    guarded(env, [&] {
        if (!bitmap || bytes <= 0) throw Failure("GL_ERROR", "Invalid source bitmap");
        SourceCacheKey key{utf(env, revision), width, height, utf(env, decoder)};
        std::lock_guard<std::mutex> lock(sourceCachesMutex);
        auto& cache = sourceCaches.at(id);
        if (bytes > cache.budget) return;
        auto ref = env->NewGlobalRef(bitmap);
        if (!ref) throw std::bad_alloc();
        try {
            cache.entries.push_back({std::move(key), ref, bytes});
        } catch (...) {
            env->DeleteGlobalRef(ref);
            throw;
        }
        auto latest = std::prev(cache.entries.end());
        cache.bytes += bytes;
        for (auto it = cache.entries.begin(); it != latest; ++it) {
            if (it->key != latest->key) continue;
            cache.erase(env, it);
            break;
        }
        while (cache.bytes > static_cast<uint64_t>(cache.budget)) cache.erase(env, cache.entries.begin());
    });
}

extern "C" JNIEXPORT void JNICALL JNI_GPU(destroySourceCache)(JNIEnv* env, jclass, jlong id) {
    guarded(env, [&] {
        std::lock_guard<std::mutex> lock(sourceCachesMutex);
        const auto it = sourceCaches.find(id);
        if (it == sourceCaches.end()) return;
        for (const auto& entry : it->second.entries) env->DeleteGlobalRef(entry.bitmap);
        sourceCaches.erase(it);
    });
}

extern "C" JNIEXPORT jlong JNICALL JNI_GPU(createContext)(JNIEnv* env, jclass) {
    return guarded(env, jlong{0}, [&] {
        auto context = createContext();
        std::lock_guard<std::mutex> lock(contextMutex);
        if (nextContext > std::numeric_limits<int32_t>::max()) throw Failure("RESOURCE_BUDGET", "GPU context identifier space exhausted");
        const jlong id = nextContext++;
        context->id = id;
        contexts.emplace(id, std::move(context));
        return id;
    });
}
extern "C" JNIEXPORT void JNICALL JNI_GPU(makeCurrent)(JNIEnv* env, jclass, jlong id) {
    guarded(env, [&] {
        std::lock_guard<std::mutex> lock(contextMutex);
        auto it = contexts.find(id);
        if (it == contexts.end()) throw Failure("EGL_INIT", "GPU context is closed");
        it->second->makeCurrent();
    });
}
extern "C" JNIEXPORT void JNICALL JNI_GPU(destroyContext)(JNIEnv* env, jclass, jlong id) {
    guarded(env, [&] {
        std::lock_guard<std::mutex> lock(contextMutex);
        auto it = contexts.find(id);
        if (it == contexts.end()) return;
        if (it->second->owner != std::this_thread::get_id()) throw Failure("EGL_INIT", "GPU context closed on a different thread");
        contexts.erase(it);
    });
}
extern "C" JNIEXPORT jobjectArray JNICALL JNI_GPU(capabilities)(JNIEnv* env, jclass) {
    return guarded(env, static_cast<jobjectArray>(nullptr), [&] {
        if (eglGetCurrentContext() == EGL_NO_CONTEXT) throw Failure("EGL_INIT", "No current GPU context");
        const auto extensions = glString(GL_EXTENSIONS);
        std::vector<std::string> values = {
            std::to_string(glInt(GL_MAJOR_VERSION) * 10 + glInt(GL_MINOR_VERSION)),
            std::to_string(glInt(GL_MAX_TEXTURE_SIZE)), std::to_string(glInt(GL_MAX_3D_TEXTURE_SIZE)),
            std::to_string(glInt(GL_MAX_TEXTURE_IMAGE_UNITS)), std::to_string(glInt(GL_MAX_DRAW_BUFFERS)),
            extension(extensions, "GL_OES_texture_float_linear") ? "1" : "0",
            (extension(extensions, "GL_EXT_color_buffer_half_float") || extension(extensions, "GL_EXT_color_buffer_float")) ? "1" : "0",
            extension(extensions, "GL_EXT_color_buffer_float") ? "1" : "0",
            glString(GL_VENDOR), glString(GL_RENDERER), glString(GL_VERSION)
        };
        checkGl("GPU capability probe");
        auto result = env->NewObjectArray(static_cast<jsize>(values.size()), env->FindClass("java/lang/String"), nullptr);
        if (!result) throw std::bad_alloc();
        for (size_t i = 0; i < values.size(); ++i) {
            auto value = env->NewStringUTF(values[i].c_str());
            if (!value) throw std::bad_alloc();
            env->SetObjectArrayElement(result, static_cast<jsize>(i), value);
            env->DeleteLocalRef(value);
        }
        return result;
    });
}
extern "C" JNIEXPORT jint JNICALL JNI_GPU(compileProgram)(JNIEnv* env, jclass, jstring vertex, jstring fragment, jstring labelValue) {
    return guarded(env, jint{0}, [&] {
        return static_cast<jint>(linkProgram(utf(env, vertex), utf(env, fragment), utf(env, labelValue)));
    });
}
extern "C" JNIEXPORT void JNICALL JNI_GPU(deleteProgram)(JNIEnv* env, jclass, jint program) {
    guarded(env, [&] {
        currentContext().uniforms.erase(static_cast<GLuint>(program));
        glDeleteProgram(static_cast<GLuint>(program));
    });
}
extern "C" JNIEXPORT void JNICALL JNI_GPU(deleteTexture)(JNIEnv* env, jclass, jint textureValue, jint framebufferValue) {
    guarded(env, [&] {
        const GLuint texture = static_cast<GLuint>(textureValue), framebuffer = static_cast<GLuint>(framebufferValue);
        glDeleteFramebuffers(1, &framebuffer); glDeleteTextures(1, &texture);
    });
}
extern "C" JNIEXPORT void JNICALL JNI_GPU(initializeSession)(JNIEnv* env, jclass) {
    guarded(env, [&] {
        currentContext();
        glDisable(GL_DEPTH_TEST); glDisable(GL_BLEND); glDisable(GL_DITHER);
        glDisable(GL_SCISSOR_TEST); glDisable(GL_STENCIL_TEST);
        glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
        checkGl("session init");
    });
}
extern "C" JNIEXPORT void JNICALL JNI_GPU(draw)(JNIEnv* env, jclass, jint program, jint fbo, jint width, jint height,
    jobjectArray textureNamesValue, jintArray texturesValue, jintArray targetsValue,
    jobjectArray uniformNamesValue, jintArray typesValue, jintArray countsValue, jintArray integersValue, jfloatArray floatsValue) {
    guarded(env, [&] {
        auto& context = currentContext();
        pixelBytes(width, height, 1);
        const auto textureNames = strings(env, textureNamesValue);
        const auto textures = ints(env, texturesValue), targets = ints(env, targetsValue);
        const auto names = strings(env, uniformNamesValue);
        const auto types = ints(env, typesValue), counts = ints(env, countsValue), integers = ints(env, integersValue);
        const auto values = floats(env, floatsValue);
        drawPass(context,program,fbo,width,height,textureNames,textures,targets,names,types,counts,integers,values);
    });
}
extern "C" JNIEXPORT void JNICALL JNI_GPU(uploadBitmap)(JNIEnv* env, jclass, jint texture, jobject bitmap) {
    guarded(env, [&] {
        uploadBitmapPixels(env,static_cast<GLuint>(texture),bitmap);
    });
}
extern "C" JNIEXPORT jobject JNICALL JNI_GPU(readBitmap)(JNIEnv* env, jclass, jint fbo, jint width, jint height, jobject callback) {
    return guarded(env, static_cast<jobject>(nullptr), [&] {
        const auto size = pixelBytes(width, height, 4);
        Readback readback;
        readback.read(env, fbo, width, height, GL_UNSIGNED_BYTE, size, callback);
        jclass bitmapClass = env->FindClass("android/graphics/Bitmap");
        if (!bitmapClass) throw Failure("GL_ERROR", "Bitmap API unavailable");
        jclass configClass = env->FindClass("android/graphics/Bitmap$Config");
        if (!bitmapClass || !configClass) throw Failure("GL_ERROR", "Bitmap API unavailable");
        jfieldID configField = env->GetStaticFieldID(configClass, "ARGB_8888", "Landroid/graphics/Bitmap$Config;");
        if (!configField) throw Failure("GL_ERROR", "Bitmap config field unavailable");
        jmethodID create = env->GetStaticMethodID(bitmapClass, "createBitmap", "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;");
        if (!create) throw Failure("GL_ERROR", "Bitmap creation API unavailable");
        const auto copy = env->GetMethodID(bitmapClass, "copyPixelsFromBuffer", "(Ljava/nio/Buffer;)V");
        if (!copy) throw Failure("GL_ERROR", "Bitmap pixel-copy API unavailable");
        const auto premultiplied = env->GetMethodID(bitmapClass, "setPremultiplied", "(Z)V");
        if (!premultiplied) throw Failure("GL_ERROR", "Bitmap alpha API unavailable");
        const auto recycle = env->GetMethodID(bitmapClass, "recycle", "()V");
        if (!recycle) throw Failure("GL_ERROR", "Bitmap recycle API unavailable");
        jobject config = env->GetStaticObjectField(configClass, configField);
        if (!config || env->ExceptionCheck()) throw Failure("GL_ERROR", "Bitmap config unavailable");
        jobject result = env->CallStaticObjectMethod(bitmapClass, create, width, height, config);
        if (!result || env->ExceptionCheck()) throw Failure("RESOURCE_BUDGET", "Cannot create readback Bitmap");
        BitmapRecycle cleanup{env, result, recycle};
        jobject buffer = env->NewDirectByteBuffer(readback.data, static_cast<jlong>(size));
        if (!buffer) throw std::bad_alloc();
        env->CallVoidMethod(result, copy, buffer);
        if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Bitmap pixel copy failed");
        readback.finishMapping();
        env->CallVoidMethod(result, premultiplied, JNI_FALSE);
        if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Bitmap alpha setup failed");
        requireCurrent(env, callback);
        cleanup.bitmap = nullptr;
        return result;
    });
}
extern "C" JNIEXPORT jfloatArray JNICALL JNI_GPU(readFloats)(JNIEnv* env, jclass, jint fbo, jint width, jint height, jobject callback) {
    return guarded(env, static_cast<jfloatArray>(nullptr), [&] {
        const auto size = pixelBytes(width, height, 16);
        Readback readback;
        readback.read(env, fbo, width, height, GL_FLOAT, size, callback);
        auto result = env->NewFloatArray(static_cast<jsize>(size / sizeof(jfloat)));
        if (!result) throw std::bad_alloc();
        env->SetFloatArrayRegion(result, 0, static_cast<jsize>(size / sizeof(jfloat)), static_cast<const jfloat*>(readback.data));
        if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Cannot copy float readback");
        readback.finishMapping();
        requireCurrent(env, callback);
        return result;
    });
}

namespace {
GLenum floatFormat(jint components) {
    switch (components) {
        case 1: return GL_RED;
        case 2: return GL_RG;
        case 4: return GL_RGBA;
        default: throw Failure("GL_ERROR", "Unsupported float texture component count");
    }
}
void uploadFloats(GLuint texture, jint width, jint height, jint components, const std::vector<jfloat>& data) {
    const auto pixels = pixelBytes(width, height, 1);
    const auto format = floatFormat(components);
    if (pixels * static_cast<size_t>(components) != data.size()) throw Failure("GL_ERROR", "Invalid float texture payload");
    glBindTexture(GL_TEXTURE_2D, texture);
    glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, width, height, format, GL_FLOAT, data.data());
    glBindTexture(GL_TEXTURE_2D, 0);
    checkGl("upload float texture");
}
GLuint makeFloatTexture(jint width, jint height, jint format, jint components, const std::vector<float>& data) {
    if (components != 2 && components != 4) throw Failure("GL_ERROR", "Unsupported data texture format");
    if ((components == 2 && format != GL_RG32F) || (components == 4 && format != GL_RGBA32F))
        throw Failure("GL_ERROR", "Data texture format mismatch");
    if (pixelBytes(width, height, 1) * components != data.size()) throw Failure("GL_ERROR", "Invalid data texture payload");
    GLuint texture = 0;
    try {
        glGenTextures(1, &texture);
        if (!texture) throw Failure("GL_ERROR", "Cannot allocate data texture");
        glBindTexture(GL_TEXTURE_2D, texture);
        glTexStorage2D(GL_TEXTURE_2D, 1, static_cast<GLenum>(format), width, height);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        uploadFloats(texture, width, height, components, data);
        return texture;
    } catch (...) {
        glBindTexture(GL_TEXTURE_2D, 0);
        if (texture) glDeleteTextures(1, &texture);
        throw;
    }
}
}
extern "C" JNIEXPORT void JNICALL JNI_GPU(uploadFloats)(JNIEnv* env, jclass, jint texture, jint width, jint height, jint components, jfloatArray data) {
    guarded(env, [&] { uploadFloats(static_cast<GLuint>(texture), width, height, components, floats(env, data)); });
}
extern "C" JNIEXPORT jint JNICALL JNI_GPU(createFloatTexture)(JNIEnv* env, jclass, jint width, jint height, jint format, jint components, jfloatArray dataValue) {
    return guarded(env, jint{0}, [&] { return static_cast<jint>(makeFloatTexture(width, height, format, components, floats(env, dataValue))); });
}
extern "C" JNIEXPORT jint JNICALL JNI_GPU(createLut)(JNIEnv* env, jclass, jstring hashValue, jint size, jfloatArray rgbValue) {
    return guarded(env, jint{0}, [&] {
        const auto hash = utf(env, hashValue);
        return withCurrentResources([&](Context& context) {
            if (const auto existing = context.lutTextures.find(hash)) return static_cast<jint>(existing);
            if (size < 2 || size > 65 || size > glInt(GL_MAX_3D_TEXTURE_SIZE)) throw Failure("UNSUPPORTED", "Unsupported 3D LUT size");
            const auto rgb = floats(env, rgbValue);
            const size_t pixels = static_cast<size_t>(size) * size * size;
            if (rgb.size() != pixels * 3) throw Failure("GL_ERROR", "Invalid 3D LUT payload");
            static_assert(sizeof(_Float16) == 2);
            std::vector<_Float16> rgba(pixels * 4, 1.f);
            for (size_t i = 0; i < pixels; ++i) {
                for (size_t c = 0; c < 3; ++c) {
                    rgba[i * 4 + c] = static_cast<_Float16>(rgb[i * 3 + c]);
                }
            }
            const size_t bytes = pixels * 8;
            context.lutTextures.makeRoom(bytes);
            GLuint texture = 0;
            try {
                glGenTextures(1, &texture);
                if (!texture) throw Failure("GL_ERROR", "Cannot allocate 3D LUT");
                glBindTexture(GL_TEXTURE_3D, texture);
                glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
                glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
                glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
                glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
                glTexParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_R, GL_CLAMP_TO_EDGE);
                glTexStorage3D(GL_TEXTURE_3D, 1, GL_RGBA16F, size, size, size);
                glTexSubImage3D(GL_TEXTURE_3D, 0, 0, 0, 0, size, size, size, GL_RGBA, GL_HALF_FLOAT, rgba.data());
                glBindTexture(GL_TEXTURE_3D, 0);
                checkGl("upload 3D LUT");
                context.lutTextures.insert(hash, texture, bytes);
                return static_cast<jint>(texture);
            } catch (...) {
                glBindTexture(GL_TEXTURE_3D, 0);
                if (texture) glDeleteTextures(1, &texture);
                throw;
            }
        });
    });
}
extern "C" JNIEXPORT void JNICALL JNI_GPU(linearFilter)(JNIEnv* env, jclass, jint texture) {
    guarded(env, [&] {
        glBindTexture(GL_TEXTURE_2D, static_cast<GLuint>(texture));
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glBindTexture(GL_TEXTURE_2D, 0);
        checkGl("set linear sampling");
    });
}
extern "C" JNIEXPORT jint JNICALL JNI_GPU(takeError)(JNIEnv*, jclass) {
    GLenum seen = GL_NO_ERROR;
    for (GLenum error = glGetError(); error != GL_NO_ERROR; error = glGetError()) {
        if (seen != 0x0507) seen = error;
    }
    return static_cast<jint>(seen);
}
extern "C" JNIEXPORT void JNICALL JNI_GPU(finish)(JNIEnv* env, jclass) {
    guarded(env, [&] { glFinish(); checkGl("finish GPU work"); });
}

extern "C" JNIEXPORT jlong JNICALL JNI_GPU(createPool)(JNIEnv* env, jclass, jlong budget) {
    return guarded(env, jlong{0}, [&] {
        if (budget <= 0) throw Failure("RESOURCE_BUDGET", "Invalid pool budget");
        return withCurrentResources([&](Context& context) {
            auto pool = std::make_unique<pb::gpu::TexturePool>(static_cast<uint64_t>(budget), allocateTexture, destroyTexture);
            const auto id = newResourceId(context);
            context.pools.emplace(id, std::move(pool));
            return resourceHandle(context, id);
        });
    });
}
extern "C" JNIEXPORT jlongArray JNICALL JNI_GPU(acquireTexture)(JNIEnv* env, jclass, jlong handle, jint width, jint height, jint format, jstring labelValue) {
    return guarded(env, static_cast<jlongArray>(nullptr), [&] {
        const auto label = utf(env, labelValue);
        const int bpp = formatBytes(format);
        return withResource(handle, true, [&](Context& context, uint32_t id) {
            auto& pool = poolFor(context, id);
            const auto& texture = pool.acquire(width, height, format, bpp, label);
            try {
                return publishTexturePacket(env, pool, descriptor(texture));
            } catch (...) { pool.release(texture.id); throw; }
        });
    });
}
extern "C" JNIEXPORT jlongArray JNICALL JNI_GPU(describeTexture)(JNIEnv* env, jclass, jlong handle, jlong texture) {
    return guarded(env, static_cast<jlongArray>(nullptr), [&] {
        return withResource(handle, false, [&](Context& context, uint32_t id) { return longArray(env, descriptor(poolFor(context, id).texture(texture))); });
    });
}
extern "C" JNIEXPORT void JNICALL JNI_GPU(releaseTexture)(JNIEnv* env, jclass, jlong handle, jlong texture) {
    guarded(env, [&] { withResource(handle, false, [&](Context& context, uint32_t id) { poolFor(context, id).release(texture); }); });
}
extern "C" JNIEXPORT jboolean JNICALL JNI_GPU(textureInUse)(JNIEnv* env, jclass, jlong handle, jlong texture) {
    return guarded(env, jboolean{JNI_FALSE}, [&] {
        std::lock_guard<std::mutex> lock(contextMutex);
        const auto it = contexts.find(static_cast<jlong>(static_cast<uint64_t>(handle) >> 32));
        if (it == contexts.end()) return jboolean{JNI_FALSE};
        const auto pool = it->second->pools.find(static_cast<uint32_t>(handle));
        return static_cast<jboolean>(pool != it->second->pools.end() && pool->second->inUse(texture));
    });
}
extern "C" JNIEXPORT jlong JNICALL JNI_GPU(poolBytes)(JNIEnv* env, jclass, jlong handle) {
    return guarded(env, jlong{0}, [&] {
        return withResource(handle, false, [&](Context& context, uint32_t id) { return static_cast<jlong>(poolFor(context, id).bytes()); });
    });
}
extern "C" JNIEXPORT jlongArray JNICALL JNI_GPU(trimPool)(JNIEnv* env, jclass, jlong handle, jlong target) {
    return guarded(env, static_cast<jlongArray>(nullptr), [&] {
        if (target < 0) throw Failure("RESOURCE_BUDGET", "Invalid pool trim target");
        return withResource(handle, true, [&](Context& context, uint32_t id) {
            auto& pool = poolFor(context, id);
            pool.trimTo(static_cast<uint64_t>(target));
            return publishTexturePacket(env, pool, {});
        });
    });
}
extern "C" JNIEXPORT void JNICALL JNI_GPU(clearPool)(JNIEnv* env, jclass, jlong handle) {
    guarded(env, [&] {
        withResource(handle, true, [&](Context& context, uint32_t id) {
            auto& pool = poolFor(context, id);
            for (auto& cache : context.stageCaches) if (&cache.second->pool() == &pool) cache.second->clear();
            pool.clear();
            pool.clearRetired();
        });
    });
}
extern "C" JNIEXPORT jlong JNICALL JNI_GPU(createStageCache)(JNIEnv* env, jclass, jlong poolHandle, jlong budget) {
    return guarded(env, jlong{0}, [&] {
        if (budget < 0) throw Failure("RESOURCE_BUDGET", "Invalid stage cache budget");
        return withResource(poolHandle, false, [&](Context& context, uint32_t poolId) {
            auto cache = std::make_unique<pb::gpu::StageCache>(poolFor(context, poolId), static_cast<uint64_t>(budget));
            const auto id = newResourceId(context);
            context.stageCaches.emplace(id, std::move(cache));
            return resourceHandle(context, id);
        });
    });
}
extern "C" JNIEXPORT jlong JNICALL JNI_GPU(lookupStage)(JNIEnv* env, jclass, jlong handle, jstring stageId, jstring version, jstring digest) {
    return guarded(env, jlong{0}, [&] {
        const pb::gpu::StageKey key{utf(env, stageId), utf(env, version), utf(env, digest)};
        return withResource(handle, false, [&](Context& context, uint32_t id) { return static_cast<jlong>(cacheFor(context, id).lookup(key)); });
    });
}
extern "C" JNIEXPORT jboolean JNICALL JNI_GPU(putStage)(JNIEnv* env, jclass, jlong handle, jstring stageId, jstring version, jstring digest, jlong texture, jint rank) {
    return guarded(env, jboolean{JNI_FALSE}, [&] {
        const pb::gpu::StageKey key{utf(env, stageId), utf(env, version), utf(env, digest)};
        return withResource(handle, false, [&](Context& context, uint32_t id) { return static_cast<jboolean>(cacheFor(context, id).put(key, texture, rank)); });
    });
}
extern "C" JNIEXPORT jboolean JNICALL JNI_GPU(containsStage)(JNIEnv* env, jclass, jlong handle, jstring stageId, jstring version, jstring digest) {
    return guarded(env, jboolean{JNI_FALSE}, [&] {
        const pb::gpu::StageKey key{utf(env, stageId), utf(env, version), utf(env, digest)};
        return withResource(handle, false, [&](Context& context, uint32_t id) { return static_cast<jboolean>(cacheFor(context, id).contains(key)); });
    });
}
extern "C" JNIEXPORT jlong JNICALL JNI_GPU(stageCacheBytes)(JNIEnv* env, jclass, jlong handle) {
    return guarded(env, jlong{0}, [&] {
        return withResource(handle, false, [&](Context& context, uint32_t id) { return static_cast<jlong>(cacheFor(context, id).bytes()); });
    });
}
extern "C" JNIEXPORT jobjectArray JNICALL JNI_GPU(stageCacheKeys)(JNIEnv* env, jclass, jlong handle) {
    return guarded(env, static_cast<jobjectArray>(nullptr), [&] {
        return withResource(handle, false, [&](Context& context, uint32_t id) {
            std::vector<std::string> values;
            for (const auto& key : cacheFor(context, id).keys()) {
                values.push_back(key.stageId); values.push_back(key.version); values.push_back(key.digest);
            }
            return stringArray(env, values);
        });
    });
}
extern "C" JNIEXPORT jobjectArray JNICALL JNI_GPU(stageCacheStats)(JNIEnv* env, jclass, jlong handle) {
    return guarded(env, static_cast<jobjectArray>(nullptr), [&] {
        return withResource(handle, false, [&](Context& context, uint32_t id) {
            auto& cache = cacheFor(context, id);
            std::map<std::string, std::pair<uint64_t, uint64_t>> totals;
            for (const auto& value : cache.hits()) totals[value.first].first = value.second;
            for (const auto& value : cache.misses()) totals[value.first].second = value.second;
            std::vector<std::string> values;
            for (const auto& value : totals) {
                values.push_back(value.first); values.push_back(std::to_string(value.second.first)); values.push_back(std::to_string(value.second.second));
            }
            return stringArray(env, values);
        });
    });
}
extern "C" JNIEXPORT void JNICALL JNI_GPU(resetStageStats)(JNIEnv* env, jclass, jlong handle) {
    guarded(env, [&] { withResource(handle, false, [&](Context& context, uint32_t id) { cacheFor(context, id).resetStats(); }); });
}
extern "C" JNIEXPORT void JNICALL JNI_GPU(clearStageCache)(JNIEnv* env, jclass, jlong handle) {
    guarded(env, [&] { withResource(handle, false, [&](Context& context, uint32_t id) { cacheFor(context, id).clear(); }); });
}

extern "C" JNIEXPORT jlong JNICALL JNI_GPU(createProgramCache)(JNIEnv* env, jclass, jobject assetManager) {
    return guarded(env, jlong{0}, [&] {
        return withCurrentResources([&](Context& context) {
            auto state = std::make_unique<ProgramCacheState>([&context](uint32_t program) {
                context.uniforms.erase(program); glDeleteProgram(program);
            });
            if (assetManager) {
                if (env->GetJavaVM(&state->vm) != JNI_OK) throw Failure("SHADER_COMPILE", "Java VM unavailable");
                state->assetOwner = env->NewGlobalRef(assetManager);
                if (!state->assetOwner) throw std::bad_alloc();
                state->assets = AAssetManager_fromJava(env, state->assetOwner);
                if (!state->assets) throw Failure("SHADER_COMPILE", "Native shader assets unavailable");
            }
            const auto id = newResourceId(context);
            context.programCaches.emplace(id, std::move(state));
            return resourceHandle(context, id);
        });
    });
}
extern "C" JNIEXPORT jint JNICALL JNI_GPU(lookupProgram)(JNIEnv* env, jclass, jlong handle, jstring keyValue) {
    return guarded(env, jint{0}, [&] {
        const auto key = utf(env, keyValue);
        return withResource(handle, false, [&](Context& context, uint32_t id) { return static_cast<jint>(programsFor(context, id).programs.find(key)); });
    });
}
extern "C" JNIEXPORT jint JNICALL JNI_GPU(adoptProgram)(JNIEnv* env, jclass, jlong handle, jstring keyValue, jint program) {
    return guarded(env, jint{0}, [&] {
        const auto key = utf(env, keyValue);
        return withResource(handle, true, [&](Context& context, uint32_t id) { return static_cast<jint>(programsFor(context, id).programs.adopt(key, static_cast<uint32_t>(program))); });
    });
}
extern "C" JNIEXPORT jint JNICALL JNI_GPU(obtainAssetProgram)(JNIEnv* env, jclass, jlong handle, jstring baseValue, jstring versionValue) {
    return guarded(env, jint{0}, [&] {
        const auto base = utf(env, baseValue), version = utf(env, versionValue);
        return withResource(handle, true, [&](Context& context, uint32_t id) {
            return static_cast<jint>(assetProgram(programsFor(context,id),base,version));
        });
    });
}
extern "C" JNIEXPORT jint JNICALL JNI_GPU(programCacheSize)(JNIEnv* env, jclass, jlong handle) {
    return guarded(env, jint{0}, [&] {
        return withResource(handle, false, [&](Context& context, uint32_t id) { return static_cast<jint>(programsFor(context, id).programs.size()); });
    });
}
extern "C" JNIEXPORT void JNICALL JNI_GPU(clearProgramCache)(JNIEnv* env, jclass, jlong handle) {
    guarded(env, [&] { withResource(handle, true, [&](Context& context, uint32_t id) { programsFor(context, id).programs.clear(); }); });
}

extern "C" JNIEXPORT jint JNICALL JNI_GPU(cachedLut)(JNIEnv* env, jclass, jstring hashValue) {
    return guarded(env, jint{0}, [&] {
        const auto hash = utf(env, hashValue);
        return withCurrentResources([&](Context& context) {
            return static_cast<jint>(context.lutTextures.find(hash));
        });
    });
}
extern "C" JNIEXPORT jint JNICALL JNI_GPU(cachedWarpAtlas)(JNIEnv* env, jclass, jstring hashValue) {
    return guarded(env, jint{0}, [&] {
        const auto hash = utf(env, hashValue);
        return withCurrentResources([&](Context& context) {
            return static_cast<jint>(context.warpTextures.find(hash));
        });
    });
}
extern "C" JNIEXPORT jint JNICALL JNI_GPU(createWarpAtlas)(JNIEnv* env, jclass, jstring hashValue, jintArray columnsValue, jintArray rowsValue, jobjectArray displacementValues) {
    return guarded(env, jint{0}, [&] {
        const auto hash = utf(env, hashValue);
        const auto columns = ints(env, columnsValue), rows = ints(env, rowsValue);
        if (columns.empty() || columns.size() > 8 || columns.size() != rows.size() || !displacementValues ||
            static_cast<size_t>(env->GetArrayLength(displacementValues)) != columns.size()) throw Failure("UNSUPPORTED", "Invalid warp grid packet");
        std::vector<pb::gpu::WarpGrid> grids;
        grids.reserve(columns.size());
        for (size_t i = 0; i < columns.size(); ++i) {
            if (columns[i] < 2 || columns[i] > 128 || rows[i] < 2 || rows[i] > 160) throw Failure("UNSUPPORTED", "Invalid warp grid dimensions");
            auto array = static_cast<jdoubleArray>(env->GetObjectArrayElement(displacementValues, static_cast<jsize>(i)));
            if (!array) throw Failure("UNSUPPORTED", "Missing warp displacements");
            try {
                const jsize size = env->GetArrayLength(array);
                if (size != columns[i] * rows[i] * 2) throw Failure("UNSUPPORTED", "Warp displacement length mismatch");
                std::vector<jdouble> data(static_cast<size_t>(size));
                env->GetDoubleArrayRegion(array, 0, size, data.data());
                if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Cannot read warp displacements");
                grids.push_back({columns[i], rows[i], std::move(data)});
            } catch (...) { env->DeleteLocalRef(array); throw; }
            env->DeleteLocalRef(array);
        }
        const auto data = pb::gpu::packWarpAtlas(grids);
        return withCurrentResources([&](Context& context) {
            if (const auto existing = context.warpTextures.find(hash)) return static_cast<jint>(existing);
            const auto bytes = data.size() * sizeof(float);
            context.warpTextures.makeRoom(bytes);
            const GLuint texture = makeFloatTexture(128, static_cast<jint>(160 * grids.size()), GL_RG32F, 2, data);
            try { context.warpTextures.insert(hash, texture, bytes); }
            catch (...) { glDeleteTextures(1, &texture); throw; }
            return static_cast<jint>(texture);
        });
    });
}

extern "C" JNIEXPORT jint JNICALL JNI_GPU(createToneTable)(JNIEnv* env, jclass, jdoubleArray parameters) {
    return guarded(env, jint{0}, [&] {
        const auto rgba = pb::gpu::buildToneTable(doubles(env, parameters));
        return static_cast<jint>(makeFloatTexture(pb::gpu::TONE_SIZE, 3, GL_RGBA32F, 4, rgba));
    });
}
extern "C" JNIEXPORT jintArray JNICALL JNI_GPU(createHslTable)(JNIEnv* env, jclass, jdoubleArray parameters) {
    return guarded(env, static_cast<jintArray>(nullptr), [&] {
        const auto table = pb::gpu::buildHslTable(doubles(env, parameters));
        const GLuint texture = makeFloatTexture(pb::gpu::HSL_SIZE, 1, GL_RGBA32F, 4, table.rgba);
        try {
            auto result = env->NewIntArray(2);
            if (!result) throw std::bad_alloc();
            const jint values[] = {static_cast<jint>(texture), table.active ? 1 : 0};
            env->SetIntArrayRegion(result, 0, 2, values);
            if (env->ExceptionCheck()) throw std::bad_alloc();
            return result;
        } catch (...) { glDeleteTextures(1, &texture); throw; }
    });
}
extern "C" JNIEXPORT jfloatArray JNICALL JNI_GPU(planDehaze)(JNIEnv* env, jclass, jint fbo, jint width, jint height, jdouble strength, jobject callback) {
    return guarded(env, static_cast<jfloatArray>(nullptr), [&]() -> jfloatArray {
        if (strength <= .001 || width < 8 || height < 8) return nullptr;
        const auto size = pixelBytes(width, height, 16);
        Readback readback;
        readback.read(env, fbo, width, height, GL_FLOAT, size, callback);
        const auto plan = pb::gpu::planDehaze(static_cast<const float*>(readback.data), size / sizeof(float), width, height, strength,
            [&] { requireCurrent(env, callback); });
        readback.finishMapping();
        if (!plan) return nullptr;
        const jfloat values[] = {plan->aR, plan->aG, plan->aB, plan->strength, plan->omega, plan->meanDark};
        auto result = env->NewFloatArray(6);
        if (!result) throw std::bad_alloc();
        env->SetFloatArrayRegion(result, 0, 6, values);
        return result;
    });
}
extern "C" JNIEXPORT jintArray JNICALL JNI_GPU(repairBlemish)(JNIEnv* env, jclass, jintArray pixels,
    jint roiWidth, jint roiHeight, jint roiX, jint roiY, jint imageWidth, jint imageHeight,
    jfloatArray skinValue, jbooleanArray protectValue, jintArray candidatesValue, jdouble strength, jdouble faceWidth,
    jboolean corrected, jobject callback) {
    return guarded(env, static_cast<jintArray>(nullptr), [&] {
        const auto n = pixelBytes(roiWidth, roiHeight, 4) / 4;
        if (!pixels || !protectValue || static_cast<size_t>(env->GetArrayLength(pixels)) != n ||
            static_cast<size_t>(env->GetArrayLength(protectValue)) != n) throw Failure("GL_ERROR", "Invalid blemish pixel/protection packet");
        std::vector<uint32_t> source(n);
        std::vector<uint8_t> protect(n);
        env->GetIntArrayRegion(pixels, 0, static_cast<jsize>(n), reinterpret_cast<jint*>(source.data()));
        env->GetBooleanArrayRegion(protectValue, 0, static_cast<jsize>(n), protect.data());
        if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Cannot read blemish pixels");
        const auto skin = floats(env, skinValue);
        const auto xy = ints(env, candidatesValue);
        if (xy.size() % 2) throw Failure("GL_ERROR", "Invalid blemish candidate coordinates");
        std::vector<pb::gpu::BlemishPoint> candidates;
        candidates.reserve(xy.size() / 2);
        for (size_t i = 0; i < xy.size(); i += 2) candidates.push_back({xy[i], xy[i + 1]});
        const auto output = pb::gpu::repairBlemish(source, roiWidth, roiHeight, roiX, roiY, imageWidth, imageHeight,
            skin, protect, candidates, strength, faceWidth, corrected != JNI_FALSE, [&] { requireCurrent(env, callback); });
        auto result = env->NewIntArray(static_cast<jsize>(output.size()));
        if (!result) throw std::bad_alloc();
        env->SetIntArrayRegion(result, 0, static_cast<jsize>(output.size()), reinterpret_cast<const jint*>(output.data()));
        return result;
    });
}

extern "C" JNIEXPORT jintArray JNICALL JNI_GPU(wrinkleRoi)(JNIEnv* env, jclass, jfloatArray xyzValue, jint width, jint height, jintArray regionsValue, jint version, jobject callback) {
    return guarded(env, static_cast<jintArray>(nullptr), [&]() -> jintArray {
        const auto xyz = floats(env, xyzValue);
        const auto regions = ints(env, regionsValue);
        std::vector<pb::gpu::WrinkleRequest> requests;
        requests.reserve(regions.size());
        for (int region : regions) requests.push_back({region, 1.});
        const auto roi = pb::gpu::wrinkleRoi(xyz, width, height, requests, version, [&] { requireCurrent(env, callback); });
        if (!roi) return nullptr;
        auto result = env->NewIntArray(4);
        if (!result) throw std::bad_alloc();
        env->SetIntArrayRegion(result, 0, 4, roi->data());
        return result;
    });
}
extern "C" JNIEXPORT void JNICALL JNI_GPU(repairWrinkle)(JNIEnv* env, jclass, jintArray pixels,
    jint roiWidth, jint roiHeight, jint roiX, jint roiY, jint imageWidth, jint imageHeight,
    jfloatArray skinValue, jfloatArray protectValue, jfloatArray xyzValue, jintArray regionsValue, jdoubleArray amountsValue,
    jdouble faceAmount, jobject callback) {
    guarded(env, [&] {
        const auto n = pixelBytes(roiWidth, roiHeight, 4) / 4;
        if (!pixels || static_cast<size_t>(env->GetArrayLength(pixels)) != n) throw Failure("GL_ERROR", "Invalid wrinkle pixel packet");
        std::vector<uint32_t> source(n);
        env->GetIntArrayRegion(pixels, 0, static_cast<jsize>(n), reinterpret_cast<jint*>(source.data()));
        if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Cannot read wrinkle pixels");
        const auto skin = floats(env, skinValue), protect = floats(env, protectValue), xyz = floats(env, xyzValue);
        const auto regions = ints(env, regionsValue);
        const auto amounts = doubles(env, amountsValue);
        if (regions.size() != amounts.size()) throw Failure("GL_ERROR", "Invalid wrinkle request packet");
        std::vector<pb::gpu::WrinkleRequest> requests;
        requests.reserve(regions.size());
        for (size_t i = 0; i < regions.size(); ++i) requests.push_back({regions[i], amounts[i]});
        pb::gpu::repairWrinkle(source, roiWidth, roiHeight, roiX, roiY, imageWidth, imageHeight, skin, protect, xyz, requests, faceAmount,
            [&] { requireCurrent(env, callback); });
        env->SetIntArrayRegion(pixels, 0, static_cast<jsize>(source.size()), reinterpret_cast<const jint*>(source.data()));
    });
}
extern "C" JNIEXPORT jfloatArray JNICALL JNI_GPU(resampleSkinMask)(JNIEnv* env, jclass, jfloatArray weightsValue, jint maskWidth, jint maskHeight,
    jint roiX, jint roiY, jint roiWidth, jint roiHeight, jint imageWidth, jint imageHeight) {
    return guarded(env, static_cast<jfloatArray>(nullptr), [&] {
        const auto output = pb::gpu::resampleSkinMask(floats(env, weightsValue), maskWidth, maskHeight, roiX, roiY, roiWidth, roiHeight, imageWidth, imageHeight);
        auto result = env->NewFloatArray(static_cast<jsize>(output.size()));
        if (!result) throw std::bad_alloc();
        env->SetFloatArrayRegion(result, 0, static_cast<jsize>(output.size()), output.data());
        return result;
    });
}
extern "C" JNIEXPORT jfloatArray JNICALL JNI_GPU(roiLandmarks)(JNIEnv* env, jclass, jfloatArray xyzValue, jint roiX, jint roiY,
    jint roiWidth, jint roiHeight, jint imageWidth, jint imageHeight) {
    return guarded(env, static_cast<jfloatArray>(nullptr), [&] {
        const auto output = pb::gpu::roiLandmarks(floats(env, xyzValue), roiX, roiY, roiWidth, roiHeight, imageWidth, imageHeight);
        auto result = env->NewFloatArray(static_cast<jsize>(output.size()));
        if (!result) throw std::bad_alloc();
        env->SetFloatArrayRegion(result, 0, static_cast<jsize>(output.size()), output.data());
        return result;
    });
}

extern "C" JNIEXPORT jdoubleArray JNICALL JNI_GPU(blemishCandidates)(JNIEnv* env, jclass, jint fbo, jint width, jint height, jint offsetX, jint offsetY, jobject callback) {
    return guarded(env, static_cast<jdoubleArray>(nullptr), [&] {
        const auto size = pixelBytes(width, height, 16);
        Readback readback;
        readback.read(env, fbo, width, height, GL_FLOAT, size, callback);
        const auto candidates = pb::gpu::selectBlemishCandidates(static_cast<const float*>(readback.data), size / sizeof(float), width, height, offsetX, offsetY,
            [&] { requireCurrent(env, callback); });
        readback.finishMapping();
        std::vector<jdouble> values;
        values.reserve(candidates.size() * 3);
        for (const auto& candidate : candidates) { values.push_back(candidate.x); values.push_back(candidate.y); values.push_back(candidate.score); }
        auto result = env->NewDoubleArray(static_cast<jsize>(values.size()));
        if (!result) throw std::bad_alloc();
        if (!values.empty()) env->SetDoubleArrayRegion(result, 0, static_cast<jsize>(values.size()), values.data());
        return result;
    });
}

namespace {
pb::gpu::Image pipelineImage(const pb::gpu::Texture& texture) {
    return {texture.id,texture.allocation.texture,texture.allocation.framebuffer,texture.width,texture.height};
}
std::shared_ptr<const pb::gpu::MaskData> obtainCachedMask(JNIEnv*,Context&,jobject,const std::vector<float>&,jobject);
class NativeStageRuntime final:public pb::gpu::CachedStageRuntime {
    Context& context_;
    pb::gpu::TexturePool& pool_;
    ProgramCacheState& programs_;
    std::string version_;
    JNIEnv* env_;
    jobject callback_;
    jobject sourceBitmap_=nullptr;
    pb::gpu::StageCache* cache_=nullptr;
    jobject maskInput_=nullptr;
    const std::vector<float>* maskCoordinates_=nullptr;
    std::shared_ptr<const pb::gpu::MaskData> mask_;
public:
    NativeStageRuntime(Context& c,pb::gpu::TexturePool& p,ProgramCacheState& programs,std::string version,JNIEnv* env,jobject callback)
        :context_(c),pool_(p),programs_(programs),version_(std::move(version)),env_(env),callback_(callback) {}
    void bindCache(pb::gpu::StageCache* cache,jobject input,const std::vector<float>& xyz) { cache_=cache;maskInput_=input;maskCoordinates_=&xyz; }
    pb::gpu::StageKey key(const std::string& id,const std::vector<pb::gpu::KeyPart>& parts) override {
        std::vector<std::string> texts; texts.reserve(parts.size());
        for (const auto& part:parts) std::visit([&](const auto& value) {
            using T=std::decay_t<decltype(value)>;
            if constexpr (std::is_same_v<T,std::string>) texts.push_back(value);
            else if constexpr (std::is_same_v<T,bool>) texts.push_back(value?"true":"false");
            else if constexpr (std::is_same_v<T,int>) texts.push_back(std::to_string(value));
            else {
                constexpr bool single=std::is_same_v<T,float>;
                auto cls=env_->FindClass(single?"java/lang/Float":"java/lang/Double");
                if (!cls) throw Failure("GL_ERROR","Stage key number API unavailable");
                const auto method=env_->GetStaticMethodID(cls,"toString",single?"(F)Ljava/lang/String;":"(D)Ljava/lang/String;");
                if (!method) throw Failure("GL_ERROR","Stage key number formatter unavailable");
                jvalue arg{};if constexpr(single) arg.f=value;else arg.d=value;
                auto text=static_cast<jstring>(env_->CallStaticObjectMethodA(cls,method,&arg));
                env_->DeleteLocalRef(cls);
                if (env_->ExceptionCheck() || !text) throw Failure("GL_ERROR","Stage key number conversion failed");
                try {texts.push_back(keyUtf8(env_,text));}catch(...){env_->DeleteLocalRef(text);throw;}
                env_->DeleteLocalRef(text);
            }
        },part);
        return {id,version_,pb::gpu::stageDigest(texts)};
    }
    std::optional<pb::gpu::Image> lookup(const pb::gpu::StageKey& key) override {
        if (!cache_) throw Failure("GL_ERROR","No native stage cache bound");
        std::lock_guard<std::mutex> lock(contextMutex);
        const auto id=cache_->lookup(key); if (!id) return std::nullopt;
        pool_.retain(id);return pipelineImage(pool_.texture(id));
    }
    bool cache(const pb::gpu::StageKey& key,const pb::gpu::Image& image,int rank) override {
        if (!cache_) throw Failure("GL_ERROR","No native stage cache bound");
        std::lock_guard<std::mutex> lock(contextMutex);
        if (cache_->contains(key)) return false;
        pool_.retain(image.id);
        try {const bool kept=cache_->put(key,image.id,rank);if (!kept) pool_.release(image.id);return kept;}
        catch (...) {pool_.release(image.id);throw;}
    }
    void retain(const pb::gpu::Image& image) override {std::lock_guard<std::mutex> lock(contextMutex);pool_.retain(image.id);}
    bool contains(const pb::gpu::StageKey& key) override {
        if(!cache_) throw Failure("GL_ERROR","No native stage cache bound");
        std::lock_guard<std::mutex> lock(contextMutex);return cache_->contains(key);
    }
    const pb::gpu::MaskData& maskData() override {prepareMask();return *mask_;}
    std::array<int,2> maskShape() override {prepareMask();return {mask_->width,mask_->height};}
    std::vector<uint32_t> readArgb(const pb::gpu::Image& image) override {
        checkpoint();const auto bytes=pixelBytes(image.width,image.height,4);Readback readback;
        readback.read(env_,static_cast<jint>(image.framebuffer),image.width,image.height,GL_UNSIGNED_BYTE,bytes,callback_);
        auto out = pb::gpu::rgbaToArgb(static_cast<const uint8_t*>(readback.data), bytes);
        readback.finishMapping();
        checkpoint();
        return out;
    }
    std::vector<pb::gpu::BlemishCandidate> candidates(const pb::gpu::Image& image,int x,int y) override {
        checkpoint();const auto bytes=pixelBytes(image.width,image.height,16);Readback readback;
        readback.read(env_,static_cast<jint>(image.framebuffer),image.width,image.height,GL_FLOAT,bytes,callback_);
        auto points = pb::gpu::selectBlemishCandidates(static_cast<const float*>(readback.data),
            bytes / sizeof(float), image.width, image.height, x, y, [&] { checkpoint(); });
        readback.finishMapping();
        return points;
    }
    void uploadArgb(const pb::gpu::Image& image,const std::vector<uint32_t>& pixels) override {
        checkpoint();
        if(pixels.size()!=static_cast<size_t>(image.width)*image.height)throw Failure("GL_ERROR","Invalid ARGB upload shape");
        const auto rgba=pb::gpu::argbToPremultipliedRgba(pixels);
        glBindTexture(GL_TEXTURE_2D,image.texture);
        glTexSubImage2D(GL_TEXTURE_2D,0,0,0,image.width,image.height,GL_RGBA,GL_UNSIGNED_BYTE,rgba.data());
        glBindTexture(GL_TEXTURE_2D,0);checkGl("upload native ARGB pixels");checkpoint();
    }
    void prepareMask() override {
        if(mask_)return;
        if(!maskInput_||!maskCoordinates_)throw Failure("GL_ERROR","Missing native mask input");
        mask_=obtainCachedMask(env_,context_,maskInput_,*maskCoordinates_,callback_);
    }
    pb::gpu::Image mask() override {
        prepareMask();const auto image=acquire(mask_->width,mask_->height,pb::gpu::R16F,"skin_mask");
        try{uploadFloats(image.texture,mask_->width,mask_->height,1,mask_->weights);return image;}
        catch(...){release(image);throw;}
    }    pb::gpu::Image protection(const pb::gpu::ProtectionRequest& request,const std::vector<float>& xyz) override {
        NativeStageRuntime child(context_,pool_,programs_,"protect-v2",env_,callback_);
        return pb::gpu::executeProtection(child,request,xyz);
    }
    pb::gpu::Image acquire(int w,int h,pb::gpu::ImageFormat format,const std::string& label) override {
        std::lock_guard<std::mutex> lock(contextMutex);
        return pipelineImage(pool_.acquire(w,h,format,formatBytes(format),label));
    }
    void release(const pb::gpu::Image& image) override {
        std::lock_guard<std::mutex> lock(contextMutex); pool_.release(image.id);
    }
    void pass(const std::string& shader,const pb::gpu::Image& target,const std::vector<pb::gpu::Input>& bindings,const pb::gpu::PassValues& values) override {
        checkpoint();
        GLuint program;
        { std::lock_guard<std::mutex> lock(contextMutex); program=assetProgram(programs_,shader,version_); }
        std::vector<std::string> names; std::vector<int> textures,targets;
        names.reserve(bindings.size()); textures.reserve(bindings.size()); targets.reserve(bindings.size());
        for (const auto& input:bindings) { names.push_back(input.name); textures.push_back(static_cast<int>(input.texture)); targets.push_back(input.target); }
        drawPass(context_,program,target.framebuffer,target.width,target.height,names,textures,targets,
            values.names,values.types,values.counts,values.integers,values.floats);
    }
    uint32_t dataTexture(int w,int h,const std::vector<float>& rgba) override { return makeFloatTexture(w,h,GL_RGBA32F,4,rgba); }
    void deleteData(uint32_t texture) override { glDeleteTextures(1,&texture); }
    std::optional<pb::gpu::DehazePlan> dehaze(const pb::gpu::Image& image,double strength) override {
        if (strength<=.001 || image.width<8 || image.height<8) return std::nullopt;
        const auto bytes=pixelBytes(image.width,image.height,16); Readback readback;
        readback.read(env_,static_cast<jint>(image.framebuffer),image.width,image.height,GL_FLOAT,bytes,callback_);
        auto plan = pb::gpu::planDehaze(static_cast<const float*>(readback.data),
            bytes / sizeof(float), image.width, image.height, strength, [&] { checkpoint(); });
        readback.finishMapping();
        return plan;
    }
    void checkpoint() override { requireCurrent(env_,callback_); }
    void bindSourceBitmap(jobject bitmap) { sourceBitmap_=bitmap; }
    void uploadSource(const pb::gpu::Image& target) override {
        checkpoint();
        if (!sourceBitmap_) throw Failure("GL_ERROR","Source bitmap is not bound");
        uploadBitmapPixels(env_,target.texture,sourceBitmap_);
    }
    void linearFilter(const pb::gpu::Image& image) override {
        glBindTexture(GL_TEXTURE_2D,image.texture);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
        glBindTexture(GL_TEXTURE_2D,0); checkGl("set pipeline linear sampling");
    }
};
}
namespace {
template<class Execute> jlongArray executeStage(JNIEnv* env,jlong poolHandle,jlong programHandle,jlong sourceId,
    jstring versionValue,jobject callback,Execute&& execute,bool sourceRequired=true) {
        auto& context=currentContext();
        auto* pool=withResource(poolHandle,true,[&](Context& owner,uint32_t id) {
            if (&owner!=&context) throw Failure("EGL_INIT","Stage pool belongs to a different context");
            return &poolFor(owner,id);
        });
        auto* programs=withResource(programHandle,true,[&](Context& owner,uint32_t id) {
            if (&owner!=&context) throw Failure("EGL_INIT","Stage programs belong to a different context");
            return &programsFor(owner,id);
        });
        const auto source=sourceRequired?withResource(poolHandle,true,[&](Context&,uint32_t) {
            const auto& texture=pool->texture(sourceId);
            if (!texture.inUse) throw Failure("GL_ERROR","Stage input must be leased");
            return pipelineImage(texture);
        }):pb::gpu::Image{0,0,0,0,0};
        const auto version=utf(env,versionValue);
        NativeStageRuntime runtime(context,*pool,*programs,version,env,callback);
        const auto output=execute(runtime,source);
        try {
            return withResource(poolHandle,true,[&](Context&,uint32_t) {
                return publishTexturePacket(env, *pool, descriptor(pool->texture(output.id)));
            });
        } catch (...) { if (output.id!=source.id) runtime.release(output); throw; }

}
}
namespace {
pb::gpu::Image uploadRenderSource(JNIEnv* env, NativeStageRuntime& runtime, jobject bitmap, const std::string& label) {
    AndroidBitmapInfo info{};
    if (!bitmap || AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888)
        throw Failure("GL_ERROR", "Native source upload requires RGBA_8888 Bitmap");
    const auto cls = env->GetObjectClass(bitmap);
    if (!cls) throw Failure("GL_ERROR", "Bitmap class unavailable");
    const auto alpha = env->GetMethodID(cls, "hasAlpha", "()Z");
    if (!alpha) throw Failure("GL_ERROR", "Bitmap alpha API unavailable");
    const auto premul = env->GetMethodID(cls, "isPremultiplied", "()Z");
    env->DeleteLocalRef(cls);
    if (!premul) throw Failure("GL_ERROR", "Bitmap premultiplication API unavailable");
    const bool hasAlpha = env->CallBooleanMethod(bitmap, alpha) == JNI_TRUE;
    if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Cannot inspect bitmap alpha");
    const bool premultiplied = hasAlpha && env->CallBooleanMethod(bitmap, premul) == JNI_TRUE;
    if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Cannot inspect bitmap premultiplication");
    runtime.bindSourceBitmap(bitmap);
    return pb::gpu::executeSourceUpload(runtime, info.width, info.height, premultiplied, label);
}
}

extern "C" JNIEXPORT jlongArray JNICALL JNI_GPU(runProductionSteps)(JNIEnv* env, jclass,
    jobject callback, jlong cacheHandle, jlong programHandle, jdoubleArray toneValues,
    jint sharpenIndex, jboolean floatSmall, jstring toneVersion, jstring sharpenVersion,
    jobject bitmap, jstring revision, jstring decoder,
    jint decodeWidth, jint decodeHeight, jintArray viewGeometry, jdoubleArray cropValues, jboolean viewportHasAspect,
    jobjectArray lutKeys, jdoubleArray lutAmounts, jintArray lutSizes, jobjectArray warpKeys,
    jintArray warpDimensions, jdoubleArray warpMetadata, jobject assets,
    jobjectArray faceKeys, jobjectArray faceCoordinates, jdoubleArray faceAmounts,
    jobjectArray faceMasks, jobjectArray blemishMasks, jint healVersion, jint wrinkleVersion) {
    return guarded(env, jlongArray{nullptr}, [&]() -> jlongArray {
        const auto tone = doubles(env, toneValues);
        if (sharpenIndex < 0 || static_cast<size_t>(sharpenIndex) >= tone.size())
            throw Failure("GL_ERROR", "Invalid sharpen parameter index");
        auto& context = currentContext();
        auto* cache = withResource(cacheHandle, true, [&](Context& owner, uint32_t id) { return &cacheFor(owner, id); });
        auto* programs = withResource(programHandle, true, [&](Context& owner, uint32_t id) { return &programsFor(owner, id); });
        const auto keys = strings(env, faceKeys, true);
        const auto portrait = doubles(env, faceAmounts);
        constexpr size_t portraitStride = 20;
        const auto faceCount = portrait.size() / portraitStride;
        if (portrait.size() % portraitStride || keys.size() != faceCount * 2 ||
            !faceCoordinates || !faceMasks || !blemishMasks ||
            static_cast<size_t>(env->GetArrayLength(faceCoordinates)) != faceCount ||
            static_cast<size_t>(env->GetArrayLength(faceMasks)) != faceCount ||
            static_cast<size_t>(env->GetArrayLength(blemishMasks)) != faceCount)
            throw Failure("GL_ERROR", "Invalid portrait packet");
        std::vector<int> flags;
        flags.reserve(faceCount);
        for (size_t i = 0; i < faceCount; ++i) {
            const auto* p = portrait.data() + i * portraitStride;
            const auto nonzero = [](double amount) { return amount != 0.0; };
            const auto positive = [](double amount) { return amount > 0.0; };
            const bool skin = (p[8] != 0.0 || p[9] != 0.0) &&
                (p[0] != 0.0 || std::any_of(p + 2, p + 8, nonzero) || std::any_of(p + 10, p + 20, nonzero));
            const bool heal = p[10] > 0.0 || (healVersion == 3 && p[11] > 0.0);
            const bool wrinkle = std::any_of(p + 12, p + 16, positive);
            const bool details = std::any_of(p + 16, p + 20, positive);
            flags.push_back((skin ? 1 : 0) | (heal ? 2 : 0) | (wrinkle ? 4 : 0) | (details ? 8 : 0));
        }
        using pb::gpu::RenderStage;
        const auto view = ints(env, viewGeometry);
        const auto crop = doubles(env, cropValues);
        const auto lutIds = strings(env, lutKeys, true);
        const auto amounts = doubles(env, lutAmounts);
        const auto sizes = ints(env, lutSizes);
        const auto warpIds = strings(env, warpKeys, true);
        const auto warpSize = ints(env, warpDimensions);
        const auto metadata = doubles(env, warpMetadata);
        const bool warp = !warpIds.empty() || !warpSize.empty() || !metadata.empty();
        if (amounts.size() > static_cast<size_t>(std::numeric_limits<int>::max()) || sizes.size() != amounts.size() ||
            lutIds.size() != amounts.size() * 2 || (warp && (warpIds.size() != 2 ||
            warpSize.size() != 4 || metadata.empty() || metadata.size() % 6 || metadata.size() > 48)))
            throw Failure("GL_ERROR", "Invalid LUT or warp packet");
        auto assetClass = env->GetObjectClass(assets);
        const auto obtain = assetClass ? env->GetMethodID(assetClass, "obtain", "(I)J") : nullptr;
        if (assetClass) env->DeleteLocalRef(assetClass);
        if (!obtain) throw Failure("GL_ERROR", "Missing render asset adapter");
        if (view.size() != 7 || crop.size() != 4) throw Failure("GL_ERROR", "Invalid viewport packet");
        const pb::gpu::ViewportRequest viewportRequest{view[0], view[1], view[2], view[3], view[4],
            view[5] != 0, view[6] != 0, crop[0], crop[1], crop[2], crop[3]};
        const bool viewport = viewportHasAspect || viewportRequest.turns || viewportRequest.flipH || viewportRequest.flipV ||
            crop[0] != 0.0 || std::signbit(crop[0]) || crop[1] != 0.0 || std::signbit(crop[1]) ||
            crop[2] != 1.0 || crop[3] != 1.0 || decodeWidth != view[2] || decodeHeight != view[3];
        const auto steps = pb::gpu::renderSteps(flags, static_cast<int>(amounts.size()), warp, viewport,
            tone[sharpenIndex] > 0.01);
        struct RenderLease {
            pb::gpu::TexturePool& pool;
            jlong id = 0;
            void replace(jlong next) {
                std::lock_guard<std::mutex> lock(contextMutex);
                const auto previous = std::exchange(id, next);
                if (previous) pool.release(previous);
            }
            ~RenderLease() {
                try { replace(0); } catch (...) {}
            }
        } execution{cache->pool()};
        std::string upstreamDigest;
        for (size_t rank = 0; rank < steps.size(); ++rank) {
            requireCurrent(env, callback);
            const auto& step = steps[rank];
            const bool isSource = step.stage == RenderStage::Source;
            const bool isViewport = step.stage == RenderStage::Viewport;
            const bool isLut = step.stage == RenderStage::Lut;
            const bool isWarp = step.stage == RenderStage::Warp;
            const bool isSkin = step.stage == RenderStage::Skin;
            const bool isBlemish = step.stage == RenderStage::Blemish;
            const bool isWrinkle = step.stage == RenderStage::Wrinkle;
            const bool isDetails = step.stage == RenderStage::Details;
            const bool isPortrait = isSkin || isBlemish || isWrinkle || isDetails;

            const jlong previous = execution.id;
            std::vector<pb::gpu::KeyPart> parts{upstreamDigest};
            const bool isTone = step.stage == RenderStage::Tone;
            const auto version = isSource ? "source-upload-v1" : isViewport ? "viewport-matrix-v1" :
                isLut ? "style-cube-tex3d-v1" : isWarp ? "warp-ordered-single-tap-v1" :
                isSkin ? "skin-guided-s1b-v2" : isBlemish ? "blemish-s2-v2" :
                isWrinkle ? "forehead-s3-v2" : isDetails ? "details-s4-v2" :
                utf(env, isTone ? toneVersion : sharpenVersion);
            auto& pool = cache->pool();
            const auto face = isPortrait ? static_cast<size_t>(step.inputIndex) : 0;
            const auto* p = isPortrait ? portrait.data() + face * portraitStride : nullptr;
            if (isPortrait) {
                parts.emplace_back(keys[face * 2]);
                if (isSkin) {
                    for (int i = 0; i < 10; ++i) parts.emplace_back(p[i]);
                } else if (isBlemish) {
                    parts.insert(parts.end(), {floatSmall == JNI_TRUE, p[10], p[11], p[8], p[9], healVersion});
                } else if (isWrinkle) {
                    parts.insert(parts.end(), {p[12], p[13], p[14], p[15], p[8], wrinkleVersion});
                } else {
                    parts.insert(parts.end(), {p[16], p[17], p[18], p[19], p[8]});
                }
            } else if (isSource) {
                parts = {keyUtf8(env, revision), decodeWidth, decodeHeight, keyUtf8(env, decoder)};
            } else if (isViewport) {
                const auto& input = pool.texture(previous);
                const auto& v = viewportRequest;
                parts.insert(parts.end(), {v.turns, v.flipH, v.flipV, v.left, v.top, v.right, v.bottom,
                    v.width, v.height, input.width, input.height});
            } else if (isLut) {
                const auto i = step.inputIndex;
                parts.insert(parts.end(), {lutIds[i * 2], lutIds[i * 2 + 1], amounts[i]});
            } else if (isWarp) {
                parts.insert(parts.end(), {warpIds[0], warpIds[1], warpSize[0], warpSize[1], warpSize[2], warpSize[3]});
            } else if (isTone) {
                parts.emplace_back(floatSmall == JNI_TRUE);
                for (size_t i = 0; i < tone.size(); ++i)
                    if (i != static_cast<size_t>(sharpenIndex)) parts.emplace_back(tone[i]);
            } else {
                parts.emplace_back(tone[sharpenIndex]);
            }
            NativeStageRuntime runtime(context, pool, *programs, version, env, callback);
            const std::vector<float> noMask;
            runtime.bindCache(cache, nullptr, noMask);
            const auto key = runtime.key(isSource ? "S0.source" : isViewport ? "S10.viewport" :
                isSkin ? "S1b.skin" : isBlemish ? "S2.blemish" : isWrinkle ? "S3.forehead" : isDetails ? "S4.details" :
                isLut ? "S9.lut" : isWarp ? "S8.warp" : isTone ? "S5.tone" : "S11.usm", parts);
            auto output = runtime.lookup(key);
            if (!output) {
                if (isSource) {
                    output = uploadRenderSource(env, runtime, bitmap, "source");
                } else {
                    const auto input = pipelineImage(pool.texture(previous));
                    if (isPortrait) {
                        const auto i = static_cast<jsize>(face);
                        auto coords = static_cast<jfloatArray>(env->GetObjectArrayElement(faceCoordinates, i));
                        auto xyz = floats(env, coords);
                        env->DeleteLocalRef(coords);
                        auto mask = env->GetObjectArrayElement(isBlemish ? blemishMasks : faceMasks, i);
                        const auto& identity = keys[face * 2];
                        const auto& faceId = keys[face * 2 + 1];
                        const int stageRank = static_cast<int>(rank) * 1000;
                        runtime.bindCache(cache, mask, xyz);
                        if (isSkin) {
                            std::array<double, 10> skin{};
                            std::copy_n(p, skin.size(), skin.begin());
                            output = pb::gpu::executeSkin(runtime, context.skinBounds, input, {xyz, skin, identity, upstreamDigest, faceId, stageRank});
                        } else if (isBlemish) {
                            output = pb::gpu::executeBlemish(runtime, context.blemish, input,
                                {xyz, {p[10], p[11], p[8], p[9]}, identity, upstreamDigest, stageRank, healVersion, floatSmall == JNI_TRUE});
                        } else if (isWrinkle) {
                            output = pb::gpu::executeWrinkle(runtime, input,
                                {xyz, {p[12], p[13], p[14], p[15], p[8]}, identity, upstreamDigest, stageRank, wrinkleVersion});
                        } else {
                            output = pb::gpu::executeDetails(runtime, input,
                                {xyz, p[16], p[17], p[18], p[19], p[8], identity, upstreamDigest, faceId, stageRank});
                        }
                        env->DeleteLocalRef(mask);
                        if (output->id == previous) {
                            upstreamDigest = key.digest;
                            continue;
                        }
                    } else if (isLut || isWarp) {
                        const auto i = step.inputIndex;
                        if (isLut && amounts[i] <= 0) {
                            upstreamDigest = key.digest;
                            continue;
                        }
                        const auto texture = static_cast<uint32_t>(env->CallLongMethod(assets, obtain, i));
                        if (env->ExceptionCheck()) return nullptr;
                        if (isLut) output = pb::gpu::executeLut(runtime, input, texture, sizes[i], amounts[i]);
                        else {
                            std::vector<pb::gpu::WarpRegion> regions;
                            for (size_t j = 0; j < metadata.size(); j += 6) {
                                const auto columns = metadata[j + 4], rows = metadata[j + 5];
                                if (!(columns >= 2 && columns <= 128 && rows >= 2 && rows <= 160))
                                    throw Failure("UNSUPPORTED", "Invalid warp grid dimensions");
                                regions.push_back({metadata[j], metadata[j+1], metadata[j+2], metadata[j+3],
                                    static_cast<int>(columns), static_cast<int>(rows)});
                            }
                            output = pb::gpu::executeWarp(runtime, input, texture, warpSize[0], warpSize[1], regions);
                        }
                    } else if (isViewport) output = pb::gpu::executeViewport(runtime, input, viewportRequest);
                    else if (isTone) output = pb::gpu::executeToneChain(runtime, input, tone, floatSmall == JNI_TRUE);
                    else output = pb::gpu::executeUsm(runtime, input, tone[sharpenIndex]);
                }
                if (output->id == previous) runtime.retain(*output);
                try { runtime.cache(key, *output, static_cast<int>(rank) * 1000); }
                catch (...) { runtime.release(*output); throw; }
            }
            execution.replace(output->id);
            upstreamDigest = key.digest;
        }
        std::lock_guard<std::mutex> lock(contextMutex);
        auto& pool = cache->pool();
        auto packet = publishTexturePacket(env, pool, descriptor(pool.texture(execution.id)));
        execution.id = 0;
        return packet;
    });
}

extern "C" JNIEXPORT jlongArray JNICALL JNI_GPU(executeToneChain)(JNIEnv* env,jclass,jlong poolHandle,jlong programHandle,
    jlong sourceId,jdoubleArray tone,jstring versionValue,jboolean floatSmall,jobject callback) {
    return guarded(env,static_cast<jlongArray>(nullptr),[&] {
        const auto parameters=doubles(env,tone);
        return executeStage(env,poolHandle,programHandle,sourceId,versionValue,callback,[&](auto& runtime,const auto& source) {
            return pb::gpu::executeToneChain(runtime,source,parameters,floatSmall==JNI_TRUE);
        });
    });
}
extern "C" JNIEXPORT jlongArray JNICALL JNI_GPU(executeUsm)(JNIEnv* env,jclass,jlong poolHandle,jlong programHandle,
    jlong sourceId,jdouble sharpen,jstring versionValue,jobject callback) {
    return guarded(env,static_cast<jlongArray>(nullptr),[&] {
        return executeStage(env,poolHandle,programHandle,sourceId,versionValue,callback,[&](auto& runtime,const auto& source) {
            return pb::gpu::executeUsm(runtime,source,sharpen);
        });
    });
}
extern "C" JNIEXPORT jlongArray JNICALL JNI_GPU(executeViewport)(JNIEnv* env,jclass,jlong pool,jlong programs,jlong source,
    jint baseWidth,jint baseHeight,jint width,jint height,jint turns,jboolean flipH,jboolean flipV,jdoubleArray crop,jstring version,jobject callback) {
    return guarded(env,static_cast<jlongArray>(nullptr),[&] {
        const auto bounds=doubles(env,crop);
        if (bounds.size()!=4) throw Failure("GL_ERROR","Invalid viewport crop packet");
        const pb::gpu::ViewportRequest request{baseWidth,baseHeight,width,height,turns,flipH==JNI_TRUE,flipV==JNI_TRUE,bounds[0],bounds[1],bounds[2],bounds[3]};
        return executeStage(env,pool,programs,source,version,callback,[&](auto& runtime,const auto& input) { return pb::gpu::executeViewport(runtime,input,request); });
    });
}
extern "C" JNIEXPORT jlongArray JNICALL JNI_GPU(executeLut)(JNIEnv* env,jclass,jlong pool,jlong programs,jlong source,
    jint table,jint size,jdouble amount,jstring version,jobject callback) {
    return guarded(env,static_cast<jlongArray>(nullptr),[&] {
        return executeStage(env,pool,programs,source,version,callback,[&](auto& runtime,const auto& input) { return pb::gpu::executeLut(runtime,input,static_cast<uint32_t>(table),size,amount); });
    });
}
extern "C" JNIEXPORT jlongArray JNICALL JNI_GPU(executeWarp)(JNIEnv* env,jclass,jlong pool,jlong programs,jlong source,
    jint atlas,jint baseWidth,jint baseHeight,jdoubleArray metadata,jstring version,jobject callback) {
    return guarded(env,static_cast<jlongArray>(nullptr),[&] {
        const auto values=doubles(env,metadata);
        if (values.empty() || values.size()>48 || values.size()%6) throw Failure("UNSUPPORTED","Invalid warp metadata packet");
        std::vector<pb::gpu::WarpRegion> regions; regions.reserve(values.size()/6);
        for (size_t i=0;i<values.size();i+=6) {
            const double columns=values[i+4],rows=values[i+5];
            if (!std::isfinite(columns) || !std::isfinite(rows) || columns<2 || columns>128 || rows<2 || rows>160 ||
                std::floor(columns)!=columns || std::floor(rows)!=rows) throw Failure("UNSUPPORTED","Invalid warp grid dimensions");
            regions.push_back({values[i],values[i+1],values[i+2],values[i+3],static_cast<int>(columns),static_cast<int>(rows)});
        }
        return executeStage(env,pool,programs,source,version,callback,[&](auto& runtime,const auto& input) { return pb::gpu::executeWarp(runtime,input,static_cast<uint32_t>(atlas),baseWidth,baseHeight,regions); });
    });
}

extern "C" JNIEXPORT jdoubleArray JNICALL JNI_GPU(lastBlemishCandidates)(JNIEnv* env,jclass,jlong pool) {
    return guarded(env,static_cast<jdoubleArray>(nullptr),[&]{
        return withResource(pool,true,[&](Context& owner,uint32_t id){
            poolFor(owner,id);const auto& candidates=owner.blemish.lastCandidates;std::vector<jdouble> values;values.reserve(candidates.size()*3);
            for(const auto& c:candidates){values.push_back(c.x);values.push_back(c.y);values.push_back(c.score);}
            auto result=env->NewDoubleArray(static_cast<jsize>(values.size()));if(!result)throw std::bad_alloc();
            if(!values.empty())env->SetDoubleArrayRegion(result,0,static_cast<jsize>(values.size()),values.data());return result;
        });
    });
}
extern "C" JNIEXPORT jlongArray JNICALL JNI_GPU(executeBlemish)(JNIEnv* env,jclass,jlong pool,jlong programs,jlong cacheHandle,jlong source,
    jfloatArray xyzValue,jdoubleArray amountsValue,jstring identity,jstring upstream,jint rank,jint healVersion,jboolean precise,jstring version,jobject maskProvider,jobject callback) {
    return guarded(env,static_cast<jlongArray>(nullptr),[&]{
        const auto amounts=doubles(env,amountsValue);if(amounts.size()!=4)throw Failure("GL_ERROR","Invalid blemish parameter packet");
        pb::gpu::BlemishRequest request{floats(env,xyzValue),{},keyUtf8(env,identity),keyUtf8(env,upstream),rank,healVersion,precise==JNI_TRUE};
        std::copy(amounts.begin(),amounts.end(),request.amounts.begin());
        return executeStage(env,pool,programs,source,version,callback,[&](auto& runtime,const auto& input){
            const auto state=withResource(cacheHandle,true,[&](Context& owner,uint32_t id){
                auto& cache=cacheFor(owner,id);
                if(owner.id!=static_cast<jlong>(static_cast<uint64_t>(pool)>>32)||&cache.pool()!=&poolFor(owner,static_cast<uint32_t>(pool)))
                    throw Failure("GL_ERROR","Blemish cache belongs to a different pool");
                return std::make_pair(&cache,&owner.blemish);
            });
            runtime.bindCache(state.first,maskProvider,request.xyz);return pb::gpu::executeBlemish(runtime,*state.second,input,request);
        });
    });
}
extern "C" JNIEXPORT jlongArray JNICALL JNI_GPU(executeWrinkle)(JNIEnv* env,jclass,jlong pool,jlong programs,jlong cacheHandle,jlong source,
    jfloatArray xyzValue,jdoubleArray amountsValue,jstring identity,jstring upstream,jint rank,jint regionVersion,jstring version,jobject maskProvider,jobject callback) {
    return guarded(env,static_cast<jlongArray>(nullptr),[&] {
        const auto amounts=doubles(env,amountsValue);if(amounts.size()!=5)throw Failure("GL_ERROR","Invalid wrinkle stage parameter packet");
        pb::gpu::WrinkleStageRequest request{floats(env,xyzValue),{},keyUtf8(env,identity),keyUtf8(env,upstream),rank,regionVersion};
        std::copy(amounts.begin(),amounts.end(),request.amounts.begin());
        return executeStage(env,pool,programs,source,version,callback,[&](auto& runtime,const auto& input) {
            auto* cache=withResource(cacheHandle,true,[&](Context& owner,uint32_t id) {
                auto& cache=cacheFor(owner,id);
                if(owner.id!=static_cast<jlong>(static_cast<uint64_t>(pool)>>32)||&cache.pool()!=&poolFor(owner,static_cast<uint32_t>(pool)))
                    throw Failure("GL_ERROR","Wrinkle cache belongs to a different pool");
                return &cache;
            });
            runtime.bindCache(cache,maskProvider,request.xyz);return pb::gpu::executeWrinkle(runtime,input,request);
        });
    });
}
extern "C" JNIEXPORT jlongArray JNICALL JNI_GPU(executeSkin)(JNIEnv* env,jclass,jlong pool,jlong programs,jlong cacheHandle,jlong source,
    jfloatArray xyzValue,jdoubleArray amountsValue,jstring identity,jstring upstream,jstring faceId,jint rank,jstring version,jobject maskProvider,jobject callback) {
    return guarded(env,static_cast<jlongArray>(nullptr),[&] {
        const auto amounts=doubles(env,amountsValue);
        if(amounts.size()!=10) throw Failure("GL_ERROR","Invalid skin parameter packet");
        pb::gpu::SkinRequest request{floats(env,xyzValue),{},keyUtf8(env,identity),keyUtf8(env,upstream),keyUtf8(env,faceId),rank};
        std::copy(amounts.begin(),amounts.end(),request.amounts.begin());
        return executeStage(env,pool,programs,source,version,callback,[&](auto& runtime,const auto& input) {
            const auto state=withResource(cacheHandle,true,[&](Context& owner,uint32_t id) {
                auto& cache=cacheFor(owner,id);
                if(owner.id!=static_cast<jlong>(static_cast<uint64_t>(pool)>>32)||&cache.pool()!=&poolFor(owner,static_cast<uint32_t>(pool)))
                    throw Failure("GL_ERROR","Skin cache belongs to a different pool");
                return std::make_pair(&cache,&owner.skinBounds);
            });
            runtime.bindCache(state.first,maskProvider,request.xyz);return pb::gpu::executeSkin(runtime,*state.second,input,request);
        });
    });
}
extern "C" JNIEXPORT jlongArray JNICALL JNI_GPU(executeDetails)(JNIEnv* env,jclass,jlong pool,jlong programs,jlong cacheHandle,jlong source,
    jfloatArray xyzValue,jdoubleArray amountsValue,jstring identity,jstring upstream,jstring faceId,jint rank,jstring version,jobject maskProvider,jobject callback) {
    return guarded(env,static_cast<jlongArray>(nullptr),[&] {
        const auto amounts=doubles(env,amountsValue);
        if (amounts.size()!=5) throw Failure("GL_ERROR","Invalid details parameter packet");
        const pb::gpu::DetailsRequest request{floats(env,xyzValue),amounts[0],amounts[1],amounts[2],amounts[3],amounts[4],
            keyUtf8(env,identity),keyUtf8(env,upstream),keyUtf8(env,faceId),rank};
        return executeStage(env,pool,programs,source,version,callback,[&](auto& runtime,const auto& input) {
            auto* cache=withResource(cacheHandle,true,[&](Context& owner,uint32_t id) {
                auto& cache=cacheFor(owner,id);
                if (owner.id!=static_cast<jlong>(static_cast<uint64_t>(pool)>>32) || &cache.pool()!=&poolFor(owner,static_cast<uint32_t>(pool)))
                    throw Failure("GL_ERROR","Details cache belongs to a different pool");
                return &cache;
            });
            runtime.bindCache(cache,maskProvider,request.xyz);return pb::gpu::executeDetails(runtime,input,request);
        });
    });
}
extern "C" JNIEXPORT jlongArray JNICALL JNI_GPU(executeSourceUpload)(JNIEnv* env,jclass,jlong pool,jlong programs,
    jobject bitmap,jstring labelValue,jstring version,jobject callback) {
    return guarded(env,static_cast<jlongArray>(nullptr),[&] {
        AndroidBitmapInfo info{};
        if (!bitmap || AndroidBitmap_getInfo(env,bitmap,&info)!=ANDROID_BITMAP_RESULT_SUCCESS || info.format!=ANDROID_BITMAP_FORMAT_RGBA_8888)
            throw Failure("GL_ERROR","Native source upload requires RGBA_8888 Bitmap");
        const auto cls=env->GetObjectClass(bitmap);
        if (!cls) throw Failure("GL_ERROR","Bitmap class unavailable");
        const auto hasAlpha=env->GetMethodID(cls,"hasAlpha","()Z"),isPremultiplied=env->GetMethodID(cls,"isPremultiplied","()Z");
        if (!hasAlpha || !isPremultiplied) throw Failure("GL_ERROR","Bitmap alpha API unavailable");
        const bool alpha=env->CallBooleanMethod(bitmap,hasAlpha)==JNI_TRUE;
        const bool premultiplied=alpha && env->CallBooleanMethod(bitmap,isPremultiplied)==JNI_TRUE;
        env->DeleteLocalRef(cls);
        if (env->ExceptionCheck()) throw Failure("GL_ERROR","Cannot inspect bitmap alpha");
        const auto label=utf(env,labelValue);
        return executeStage(env,pool,programs,0,version,callback,[&](auto& runtime,const auto&) {
            runtime.bindSourceBitmap(bitmap);
            return pb::gpu::executeSourceUpload(runtime,static_cast<int>(info.width),static_cast<int>(info.height),premultiplied,label);
        },false);
    });
}
extern "C" JNIEXPORT jlongArray JNICALL JNI_GPU(executeProtection)(JNIEnv* env,jclass,jlong pool,jlong programs,
    jint roiX,jint roiY,jint width,jint height,jint imageWidth,jint imageHeight,jfloatArray coordinates,jstring version,jobject callback) {
    return guarded(env,static_cast<jlongArray>(nullptr),[&] {
        const auto xyz=floats(env,coordinates);
        const pb::gpu::ProtectionRequest request{roiX,roiY,width,height,imageWidth,imageHeight};
        return executeStage(env,pool,programs,0,version,callback,[&](auto& runtime,const auto&) {
            return pb::gpu::executeProtection(runtime,request,xyz);
        },false);
    });
}

namespace {
pb::gpu::MaskData buildSkinMaskData(JNIEnv* env,jobject bitmap,const std::vector<float>& xyz,jbyteArray classesValue,int classWidth,int classHeight,jlong budget,jobject callback) {
        struct Frame {JNIEnv* env;~Frame(){env->PopLocalFrame(nullptr);}};
        if(env->PushLocalFrame(24)<0)throw std::bad_alloc();Frame frame{env};
        AndroidBitmapInfo info{};
        if (!bitmap || AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
            info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || uint64_t(info.width)*info.height>100000000)
            throw Failure("GL_ERROR", "SKIN_MASK_PIXELS_UNSUPPORTED");
        const auto [w,h] = pb::gpu::skinMaskSize(static_cast<int>(info.width),static_cast<int>(info.height));
        if (budget <= 0 || pb::gpu::skinMaskRequiredBytes(info.width,info.height)>budget)
            throw Failure("RESOURCE_BUDGET", "Skin mask exceeds the working budget");
        requireCurrent(env, callback);

        if (!classesValue || classWidth<=0 || classHeight<=0 || classWidth>512 || classHeight>512 ||
            int64_t(classWidth)*classHeight != env->GetArrayLength(classesValue))
            throw Failure("GL_ERROR", "Invalid skin segmentation packet");
        std::vector<uint8_t> classes(static_cast<size_t>(env->GetArrayLength(classesValue)));
        env->GetByteArrayRegion(classesValue,0,static_cast<jsize>(classes.size()),reinterpret_cast<jbyte*>(classes.data()));
        if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Cannot read skin segmentation");
        auto cls=env->FindClass("android/graphics/Bitmap");
        if (!cls) throw Failure("GL_ERROR", "Bitmap API unavailable");
        const auto scale=env->GetStaticMethodID(cls,"createScaledBitmap","(Landroid/graphics/Bitmap;IIZ)Landroid/graphics/Bitmap;");
        if (!scale) throw Failure("GL_ERROR", "Bitmap scaling API unavailable");
        const auto get=env->GetMethodID(cls,"getPixels","([IIIIIII)V");
        if (!get) throw Failure("GL_ERROR", "Bitmap pixel API unavailable");
        const auto recycle=env->GetMethodID(cls,"recycle","()V");
        if (!recycle) throw Failure("GL_ERROR", "Bitmap recycle API unavailable");
        jobject work=bitmap;
        if (info.width!=static_cast<uint32_t>(w) || info.height!=static_cast<uint32_t>(h)) {
            work=env->CallStaticObjectMethod(cls,scale,bitmap,w,h,JNI_TRUE);
            if (!work || env->ExceptionCheck()) throw Failure("RESOURCE_BUDGET", "Cannot resize skin mask input");
        }
        BitmapRecycle cleanup{env, env->IsSameObject(work, bitmap) ? nullptr : work, recycle};
        std::vector<uint32_t> pixels;
        {
            auto array=env->NewIntArray(w*h);
            if (!array) throw std::bad_alloc();
            env->CallVoidMethod(work,get,array,0,w,0,0,w,h);
            if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Cannot read skin mask pixels");
            pixels.resize(static_cast<size_t>(w)*h);
            env->GetIntArrayRegion(array,0,w*h,reinterpret_cast<jint*>(pixels.data()));
            if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Cannot copy skin mask pixels");
            env->DeleteLocalRef(array);
        }
        return {w,h,pb::gpu::buildSkinMask(pixels,w,h,xyz,classes,classWidth,classHeight,[&] { requireCurrent(env,callback); })};

}
void maskLimit(JNIEnv* env,const char* message){
    if(env->ExceptionCheck())return;
    auto cls=env->FindClass("com/photobridge/engine/color/PortraitSkinRangeLimit");
    if(!cls)return;const auto ctor=env->GetMethodID(cls,"<init>","(Ljava/lang/String;Ljava/lang/String;)V");
    if (!ctor) return;
    auto code = env->NewStringUTF("PORTRAIT_SKIN_MASK_BUDGET");
    if (!code) return;
    auto text = env->NewStringUTF(message);
    if (!text) return;
    auto error = env->NewObject(cls, ctor, code, text);
    if (error) env->Throw(static_cast<jthrowable>(error));
}
void validateMaskBitmap(JNIEnv* env,jobject bitmap){
    auto unsupported=[&]{if(env->ExceptionCheck())throw Failure("GL_ERROR","Bitmap mask inspection failed");auto cls=env->FindClass("java/lang/IllegalArgumentException");if(cls)env->ThrowNew(cls,"SKIN_MASK_PIXELS_UNSUPPORTED");throw Failure("GL_ERROR","SKIN_MASK_PIXELS_UNSUPPORTED");};
    AndroidBitmapInfo info{};
    if(!bitmap||AndroidBitmap_getInfo(env,bitmap,&info)!=ANDROID_BITMAP_RESULT_SUCCESS||info.format!=ANDROID_BITMAP_FORMAT_RGBA_8888||
        info.width<32||info.height<32||info.width>32768||info.height>32768||uint64_t(info.width)*info.height>100000000)unsupported();
    if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Bitmap mask inspection failed");
    auto cls = env->GetObjectClass(bitmap);
    if (!cls) throw Failure("GL_ERROR", "Bitmap class unavailable");
    const auto recycled = env->GetMethodID(cls, "isRecycled", "()Z");
    if (!recycled) throw Failure("GL_ERROR", "Bitmap recycle status unavailable");
    const auto color = env->GetMethodID(cls, "getColorSpace", "()Landroid/graphics/ColorSpace;");
    if (!color) throw Failure("GL_ERROR", "Bitmap color space unavailable");
    const bool isRecycled = env->CallBooleanMethod(bitmap, recycled);
    if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Bitmap recycle status check failed");
    if (isRecycled) unsupported();
    auto space = env->CallObjectMethod(bitmap, color);
    if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Bitmap color space lookup failed");
    if (!space) unsupported();
    auto spaceClass = env->GetObjectClass(space);
    if (!spaceClass) throw Failure("GL_ERROR", "Color space class unavailable");
    const auto srgb = env->GetMethodID(spaceClass, "isSrgb", "()Z");
    if (!srgb) throw Failure("GL_ERROR", "Bitmap color space validation unavailable");
    const bool isSrgb = env->CallBooleanMethod(space, srgb);
    if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Bitmap color space validation failed");
    if (!isSrgb) unsupported();
}
std::shared_ptr<const pb::gpu::MaskData> obtainCachedMask(JNIEnv* env,Context& owner,jobject input,const std::vector<float>& xyz,jobject callback){
    if(!input)throw Failure("GL_ERROR","Missing native mask input");
    if(env->PushLocalFrame(32)<0)throw std::bad_alloc();
    struct Frame{JNIEnv* env;~Frame(){env->PopLocalFrame(nullptr);}} frame{env};
    try{
        auto cls=env->GetObjectClass(input);
        auto field=[&](const char* name,const char* type){const auto id=env->GetFieldID(cls,name,type);if(!id)throw Failure("GL_ERROR","Invalid native mask input fields");return id;};
        const auto token=env->GetLongField(input,field("token","J")),budget=env->GetLongField(input,field("cacheBytes","J"));
        if(token<=0||budget<0)throw Failure("GL_ERROR","Invalid native mask cache request");
        auto identity=static_cast<jstring>(env->GetObjectField(input,field("identity","Ljava/lang/String;")));
        const auto key=keyUtf8(env,identity);
        auto& cache=owner.maskCaches[token];if(!cache)cache=std::make_unique<pb::gpu::MaskCache>(static_cast<uint64_t>(budget));
        return cache->get(key,[&]{
            auto provider=env->GetObjectField(input,field("testProvider","Lkotlin/jvm/functions/Function0;"));
            if(provider){
                auto providerClass=env->GetObjectClass(provider);const auto invoke=env->GetMethodID(providerClass,"invoke","()Ljava/lang/Object;");
                if(!invoke)throw Failure("GL_ERROR","Invalid test mask provider");
                auto record=env->CallObjectMethod(provider,invoke);if(env->ExceptionCheck()||!record)throw Failure("GL_ERROR","Cannot obtain test mask");
                auto recordClass = env->GetObjectClass(record);
                if (!recordClass) throw Failure("GL_ERROR", "Invalid test mask record");
                const auto width = env->GetMethodID(recordClass, "getWidth", "()I");
                if (!width) throw Failure("GL_ERROR", "Test mask width unavailable");
                const auto height = env->GetMethodID(recordClass, "getHeight", "()I");
                if (!height) throw Failure("GL_ERROR", "Test mask height unavailable");
                const auto values = env->GetMethodID(recordClass, "getWeights", "()[F");
                if (!values) throw Failure("GL_ERROR", "Test mask weights unavailable");
                const int w = env->CallIntMethod(record, width);
                if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Cannot read test mask width");
                const int h = env->CallIntMethod(record, height);
                if (env->ExceptionCheck()) throw Failure("GL_ERROR", "Cannot read test mask height");
                auto array=static_cast<jfloatArray>(env->CallObjectMethod(record,values));
                if(env->ExceptionCheck())throw Failure("GL_ERROR","Cannot inspect test mask record");
                return pb::gpu::MaskData{w,h,floats(env,array)};
            }
            auto bitmap=env->GetObjectField(input,field("bitmap","Landroid/graphics/Bitmap;"));validateMaskBitmap(env,bitmap);
            auto classes=static_cast<jbyteArray>(env->GetObjectField(input,field("classes","[B")));
            const int w=env->GetIntField(input,field("classWidth","I")),h=env->GetIntField(input,field("classHeight","I"));
            const auto working=env->GetLongField(input,field("workingBytes","J"));
            return buildSkinMaskData(env,bitmap,xyz,classes,w,h,working,callback);
        });
    }catch(const Failure& error){if(std::string(error.code)=="RESOURCE_BUDGET")maskLimit(env,error.what());throw;}
    catch(const pb::gpu::ResourceError& error){if(std::string(error.code)=="RESOURCE_BUDGET")maskLimit(env,error.what());throw;}
    catch(const std::bad_alloc&){maskLimit(env,"Skin mask allocation failed");throw;}
}
jobject publishMask(JNIEnv* env,const pb::gpu::MaskData& data){
    auto values=env->NewFloatArray(static_cast<jsize>(data.weights.size()));if(!values)throw std::bad_alloc();
    env->SetFloatArrayRegion(values,0,static_cast<jsize>(data.weights.size()),data.weights.data());
    if(env->ExceptionCheck())throw Failure("RESOURCE_BUDGET","Cannot publish skin mask");
    auto cls=env->FindClass("com/photobridge/engine/color/PortraitSkinMaskWeights");
    if(!cls)throw Failure("GL_ERROR","Skin mask result API unavailable");
    const auto ctor=env->GetMethodID(cls,"<init>","(II[F)V");if(!ctor)throw Failure("GL_ERROR","Skin mask result constructor unavailable");
    return env->NewObject(cls,ctor,data.width,data.height,values);
}
}

extern "C" JNIEXPORT jobject JNICALL JNI_GPU(buildSkinMask)(JNIEnv* env,jclass,jobject bitmap,jfloatArray xyz,jbyteArray classes,jint w,jint h,jlong budget,jobject callback){
    return guarded(env,jobject{nullptr},[&]{return publishMask(env,buildSkinMaskData(env,bitmap,floats(env,xyz),classes,w,h,budget,callback));});
}
extern "C" JNIEXPORT jobject JNICALL JNI_GPU(cachedMaskWeights)(JNIEnv* env,jclass,jobject input,jfloatArray xyz,jobject callback){
    return guarded(env,jobject{nullptr},[&]{auto& owner=currentContext();const auto data=obtainCachedMask(env,owner,input,floats(env,xyz),callback);return publishMask(env,*data);});
}

extern "C" JNIEXPORT jlong JNICALL JNI_GPU(createWorker)(JNIEnv* env, jclass) {
    return guarded(env, jlong{0}, [&] {
        jlong id;
        {
            std::lock_guard<std::mutex> lock(workerMutex);
            if (nextWorker == std::numeric_limits<jlong>::max()) throw Failure("RESOURCE_BUDGET", "GPU worker identifier space exhausted");
            id = nextWorker++;
        }
        auto lane = pb::gpu::JavaWorker::create(env, [id] {
            closeOwnerContexts();
            std::lock_guard<std::mutex> lock(workerMutex);
            workers.erase(id);
        });
        std::lock_guard<std::mutex> lock(workerMutex);
        workers.emplace(id, std::move(lane));
        return id;
    });
}
extern "C" JNIEXPORT jboolean JNICALL JNI_GPU(postFuture)(JNIEnv* env, jclass, jlong id, jobject future) {
    return guarded(env, jboolean{JNI_FALSE}, [&] {
        auto lane = workerFor(id);
        return static_cast<jboolean>(lane && lane->post(env, future));
    });
}
extern "C" JNIEXPORT jboolean JNICALL JNI_GPU(workerIsCurrent)(JNIEnv* env, jclass, jlong id) {
    return guarded(env, jboolean{JNI_FALSE}, [&] {
        auto lane = workerFor(id);
        return static_cast<jboolean>(lane && lane->isCurrent());
    });
}
extern "C" JNIEXPORT jboolean JNICALL JNI_GPU(closeWorker)(JNIEnv* env, jclass, jlong id, jlong timeout) {
    return guarded(env, jboolean{JNI_FALSE}, [&] {
        if (timeout < 0 || timeout > 30000) throw Failure("EGL_INIT", "Invalid GPU shutdown timeout");
        auto lane = workerFor(id);
        if (!lane) return jboolean{JNI_TRUE};
        const auto duration = std::chrono::milliseconds(timeout);
        if (lane->close(duration) || lane->isCurrent()) return static_cast<jboolean>(!lane->isCurrent());
        return static_cast<jboolean>(lane->close(duration, false));
    });
}
