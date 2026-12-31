#pragma once

#include "pb_common.h"

#include <memory>

namespace pbstitch::detail {

struct FrameRect {
    int x = 0, y = 0, width = 0, height = 0;
};

class FrameRegionSource {
public:
    virtual ~FrameRegionSource() = default;
    virtual size_t count() const = 0;
    virtual FrameRect dimensions(size_t index) const = 0;
    virtual ArgbImage region(size_t index, const FrameRect& rect) const = 0;
};

class FrameSource : public FrameRegionSource {
public:
    virtual std::shared_ptr<const ArgbImage> full(size_t index) const = 0;
};

class MemoryFrameSource final : public FrameSource {
public:
    explicit MemoryFrameSource(const std::vector<ArgbImage>& frames) : frames_(frames) {}
    size_t count() const override { return frames_.size(); }
    FrameRect dimensions(size_t index) const override {
        return {0, 0, frames_[index].width, frames_[index].height};
    }
    std::shared_ptr<const ArgbImage> full(size_t index) const override {
        return std::shared_ptr<const ArgbImage>(std::shared_ptr<const ArgbImage>{}, &frames_[index]);
    }
    ArgbImage region(size_t index, const FrameRect& rect) const override;

private:
    const std::vector<ArgbImage>& frames_;
};

FrameRect sourceTileBounds(const Affine& inverse, const FrameRect& tile, const FrameRect& source, int halo = 1);

StitchPlan planRegions(const FrameSource& frames, const StitchConfig& config,
                       const ProgressFn& progress, const CancelFn& cancel);

}
