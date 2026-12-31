#pragma once
#include <jni.h>
#include "gpu_worker.h"
#include <memory>

namespace pb::gpu {

class JavaWorker {
public:
    static std::shared_ptr<JavaWorker> create(JNIEnv* env, std::function<void()> finish);
    bool post(JNIEnv* env, jobject future);
    bool close(std::chrono::milliseconds timeout, bool drain = true);
    bool isCurrent() const;
private:
    struct Binding;
    std::shared_ptr<Binding> binding_;
    std::unique_ptr<Worker> worker_;
};

}
