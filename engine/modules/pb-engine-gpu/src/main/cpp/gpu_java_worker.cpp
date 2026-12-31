#include "gpu_java_worker.h"
#include "gpu_resources.h"
#include <pthread.h>
#include <string>

namespace pb::gpu {
namespace {
class Env {
public:
    explicit Env(JavaVM* vm) : vm_(vm) {
        const auto status = vm_->GetEnv(reinterpret_cast<void**>(&value), JNI_VERSION_1_6);
        if (status == JNI_EDETACHED) {
            if (vm_->AttachCurrentThreadAsDaemon(&value, nullptr) != JNI_OK) throw ResourceError("EGL_INIT", "Cannot attach native GPU thread to VM");
            attached_ = true;
        } else if (status != JNI_OK) throw ResourceError("EGL_INIT", "Cannot obtain GPU thread JNI environment");
    }
    ~Env() { if (attached_) vm_->DetachCurrentThread(); }
    JNIEnv* value = nullptr;
private:
    JavaVM* vm_;
    bool attached_ = false;
};
}

struct JavaWorker::Binding {
    JavaVM* vm = nullptr;
    jclass threadClass = nullptr;
    jmethodID run = nullptr, cancel = nullptr, fail = nullptr, clearInterrupt = nullptr;
    bool attached = false;
    ~Binding() {
        if (threadClass && vm) { try { Env env(vm); release(env.value); } catch (...) {} }
    }
    void initialize(JNIEnv* env) {
        if (env->GetJavaVM(&vm) != JNI_OK) throw ResourceError("EGL_INIT", "GPU worker VM unavailable");
        auto cls = env->FindClass("java/util/concurrent/FutureTask");
        if (!cls) throw ResourceError("EGL_INIT", "FutureTask unavailable");
        run = env->GetMethodID(cls, "run", "()V");
        cancel = env->GetMethodID(cls, "cancel", "(Z)Z");
        fail = env->GetMethodID(cls, "setException", "(Ljava/lang/Throwable;)V");
        env->DeleteLocalRef(cls);
        auto thread = env->FindClass("java/lang/Thread");
        if (!thread) throw ResourceError("EGL_INIT", "Thread API unavailable");
        threadClass = static_cast<jclass>(env->NewGlobalRef(thread));
        env->DeleteLocalRef(thread);
        if (!threadClass) throw std::bad_alloc();
        clearInterrupt = env->GetStaticMethodID(threadClass, "interrupted", "()Z");
        if (!run || !cancel || !fail || !clearInterrupt || env->ExceptionCheck()) throw ResourceError("EGL_INIT", "Native GPU task methods unavailable");
    }
    void start() {
        JNIEnv* env = nullptr;
        const auto status = vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
        if (status == JNI_EDETACHED) {
            char name[] = "photobridge-gpu-ndk";
            JavaVMAttachArgs args{JNI_VERSION_1_6, name, nullptr};
            if (vm->AttachCurrentThreadAsDaemon(&env, &args) != JNI_OK) throw ResourceError("EGL_INIT", "Cannot attach GPU execution lane");
            attached = true;
        } else if (status != JNI_OK) throw ResourceError("EGL_INIT", "GPU lane JNI environment unavailable");
        pthread_setname_np(pthread_self(), "photobridge-gpu-ndk");
    }
    void release(JNIEnv* env) {
        if (threadClass) { env->DeleteGlobalRef(threadClass); threadClass = nullptr; }
    }
    void finish() {
        JNIEnv* env = nullptr;
        if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK) release(env);
        if (attached) { vm->DetachCurrentThread(); attached = false; }
    }
};

namespace {
template<class B> struct Task {
    std::shared_ptr<B> binding;
    jobject future = nullptr;
    Task(JNIEnv* env, std::shared_ptr<B> binding, jobject value) : binding(std::move(binding)) {
        if (!value) throw ResourceError("EGL_INIT", "Missing GPU future");
        future = env->NewGlobalRef(value);
        if (!future) throw std::bad_alloc();
    }
    ~Task() { if (future) { try { Env env(binding->vm); env.value->DeleteGlobalRef(future); } catch (...) {} } }
    void cancelTask() {
        Env env(binding->vm);
        if (env.value->ExceptionCheck()) return;
        env.value->CallBooleanMethod(future, binding->cancel, JNI_TRUE);
        if (env.value->ExceptionCheck()) env.value->ExceptionClear();
    }
    void pendingFailure(JNIEnv* env) {
        auto error = env->ExceptionOccurred();
        if (!error) return;
        env->ExceptionClear();
        env->CallVoidMethod(future, binding->fail, error);
        env->DeleteLocalRef(error);
        if (env->ExceptionCheck()) {
            env->ExceptionClear(); env->CallBooleanMethod(future, binding->cancel, JNI_TRUE);
            if (env->ExceptionCheck()) env->ExceptionClear();
        }
    }
    void invoke() {
        Env env(binding->vm);
        env.value->CallStaticBooleanMethod(binding->threadClass, binding->clearInterrupt);
        if (env.value->ExceptionCheck()) { pendingFailure(env.value); return; }
        env.value->CallVoidMethod(future, binding->run);
        if (env.value->ExceptionCheck()) pendingFailure(env.value);
    }
    void failed(std::exception_ptr error) {
        Env env(binding->vm);
        if (!env.value->ExceptionCheck()) {
            std::string message = "Native GPU task failed";
            try { if (error) std::rethrow_exception(error); }
            catch (const std::exception& failure) { message = failure.what(); }
            catch (...) {}
            auto cls = env.value->FindClass("java/lang/IllegalStateException");
            if (cls) { env.value->ThrowNew(cls, message.c_str()); env.value->DeleteLocalRef(cls); }
        }
        pendingFailure(env.value);
    }
};
}

std::shared_ptr<JavaWorker> JavaWorker::create(JNIEnv* env, std::function<void()> finish) {
    auto lane = std::shared_ptr<JavaWorker>(new JavaWorker());
    lane->binding_ = std::make_shared<Binding>();
    lane->binding_->initialize(env);
    auto binding = lane->binding_;
    lane->worker_ = std::make_unique<Worker>([binding] { binding->start(); }, [binding, finish = std::move(finish)] {
        try { if (finish) finish(); } catch (...) { binding->finish(); throw; }
        binding->finish();
    });
    return lane;
}
bool JavaWorker::post(JNIEnv* env, jobject future) {
    auto task = std::make_shared<Task<Binding>>(env, binding_, future);
    const bool accepted = worker_->post({[task] { task->invoke(); }, [task] { task->cancelTask(); }, [task](std::exception_ptr failure) { task->failed(failure); }});
    if (!accepted) task->cancelTask();
    return accepted;
}
bool JavaWorker::close(std::chrono::milliseconds timeout, bool drain) { return worker_->close(timeout, drain); }
bool JavaWorker::isCurrent() const { return worker_->isCurrent(); }

}
