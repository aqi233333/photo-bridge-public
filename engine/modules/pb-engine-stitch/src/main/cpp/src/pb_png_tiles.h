#pragma once

#include "pb_gpu_composite.h"

#include <string>

namespace pbstitch::detail {

class PngTileWriter {
public:
    PngTileWriter(std::string path, int width, int height);
    ~PngTileWriter();
    PngTileWriter(const PngTileWriter&) = delete;
    PngTileWriter& operator=(const PngTileWriter&) = delete;

    void write(const GpuTile& tile, const CancelFn& cancel);
    void finish(const ProgressFn& progress, const CancelFn& cancel);

private:
    std::string path_;
    int width_, height_;
    int x_ = 0, y_ = 0, bandHeight_ = 0;
    int scratch_ = -1;
};

}
