#pragma once
#include "jpge.h"
#include <cstdio>

// Public domain jpge by Richard Geldreich, github.com/richgel999/jpeg-compressor.
class PhotoJpeg final : private jpge::output_stream {
    FILE* file_;
    jpge::jpeg_encoder encoder_;
    bool put_buf(const void* data, int len) override {
        return std::fwrite(data, 1, len, file_) == static_cast<size_t>(len);
    }
public:
    bool start(FILE* file, int w, int h) {
        file_ = file;
        jpge::params params;
        params.m_quality = 97;
        params.m_subsampling = jpge::H1V1;
        params.m_use_std_tables = true;
        return file && w > 0 && h > 0 && w <= 65535 && h <= 65535 &&
               encoder_.init(this, w, h, 3, params);
    }
    bool row(const unsigned char* data) { return encoder_.process_scanline(data); }
    bool finish() { return encoder_.process_scanline(nullptr) && std::fflush(file_) == 0; }
};
