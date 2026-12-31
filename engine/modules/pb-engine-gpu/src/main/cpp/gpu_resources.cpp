#include "gpu_resources.h"
#include <algorithm>
#include <limits>
#include <utility>
#include <cmath>

namespace pb::gpu {

TexturePool::TexturePool(uint64_t budget, Create create, Destroy destroy)
    : budget_(budget), create_(std::move(create)), destroy_(std::move(destroy)) {
    if (!budget_) throw ResourceError("RESOURCE_BUDGET", "Texture pool budget must be positive");
}

Texture& TexturePool::acquire(int width, int height, int format, int bytesPerPixel, const std::string& label) {
    if (width < 1 || height < 1 || width > 32768 || height > 32768 || bytesPerPixel < 1 || bytesPerPixel > 16)
        throw ResourceError("RESOURCE_BUDGET", "Invalid pooled texture dimensions or format");
    for (auto it = freeOrder_.rbegin(); it != freeOrder_.rend(); ++it) {
        auto& candidate = owned_.at(*it);
        if (candidate.width != width || candidate.height != height || candidate.format != format) continue;
        if (candidate.bytesPerPixel != bytesPerPixel) throw ResourceError("GL_ERROR", "Pooled texture format changed");
        candidate.label = label;
        candidate.inUse = true;
        candidate.leases = 1;
        freeOrder_.erase(std::next(it).base());
        return candidate;
    }
    const uint64_t needed = static_cast<uint64_t>(width) * height * bytesPerPixel;
    if (needed > budget_) throw ResourceError("RESOURCE_BUDGET", "Texture exceeds the pool budget");
    trimTo(budget_ - needed);
    if (bytes_ > budget_ - needed) throw ResourceError("RESOURCE_BUDGET", "Texture pool has no free memory within budget");
    if (nextId_ == std::numeric_limits<int64_t>::max()) throw ResourceError("RESOURCE_BUDGET", "Texture identifier space exhausted");
    freeOrder_.reserve(owned_.size() + 1);
    retired_.reserve(retired_.size() + owned_.size() + 1);
    Texture record{nextId_++, {}, width, height, format, bytesPerPixel, label, true};
    record.allocation = create_(width, height, format);
    const auto allocation = record.allocation;
    try {
        auto result = owned_.emplace(record.id, std::move(record));
        bytes_ += needed;
        return result.first->second;
    } catch (...) {
        destroy_(allocation);
        throw;
    }
}

const Texture& TexturePool::texture(int64_t id) const {
    const auto it = owned_.find(id);
    if (it == owned_.end()) throw ResourceError("GL_ERROR", "Texture is not owned by this pool");
    return it->second;
}
bool TexturePool::inUse(int64_t id) const {
    const auto it = owned_.find(id);
    return it != owned_.end() && it->second.inUse;
}
void TexturePool::release(int64_t id) {
    auto it = owned_.find(id);
    if (it == owned_.end() || !it->second.inUse) throw ResourceError("GL_ERROR", "Foreign or already released texture");
    if (--it->second.leases) return;
    freeOrder_.push_back(id);
    it->second.inUse = false;
}
void TexturePool::retain(int64_t id) {
    auto it=owned_.find(id);
    if (it==owned_.end() || !it->second.inUse) throw ResourceError("GL_ERROR","Cannot retain an unleased texture");
    if (it->second.leases==std::numeric_limits<uint32_t>::max()) throw ResourceError("RESOURCE_BUDGET","Texture lease count exhausted");
    ++it->second.leases;
}
void TexturePool::trimTo(uint64_t target) {
    while (bytes_ > target && !freeOrder_.empty()) {
        const int64_t id = freeOrder_.front();
        auto it = owned_.find(id);
        retired_.push_back(id);
        destroy_(it->second.allocation);
        bytes_ -= it->second.bytes();
        owned_.erase(it);
        freeOrder_.erase(freeOrder_.begin());
    }
}
void TexturePool::clear() {
    retired_.reserve(retired_.size() + owned_.size());
    for (const auto& item : owned_) {
        retired_.push_back(item.first);
        destroy_(item.second.allocation);
    }
    owned_.clear(); freeOrder_.clear(); bytes_ = 0;
}

int64_t StageCache::lookup(const StageKey& key) {
    auto it = entries_.find(key);
    if (it == entries_.end()) { ++misses_[key.stageId]; return 0; }
    ++hits_[key.stageId];
    order_.splice(order_.end(), order_, it->second.order);
    return it->second.texture;
}
bool StageCache::put(const StageKey& key, int64_t textureId, int rank) {
    const auto& texture = pool_.texture(textureId);
    if (!texture.inUse) throw ResourceError("GL_ERROR", "Cached texture must be acquired from its pool");
    const auto existing = entries_.find(key);
    if (existing != entries_.end()) {
        order_.splice(order_.end(), order_, existing->second.order);
        if (existing->second.texture != textureId) pool_.release(textureId);
        return false;
    }
    order_.push_back(key);
    try { entries_.emplace(key, Entry{textureId, rank, texture.bytes(), std::prev(order_.end())}); }
    catch (...) { order_.pop_back(); throw; }
    bytes_ += texture.bytes();
    while (bytes_ > budget_) {
        auto victim = order_.begin();
        int maxRank = std::numeric_limits<int>::min();
        for (auto it = order_.begin(); it != order_.end(); ++it) {
            const int candidateRank = entries_.at(*it).rank;
            if (candidateRank > maxRank) { maxRank = candidateRank; victim = it; }
        }
        const auto entry = entries_.find(*victim);
        const bool self = entry->first == key;
        if (!self) pool_.release(entry->second.texture);
        bytes_ -= entry->second.bytes;
        entries_.erase(entry); order_.erase(victim);
        if (self) return false;
    }
    return true;
}
std::vector<StageKey> StageCache::keys() const { return {order_.begin(), order_.end()}; }
void StageCache::clear() {
    for (const auto& entry : entries_) pool_.release(entry.second.texture);
    entries_.clear(); order_.clear(); bytes_ = 0;
}

uint32_t ProgramCache::find(const std::string& key) const {
    const auto it = programs_.find(key);
    return it == programs_.end() ? 0 : it->second;
}
uint32_t ProgramCache::adopt(const std::string& key, uint32_t program) {
    if (!program) throw ResourceError("SHADER_COMPILE", "Cannot cache an invalid program");
    const auto existing = programs_.find(key);
    if (existing != programs_.end()) {
        if (existing->second != program) destroy_(program);
        return existing->second;
    }
    programs_.emplace(key, program);
    return program;
}
void ProgramCache::clear() {
    for (const auto& program : programs_) destroy_(program.second);
    programs_.clear();
}

std::vector<float> packWarpAtlas(const std::vector<WarpGrid>& grids) {
    if (grids.empty() || grids.size() > 8) throw ResourceError("UNSUPPORTED", "Warp atlas supports 1 to 8 people");
    std::vector<float> result(128 * 160 * grids.size() * 2, 0.f);
    for (size_t person = 0; person < grids.size(); ++person) {
        const auto& grid = grids[person];
        if (grid.columns < 2 || grid.columns > 128 || grid.rows < 2 || grid.rows > 160 ||
            grid.values.size() != static_cast<size_t>(grid.columns) * grid.rows * 2)
            throw ResourceError("UNSUPPORTED", "Invalid warp atlas grid");
        for (int y = 0; y < grid.rows; ++y) {
            for (int x = 0; x < grid.columns; ++x) {
                const size_t src = (static_cast<size_t>(y) * grid.columns + x) * 2;
                const size_t dst = ((person * 160 + y) * 128 + x) * 2;
                if (!std::isfinite(grid.values[src]) || !std::isfinite(grid.values[src + 1]))
                    throw ResourceError("UNSUPPORTED", "Non-finite warp atlas displacement");
                result[dst] = static_cast<float>(grid.values[src]); result[dst + 1] = static_cast<float>(grid.values[src + 1]);
            }
        }
    }
    return result;
}

}
