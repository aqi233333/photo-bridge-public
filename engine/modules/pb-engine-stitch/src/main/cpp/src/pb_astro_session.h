#pragma once

#include "pb_astro.h"

#include <atomic>

namespace pbstitch::detail {

class AstroSession final : public FrameSource {
public:
    static constexpr size_t kTransferPixels = 32 * 1024;
    using PixelReader = std::function<void(size_t offset, size_t count, uint32_t* output)>;

    AstroSession(const std::string& cachePath, StitchConfig settings, uint64_t byteBudget,
                 bool gpu, int64_t minimumGpuPixels, bool requireGpu = false);
    ~AstroSession() override;
    AstroSession(const AstroSession&) = delete;
    AstroSession& operator=(const AstroSession&) = delete;

    void append(int width, int height, const PixelReader& read);
    size_t count() const override { return frames_.size(); }
    FrameRect dimensions(size_t index) const override { return frames_.at(index).size; }
    std::shared_ptr<const ArgbImage> full(size_t index) const override;
    ArgbImage region(size_t index, const FrameRect& rect) const override;

    const StitchConfig config;
    const bool useGpu;
    const int64_t minGpuPixels;
    const bool requireGpu;
    std::atomic_flag busy = ATOMIC_FLAG_INIT;
    std::atomic<bool> closed{false};

private:
    struct Entry {
        FrameRect size;
        uint64_t offset;
    };

    int fd_ = -1;
    uint64_t length_ = 0;
    const uint64_t budget_;
    std::vector<Entry> frames_;
};

}
