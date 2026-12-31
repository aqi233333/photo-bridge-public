#include "pb_frame_source.h"

namespace pbstitch::detail {

ArgbImage MemoryFrameSource::region(size_t index, const FrameRect& rect) const {
    const auto& frame = frames_.at(index);
    if (rect.x < 0 || rect.y < 0 || rect.width < 0 || rect.height < 0 ||
        rect.x > frame.width - rect.width || rect.y > frame.height - rect.height) {
        throw std::runtime_error(kErrGeometryInvalid);
    }
    if (frame.argb.size() != size_t(frame.width) * frame.height) throw std::runtime_error(kErrFrameInvalid);
    ArgbImage out{rect.width, rect.height, {}};
    out.argb.resize(size_t(rect.width) * rect.height);
    for (int y = 0; y < rect.height; ++y) {
        std::copy_n(frame.argb.data() + size_t(y + rect.y) * frame.width + rect.x, rect.width,
                    out.argb.data() + size_t(y) * rect.width);
    }
    return out;
}

FrameRect sourceTileBounds(const Affine& inverse, const FrameRect& tile, const FrameRect& source, int halo) {
    double minX = source.width, minY = source.height, maxX = 0, maxY = 0;
    for (int x : {tile.x, tile.x + tile.width}) {
        for (int y : {tile.y, tile.y + tile.height}) {
            Pt q;
            inverse.map(x, y, &q.x, &q.y);
            minX = std::min(minX, q.x); minY = std::min(minY, q.y);
            maxX = std::max(maxX, q.x); maxY = std::max(maxY, q.y);
        }
    }
    const int left = int(clampd(std::floor(minX) - halo, 0, source.width));
    const int top = int(clampd(std::floor(minY) - halo, 0, source.height));
    const int right = int(clampd(std::ceil(maxX) + halo, 0, source.width));
    const int bottom = int(clampd(std::ceil(maxY) + halo, 0, source.height));
    return {left, top, std::max(0, right - left), std::max(0, bottom - top)};
}

}
