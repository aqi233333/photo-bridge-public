#include "pb_astro_session.h"

#include <cerrno>
#include <fcntl.h>
#include <unistd.h>

namespace pbstitch::detail {
namespace {

void readAt(int fd, uint64_t offset, void* target, size_t bytes) {
    auto* out = static_cast<unsigned char*>(target);
    while (bytes) {
        const ssize_t got = pread(fd, out, bytes, off_t(offset));
        if (got < 0 && errno == EINTR) continue;
        if (got <= 0) throw std::runtime_error(kErrScratchIo);
        out += got;
        offset += got;
        bytes -= got;
    }
}

void writeAt(int fd, uint64_t offset, const void* source, size_t bytes) {
    const auto* in = static_cast<const unsigned char*>(source);
    while (bytes) {
        const ssize_t got = pwrite(fd, in, bytes, off_t(offset));
        if (got < 0 && errno == EINTR) continue;
        if (got <= 0) throw std::runtime_error(kErrScratchIo);
        in += got;
        offset += got;
        bytes -= got;
    }
}

}

AstroSession::AstroSession(const std::string& cachePath, StitchConfig settings, uint64_t byteBudget,
                           bool gpu, int64_t minimumGpuPixels, bool gpuRequired)
    : config(settings), useGpu(gpu), minGpuPixels(minimumGpuPixels), requireGpu(gpuRequired), budget_(byteBudget) {
    if (cachePath.empty() || budget_ == 0 || budget_ > uint64_t(std::numeric_limits<off_t>::max())) {
        throw std::runtime_error(kErrScratchIo);
    }
    frames_.reserve(config.maxFrames);
    std::string path = cachePath + "/pbstitch-astro-XXXXXX";
    fd_ = mkstemp(path.data());
    if (fd_ < 0) throw std::runtime_error(kErrScratchIo);
    if (unlink(path.c_str()) != 0 || fcntl(fd_, F_SETFD, FD_CLOEXEC) == -1) {
        close(fd_);
        fd_ = -1;
        throw std::runtime_error(kErrScratchIo);
    }
}

AstroSession::~AstroSession() {
    if (fd_ >= 0) close(fd_);
}

void AstroSession::append(int width, int height, const PixelReader& read) {
    if (frames_.size() >= size_t(config.maxFrames)) throw std::runtime_error(kErrTooManyFrames);
    if (width <= 0 || height <= 0) throw std::runtime_error(kErrFrameInvalid);
    const uint64_t pixels = uint64_t(width) * height;
    if (pixels > budget_ / sizeof(uint32_t) || pixels * sizeof(uint32_t) > budget_ - length_) {
        throw std::runtime_error(kErrBudgetExceeded);
    }
    constexpr size_t chunk = kTransferPixels;
    std::vector<uint32_t> buffer(std::min<uint64_t>(pixels, chunk));
    try {
        for (size_t at = 0; at < pixels; at += chunk) {
            if (closed) throw std::runtime_error(kErrCancelled);
            const size_t count = std::min<uint64_t>(pixels - at, chunk);
            read(at, count, buffer.data());
            writeAt(fd_, length_ + at * sizeof(uint32_t), buffer.data(), count * sizeof(uint32_t));
        }
        frames_.push_back({{0, 0, width, height}, length_});
        length_ += pixels * sizeof(uint32_t);
    } catch (...) {
        ftruncate(fd_, off_t(length_));
        throw;
    }
}

std::shared_ptr<const ArgbImage> AstroSession::full(size_t index) const {
    return std::make_shared<ArgbImage>(region(index, dimensions(index)));
}

ArgbImage AstroSession::region(size_t index, const FrameRect& rect) const {
    const auto& entry = frames_.at(index);
    if (rect.x < 0 || rect.y < 0 || rect.width < 0 || rect.height < 0 ||
        rect.x > entry.size.width - rect.width || rect.y > entry.size.height - rect.height) {
        throw std::runtime_error(kErrGeometryInvalid);
    }
    ArgbImage result{rect.width, rect.height, {}};
    result.argb.resize(size_t(rect.width) * rect.height);
    if (rect.width == 0 || rect.height == 0) return result;
    if (rect.width == entry.size.width && rect.x == 0) {
        constexpr size_t chunk = 256 * 1024;
        const uint64_t offset = entry.offset + uint64_t(rect.y) * rect.width * sizeof(uint32_t);
        for (size_t at = 0; at < result.argb.size(); at += chunk) {
            if (closed) throw std::runtime_error(kErrCancelled);
            const size_t count = std::min(chunk, result.argb.size() - at);
            readAt(fd_, offset + at * sizeof(uint32_t), result.argb.data() + at, count * sizeof(uint32_t));
        }
    } else {
        for (int y = 0; y < rect.height; ++y) {
            if (closed) throw std::runtime_error(kErrCancelled);
            const uint64_t at = uint64_t(y + rect.y) * entry.size.width + rect.x;
            readAt(fd_, entry.offset + at * sizeof(uint32_t), result.argb.data() + size_t(y) * rect.width,
                   size_t(rect.width) * sizeof(uint32_t));
        }
    }
    return result;
}

}
