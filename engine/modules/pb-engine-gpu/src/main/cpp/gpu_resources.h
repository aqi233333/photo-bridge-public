#pragma once

#include <cstdint>
#include <functional>
#include <list>
#include <map>
#include <stdexcept>
#include <string>
#include <tuple>
#include <unordered_map>
#include <vector>
#include <utility>

namespace pb::gpu {

struct ResourceError : std::runtime_error {
    const char* code;
    ResourceError(const char* code, const std::string& message) : std::runtime_error(message), code(code) {}
};

struct Allocation { uint32_t texture = 0, framebuffer = 0; };
struct Texture {
    int64_t id;
    Allocation allocation;
    int width, height, format, bytesPerPixel;
    std::string label;
    bool inUse = true;
    uint32_t leases = 1;
    uint64_t bytes() const { return static_cast<uint64_t>(width) * height * bytesPerPixel; }
};

class TexturePool {
public:
    using Create = std::function<Allocation(int, int, int)>;
    using Destroy = std::function<void(Allocation)>;
    TexturePool(uint64_t budget, Create create, Destroy destroy);
    Texture& acquire(int width, int height, int format, int bytesPerPixel, const std::string& label);
    void release(int64_t id);
    void retain(int64_t id);
    void trimTo(uint64_t target);
    void clear();
    const Texture& texture(int64_t id) const;
    bool inUse(int64_t id) const;
    uint64_t bytes() const { return bytes_; }
    template<class Publish> auto publishRetired(Publish&& publish) {
        auto result = publish(std::as_const(retired_));
        retired_.clear();
        return result;
    }
    void clearRetired() noexcept { retired_.clear(); }
private:
    uint64_t budget_, bytes_ = 0;
    int64_t nextId_ = 1;
    Create create_;
    Destroy destroy_;
    std::unordered_map<int64_t, Texture> owned_;
    std::vector<int64_t> freeOrder_, retired_;
};

struct StageKey {
    std::string stageId, version, digest;
    bool operator<(const StageKey& other) const {
        return std::tie(stageId, version, digest) < std::tie(other.stageId, other.version, other.digest);
    }
    bool operator==(const StageKey& other) const {
        return stageId == other.stageId && version == other.version && digest == other.digest;
    }
};

class StageCache {
public:
    StageCache(TexturePool& pool, uint64_t budget) : pool_(pool), budget_(budget) {}
    int64_t lookup(const StageKey& key);
    bool put(const StageKey& key, int64_t texture, int rank);
    bool contains(const StageKey& key) const { return entries_.count(key) != 0; }
    std::vector<StageKey> keys() const;
    void clear();
    void resetStats() { hits_.clear(); misses_.clear(); }
    uint64_t bytes() const { return bytes_; }
    const std::map<std::string, uint64_t>& hits() const { return hits_; }
    const std::map<std::string, uint64_t>& misses() const { return misses_; }
    TexturePool& pool() const { return pool_; }
private:
    struct Entry {
        int64_t texture;
        int rank;
        uint64_t bytes;
        std::list<StageKey>::iterator order;
    };
    TexturePool& pool_;
    uint64_t budget_, bytes_ = 0;
    std::list<StageKey> order_;
    std::map<StageKey, Entry> entries_;
    std::map<std::string, uint64_t> hits_, misses_;
};

class ProgramCache {
public:
    using Destroy = std::function<void(uint32_t)>;
    explicit ProgramCache(Destroy destroy) : destroy_(std::move(destroy)) {}
    uint32_t find(const std::string& key) const;
    uint32_t adopt(const std::string& key, uint32_t program);
    size_t size() const { return programs_.size(); }
    void clear();
private:
    Destroy destroy_;
    std::map<std::string, uint32_t> programs_;
};

struct WarpGrid { int columns, rows; std::vector<double> values; };
std::vector<float> packWarpAtlas(const std::vector<WarpGrid>& grids);

}
