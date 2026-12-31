#pragma once


#ifdef __ANDROID__
#include <android/log.h>

#define PB_LOGI(tag, fmt, ...) __android_log_print(ANDROID_LOG_INFO, (tag), fmt, ##__VA_ARGS__)
#define PB_LOGW(tag, fmt, ...) __android_log_print(ANDROID_LOG_WARN, (tag), fmt, ##__VA_ARGS__)
#define PB_LOGE(tag, fmt, ...) __android_log_print(ANDROID_LOG_ERROR, (tag), fmt, ##__VA_ARGS__)
#ifndef NDEBUG
#define PB_LOGD(tag, fmt, ...) __android_log_print(ANDROID_LOG_DEBUG, (tag), fmt, ##__VA_ARGS__)
#else
#define PB_LOGD(tag, fmt, ...) ((void)0)
#endif

#else
#include <cstdio>

#define PB_LOGD(tag, fmt, ...) ((void)0)
#define PB_LOGI(tag, fmt, ...) ((void)0)
#define PB_LOGW(tag, fmt, ...) ((void)std::fprintf(stderr, "[%s] " fmt "\n", (tag), ##__VA_ARGS__))
#define PB_LOGE(tag, fmt, ...) ((void)std::fprintf(stderr, "[%s] " fmt "\n", (tag), ##__VA_ARGS__))
#endif
