#include "photo_jpeg.h"
#include "pb_png_tiles.h"

#include <algorithm>
#include <array>
#include <cerrno>
#include <cstdio>
#include <fcntl.h>
#include <limits>
#include <sys/statvfs.h>
#include <unistd.h>
#include <vector>
#include <zlib.h>

namespace pbstitch::detail {
namespace {

[[noreturn]] void outputError() { throw std::runtime_error("STITCH_OUTPUT_IO_FAILED"); }

void requireCurrent(const CancelFn& cancel) {
    if (cancel && cancel()) throw std::runtime_error(kErrCancelled);
}

void at(int fd, void* buffer, size_t bytes, off_t offset, bool write) {
    auto* data = static_cast<uint8_t*>(buffer);
    while (bytes != 0) {
        const ssize_t count = write ? pwrite(fd, data, bytes, offset) : pread(fd, data, bytes, offset);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) outputError();
        bytes -= size_t(count);
        data += count;
        offset += count;
    }
}

void writeBytes(FILE* file, const void* data, size_t size) {
    if (size && fwrite(data, 1, size, file) != size) outputError();
}

std::array<uint8_t, 4> network(uint32_t value) {
    return {uint8_t(value >> 24), uint8_t(value >> 16), uint8_t(value >> 8), uint8_t(value)};
}

void chunk(FILE* file, const char* type, const uint8_t* data, size_t size) {
    const auto length = network(uint32_t(size));
    writeBytes(file, length.data(), length.size());
    writeBytes(file, type, 4);
    writeBytes(file, data, size);
    auto crc = crc32(0, reinterpret_cast<const Bytef*>(type), 4);
    if (size) crc = crc32(crc, data, uInt(size));
    const auto checksum = network(uint32_t(crc));
    writeBytes(file, checksum.data(), checksum.size());
}

class EncodedFile {
public:
    explicit EncodedFile(const std::string& path) : temporary_(path + ".writing-XXXXXX") {
        const int fd = mkstemp(temporary_.data());
        if (fd < 0) outputError();
        stream = fdopen(fd, "wb");
        if (!stream) {
            close(fd);
            unlink(temporary_.c_str());
            outputError();
        }
    }

    ~EncodedFile() {
        if (stream) fclose(stream);
        if (!temporary_.empty()) unlink(temporary_.c_str());
    }

    void publish(const std::string& path) {
        if (fflush(stream) != 0 || fsync(fileno(stream)) != 0) outputError();
        const int closed = fclose(stream);
        stream = nullptr;
        if (closed != 0 || rename(temporary_.c_str(), path.c_str()) != 0) outputError();
        temporary_.clear();
    }

    FILE* stream;
private:
    std::string temporary_;
};

class Deflater {
public:
    explicit Deflater(FILE* file) : file_(file) {
        if (deflateInit(&stream_, Z_DEFAULT_COMPRESSION) != Z_OK) outputError();
    }

    ~Deflater() { deflateEnd(&stream_); }

    void feed(const uint8_t* data, size_t bytes, int flush = Z_NO_FLUSH) {
        stream_.next_in = const_cast<Bytef*>(data);
        stream_.avail_in = uInt(bytes);
        do {
            stream_.next_out = output_.data();
            stream_.avail_out = output_.size();
            const int status = deflate(&stream_, flush);
            if (status != Z_OK && status != Z_STREAM_END && status != Z_BUF_ERROR) outputError();
            const auto used = output_.size() - stream_.avail_out;
            if (used) chunk(file_, "IDAT", output_.data(), used);
            if (status == Z_STREAM_END) return;
            if (status == Z_BUF_ERROR) {
                if (flush == Z_FINISH || stream_.avail_in != 0) outputError();
                return;
            }
        } while (stream_.avail_in || stream_.avail_out == 0 || flush == Z_FINISH);
    }

private:
    FILE* file_;
    z_stream stream_{};
    std::array<uint8_t, 32768> output_{};
};

}

PngTileWriter::PngTileWriter(std::string path, int width, int height)
    : path_(std::move(path)), width_(width), height_(height) {
    if (path_.empty() || width <= 0 || height <= 0 ||
        uint64_t(width) * height > uint64_t(std::numeric_limits<off_t>::max()) / 4) outputError();
    std::string name = path_ + ".pixels-XXXXXX";
    scratch_ = mkstemp(name.data());
    if (scratch_ < 0) outputError();
    if (unlink(name.c_str()) != 0) {
        close(scratch_);
        outputError();
    }
    struct statvfs storage{};
    if (fstatvfs(scratch_, &storage) != 0) {
        close(scratch_);
        outputError();
    }
    const long double available = static_cast<long double>(storage.f_bavail) * storage.f_frsize;
    const long double required = static_cast<long double>(width_) * height_ * 9;
    if (required > available) {
        close(scratch_);
        throw std::runtime_error(kErrBudgetExceeded);
    }
}

PngTileWriter::~PngTileWriter() { close(scratch_); }

void PngTileWriter::write(const GpuTile& tile, const CancelFn& cancel) {
    if (tile.x != x_ || tile.y != y_ || tile.width <= 0 || tile.height <= 0 ||
        tile.width > width_ - x_ || tile.height > height_ - y_) outputError();
    if (x_ == 0) bandHeight_ = tile.height;
    if (tile.height != bandHeight_) outputError();
    for (int row = 0; row < tile.height; ++row) {
        if (row % 32 == 0) requireCurrent(cancel);
        const auto offset = (uint64_t(tile.y + row) * width_ + tile.x) * 4;
        const uint32_t* data = tile.firstRow + ptrdiff_t(row) * tile.stride;
        at(scratch_, const_cast<uint32_t*>(data), size_t(tile.width) * 4, off_t(offset), true);
    }
    x_ += tile.width;
    if (x_ == width_) {
        x_ = 0;
        y_ += bandHeight_;
    }
}

void PngTileWriter::finish(const ProgressFn& progress, const CancelFn& cancel) {
    if (x_ != 0 || y_ != height_) outputError();
    requireCurrent(cancel);
    EncodedFile encoded(path_);
    if (path_.size() >= 4 && path_.compare(path_.size()-4, 4, ".jpg") == 0) {
        PhotoJpeg encoder;
        if (!encoder.start(encoded.stream, width_, height_)) outputError();
        std::vector<uint32_t> pixels(width_);
        std::vector<uint8_t> rgb(size_t(width_)*3);
        for (int y=0; y<height_; ++y) {
            requireCurrent(cancel);
            at(scratch_, pixels.data(), size_t(width_)*4, off_t(uint64_t(y)*width_*4), false);
            for (int x=0; x<width_; ++x) {
                rgb[3*x] = uint8_t(pixels[x] >> 16);
                rgb[3*x+1] = uint8_t(pixels[x] >> 8);
                rgb[3*x+2] = uint8_t(pixels[x]);
            }
            if (!encoder.row(rgb.data())) outputError();
            if (progress && y%64 == 0) progress("encode", double(y)/height_);
        }
        if (!encoder.finish()) outputError();
        if (progress) progress("encode", 1.0);
        requireCurrent(cancel);
        encoded.publish(path_);
        return;
    }
    constexpr uint8_t signature[] = {137, 80, 78, 71, 13, 10, 26, 10};
    writeBytes(encoded.stream, signature, sizeof(signature));
    const auto w = network(width_), h = network(height_);
    const uint8_t header[] = {w[0], w[1], w[2], w[3], h[0], h[1], h[2], h[3], 8, 6, 0, 0, 0};
    chunk(encoded.stream, "IHDR", header, sizeof(header));
    constexpr uint8_t intent = 0;
    chunk(encoded.stream, "sRGB", &intent, 1);

    Deflater deflate(encoded.stream);
    std::vector<uint32_t> argb(std::min(width_, 8192));
    std::vector<uint8_t> rgba(argb.size() * 4);
    constexpr uint8_t filter = 0;
    for (int y = 0; y < height_; ++y) {
        requireCurrent(cancel);
        deflate.feed(&filter, 1);
        for (int x = 0; x < width_;) {
            requireCurrent(cancel);
            const int count = std::min<int>(width_ - x, argb.size());
            at(scratch_, argb.data(), size_t(count) * 4, off_t((uint64_t(y) * width_ + x) * 4), false);
            for (int i = 0; i < count; ++i) {
                const uint32_t pixel = argb[i];
                rgba[i * 4] = uint8_t(pixel >> 16);
                rgba[i * 4 + 1] = uint8_t(pixel >> 8);
                rgba[i * 4 + 2] = uint8_t(pixel);
                rgba[i * 4 + 3] = uint8_t(pixel >> 24);
            }
            deflate.feed(rgba.data(), size_t(count) * 4);
            x += count;
        }
        if (progress && y % 64 == 0) progress("encode", double(y) / height_);
    }
    deflate.feed(nullptr, 0, Z_FINISH);
    chunk(encoded.stream, "IEND", nullptr, 0);
    if (progress) progress("encode", 1.0);
    requireCurrent(cancel);
    encoded.publish(path_);
}

}
