#pragma once

#include <jni.h>

jobject renderCpuViewport(JNIEnv* env, jobject source, jintArray geometry, jdoubleArray bounds,
                         jboolean hasAspect, jobject progress, jmethodID current);
