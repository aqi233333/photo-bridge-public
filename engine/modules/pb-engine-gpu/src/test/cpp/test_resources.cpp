#include "gpu_resources.h"
#include <iostream>
#include <map>
#include <string>
#include <limits>

using namespace pb::gpu;
namespace {
constexpr int RGBA8 = 0x8058, R16F = 0x822D;
constexpr uint64_t SMALL = 8 * 8 * 4;
void check(bool condition, const char* message) { if (!condition) throw std::runtime_error(message); }
template<class F> void error(const char* code, F&& fn) {
    try { fn(); }
    catch (const ResourceError& value) { check(std::string(value.code) == code, "wrong resource error code"); return; }
    throw std::runtime_error("expected resource error");
}
struct Fixture {
    uint32_t created = 0, destroyed = 0;
    bool failNext = false;
    TexturePool pool;
    explicit Fixture(uint64_t budget = 8 * 1024 * 1024) : pool(budget,
        [this](int, int, int) {
            if (failNext) { failNext = false; throw ResourceError("GL_ERROR", "injected allocation failure"); }
            ++created; return Allocation{created, created};
        }, [this](Allocation) { ++destroyed; }) {}
    int64_t small(const char* label = "t") { return pool.acquire(8, 8, RGBA8, 4, label).id; }
};
StageKey key(const char* id, const char* digest = "a", const char* version = "v1") { return {id, version, digest}; }

void poolReusesReleasedShape() {
    Fixture f;
    const auto a = f.pool.acquire(64, 64, RGBA8, 4, "a").id;
    f.pool.release(a);
    const auto& b = f.pool.acquire(64, 64, RGBA8, 4, "b");
    check(a == b.id && b.label == "b" && b.inUse && f.created == 1, "released shape was not reused");
    check(f.pool.bytes() == 64 * 64 * 4, "reuse changed budget accounting");
}
void poolDistinguishesFormats() {
    Fixture f;
    f.pool.release(f.pool.acquire(64, 64, RGBA8, 4, "a").id);
    const auto& b = f.pool.acquire(64, 64, R16F, 2, "b");
    check(f.created == 2 && b.format == R16F && f.pool.bytes() == 64 * 64 * 6, "pool reused a different format");
    f.pool.acquire(32, 64, RGBA8, 4, "c");
    check(f.created == 3, "pool reused a different shape");
}
void poolRejectsBudget() {
    Fixture f(64 * 64 * 4);
    f.pool.acquire(64, 64, RGBA8, 4, "a");
    error("RESOURCE_BUDGET", [&] { f.pool.acquire(64, 64, RGBA8, 4, "b"); });
    check(f.created == 1, "over-budget allocation reached allocator");
}
void poolReusesAtCapacity() {
    Fixture f(SMALL);
    const auto a = f.small(); f.pool.release(a);
    check(f.small() == a && f.created == 1, "full pool rejected a reusable allocation");
}
void poolTrimsOnlyReleased() {
    Fixture f;
    const auto a = f.pool.acquire(16, 16, RGBA8, 4, "a").id;
    const auto b = f.pool.acquire(16, 16, RGBA8, 4, "b").id;
    const auto held = f.pool.acquire(16, 16, RGBA8, 4, "held").id;
    f.pool.release(a); f.pool.release(b); f.pool.trimTo(16 * 16 * 4);
    check(f.destroyed == 2 && f.pool.inUse(held) && f.pool.bytes() == 16 * 16 * 4, "trim reclaimed a borrowed texture");
    const std::vector<int64_t> expected{a, b};
    bool failed = false;
    try {
        f.pool.publishRetired([](const auto&) -> int { throw std::bad_alloc(); });
    } catch (const std::bad_alloc&) {
        failed = true;
    }
    check(failed, "publication failure must propagate");
    const auto retired = f.pool.publishRetired([](const auto& ids) { return ids; });
    check(retired == expected, "failed publication must preserve all pending IDs in order");
    check(f.pool.publishRetired([](const auto& ids) { return ids.empty(); }),
        "successful publication must clear pending IDs");
    f.pool.release(held); f.pool.clear();
    check(f.pool.bytes() == 0 && f.destroyed == 3, "clear did not release all allocations");
}
void poolRejectsDoubleRelease() {
    Fixture f; const auto a = f.small(); f.pool.release(a);
    error("GL_ERROR", [&] { f.pool.release(a); });
    error("GL_ERROR", [&] { f.pool.release(999); });
}
void poolAllocationFailure() {
    Fixture f; const auto a = f.small(); f.failNext = true;
    error("GL_ERROR", [&] { f.small(); });
    check(f.pool.bytes() == SMALL && f.pool.inUse(a) && f.created == 1, "failed allocation corrupted ownership");
    const auto b = f.small(); check(b != a && f.pool.bytes() == SMALL * 2, "pool cannot recover after allocation failure");
}
void poolClearDoesNotReuseIds() {
    Fixture f; const auto a = f.small(); f.pool.clear();
    check(!f.pool.inUse(a) && f.small() != a, "stale texture identifier became valid after clear");
}
void cacheHitAndStats() {
    Fixture f; StageCache cache(f.pool, SMALL * 2); const auto a = f.small();
    check(cache.put(key("tone"), a, 1), "put failed");
    check(cache.lookup(key("tone")) == a && cache.lookup(key("lut")) == 0, "lookup failed");
    check(cache.hits().at("tone") == 1 && cache.misses().at("lut") == 1, "native hit/miss counters changed");
}
void cacheEvictsDownstream() {
    Fixture f; StageCache cache(f.pool, SMALL * 2);
    const auto source = f.small(), tone = f.small(), lut = f.small();
    check(cache.put(key("source"), source, 0) && cache.put(key("tone"), tone, 1000), "put upstream failed");
    check(!cache.put(key("lut"), lut, 2000), "downstream entry should evict itself");
    check(cache.contains(key("source")) && cache.contains(key("tone")) && !cache.contains(key("lut")), "upstream cache was evicted");
    check(f.pool.inUse(lut) && cache.bytes() == SMALL * 2, "self eviction lost producer ownership");
}
void cacheOversizedStaysBorrowed() {
    Fixture f; StageCache cache(f.pool, 4); const auto a = f.small();
    check(!cache.put(key("tone"), a, 0) && f.pool.inUse(a), "oversized entry lost producer ownership");
    check(cache.bytes() == 0 && cache.keys().empty(), "oversized entry remained cached");
}
void cacheDuplicateReleasesSecond() {
    Fixture f; StageCache cache(f.pool, SMALL * 2); const auto a = f.small(), b = f.small();
    check(cache.put(key("tone"), a, 0) && !cache.put(key("tone"), b, 0), "duplicate put changed behavior");
    check(cache.lookup(key("tone")) == a && !f.pool.inUse(b), "duplicate put replaced first or leaked second");
}
void cacheClearReturnsLeases() {
    Fixture f; StageCache cache(f.pool, SMALL * 2); const auto a = f.small(), b = f.small();
    cache.put(key("source"), a, 0); cache.put(key("tone"), b, 1); cache.clear();
    check(cache.bytes() == 0 && !f.pool.inUse(a) && !f.pool.inUse(b), "cache clear leaked texture leases");
    f.pool.trimTo(0); check(f.pool.bytes() == 0 && cache.lookup(key("source")) == 0, "cleared entries remained accessible");
}
void cacheEqualRankLru() {
    Fixture f; StageCache cache(f.pool, SMALL * 2); const auto a = f.small(), b = f.small(), c = f.small();
    cache.put(key("a"), a, 1); cache.put(key("b"), b, 1); cache.lookup(key("a"));
    check(cache.put(key("c"), c, 1), "equal-rank insertion should evict oldest accessed entry");
    check(cache.contains(key("a")) && cache.contains(key("c")) && !cache.contains(key("b")) && !f.pool.inUse(b), "equal-rank LRU order changed");
}
void cacheNewUpstreamEvictsDownstream() {
    Fixture f; StageCache cache(f.pool, SMALL * 2); const auto a = f.small(), b = f.small(), c = f.small();
    cache.put(key("source"), a, 0); cache.put(key("lut"), b, 2000);
    check(cache.put(key("tone"), c, 1000) && !cache.contains(key("lut")) && !f.pool.inUse(b), "new upstream did not evict downstream");
}
void cacheZeroBudget() {
    Fixture f; StageCache cache(f.pool, 0); const auto a = f.small();
    check(!cache.put(key("tone"), a, 0) && f.pool.inUse(a) && cache.bytes() == 0, "zero-budget ownership changed");
}
void cacheStatsReset() {
    Fixture f; StageCache cache(f.pool, SMALL); const auto a = f.small();
    cache.put(key("tone"), a, 0); cache.lookup(key("tone")); cache.lookup(key("missing")); cache.resetStats();
    check(cache.hits().empty() && cache.misses().empty() && cache.contains(key("tone")), "reset stats changed cached content");
}
void cacheKeyIdentity() {
    Fixture f; StageCache cache(f.pool, SMALL); const auto a = f.small(); cache.put(key("tone"), a, 0);
    check(cache.lookup(key("tone", "b")) == 0 && cache.lookup(key("tone", "a", "v2")) == 0 && cache.lookup(key("lut")) == 0,
        "native cache ignored stage/version/digest identity");
}
void programsCacheByKey() {
    ProgramCache programs([](uint32_t) {});
    uint32_t compiled = 0;
    const auto get = [&](const std::string& key) {
        const auto hit = programs.find(key);
        return hit ? hit : programs.adopt(key, ++compiled);
    };
    check(get("tone@v1") == get("tone@v1") && compiled == 1, "program cache did not reuse compiled program");
    get("tone@v2"); get("lut@v1");
    check(compiled == 3 && programs.size() == 3, "program version/key identity changed");
}
void programsClearDeletesOwned() {
    uint32_t deleted = 0;
    ProgramCache programs([&](uint32_t) { ++deleted; });
    programs.adopt("tone@v1", 1); programs.adopt("lut@v1", 2); programs.clear();
    check(programs.size() == 0 && deleted == 2 && programs.find("tone@v1") == 0, "program clear leaked cached handles");
    programs.adopt("tone@v1", 3);
    check(programs.size() == 1 && programs.find("tone@v1") == 3, "program cache cannot rebuild after clear");
}
void programsDuplicateAdoption() {
    uint32_t deleted = 0;
    ProgramCache programs([&](uint32_t program) { deleted = program; });
    check(programs.adopt("tone", 1) == 1 && programs.adopt("tone", 2) == 1 && deleted == 2, "duplicate program adoption leaked its incoming handle");
    deleted = 0;
    check(programs.adopt("tone", 1) == 1 && deleted == 0, "same handle was deleted during repeated adoption");
    error("SHADER_COMPILE", [&] { programs.adopt("invalid", 0); });
}
void warpAtlasLayout() {
    const auto data = packWarpAtlas({{2, 2, {1, 2, 3, 4, 5, 6, 7, 8}}, {2, 2, {9, 10, 11, 12, 13, 14, 15, 0.123456789}}});
    check(data.size() == 128 * 160 * 2 * 2, "warp atlas size changed");
    check(data[0] == 1.f && data[1] == 2.f && data[2] == 3.f && data[3] == 4.f && data[4] == 0.f, "warp node/channel packing changed");
    check(data[128 * 2] == 5.f && data[128 * 2 + 1] == 6.f && data[159 * 128 * 2] == 0.f, "warp row stride or zero padding changed");
    const size_t base = 128 * 160 * 2;
    check(data[base] == 9.f && data[base + 128 * 2 + 3] == static_cast<float>(0.123456789), "warp people order or float quantization changed");
}
void warpAtlasRejectsInvalid() {
    error("UNSUPPORTED", [] { packWarpAtlas({}); });
    error("UNSUPPORTED", [] { packWarpAtlas({{2, 1, {1, 2, 3, 4}}}); });
    error("UNSUPPORTED", [] { packWarpAtlas({{2, 2, {1}}}); });
    error("UNSUPPORTED", [] { packWarpAtlas({{2, 2, {1, 2, 3, 4, 5, 6, 7, std::numeric_limits<double>::quiet_NaN()}}}); });
    error("UNSUPPORTED", [] { packWarpAtlas(std::vector<WarpGrid>(9, {2, 2, std::vector<double>(8)})); });
}
}
int main(int argc, char** argv) {
    const std::map<std::string, void(*)()> tests = {
        {"pool_reuses_released_shape", poolReusesReleasedShape}, {"pool_distinguishes_formats", poolDistinguishesFormats},
        {"pool_rejects_budget", poolRejectsBudget}, {"pool_reuses_at_capacity", poolReusesAtCapacity},
        {"pool_trims_only_released", poolTrimsOnlyReleased}, {"pool_rejects_double_release", poolRejectsDoubleRelease},
        {"pool_allocation_failure", poolAllocationFailure}, {"pool_clear_does_not_reuse_ids", poolClearDoesNotReuseIds},
        {"cache_hit_and_stats", cacheHitAndStats}, {"cache_evicts_downstream", cacheEvictsDownstream},
        {"cache_oversized_stays_borrowed", cacheOversizedStaysBorrowed}, {"cache_duplicate_releases_second", cacheDuplicateReleasesSecond},
        {"cache_clear_returns_leases", cacheClearReturnsLeases}, {"cache_equal_rank_lru", cacheEqualRankLru},
        {"cache_new_upstream_evicts_downstream", cacheNewUpstreamEvictsDownstream}, {"cache_zero_budget", cacheZeroBudget},
        {"cache_stats_reset", cacheStatsReset}, {"cache_key_identity", cacheKeyIdentity},
        {"programs_cache_by_key", programsCacheByKey}, {"programs_clear_deletes_owned", programsClearDeletesOwned},
        {"programs_duplicate_adoption", programsDuplicateAdoption},
        {"warp_atlas_layout", warpAtlasLayout}, {"warp_atlas_rejects_invalid", warpAtlasRejectsInvalid}
    };
    try {
        if (argc != 2 || !tests.count(argv[1])) throw std::runtime_error("unknown resource test");
        tests.at(argv[1])();
        std::cout << argv[1] << ": PASS\n";
        return 0;
    } catch (const std::exception& error) { std::cerr << error.what() << '\n'; return 1; }
}
