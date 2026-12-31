#include "gpu_kernels.h"
#include "gpu_resources.h"
#include "pb_hsl.h"
#include <algorithm>
#include <cmath>
#include <iostream>
#include <limits>
#include <map>
#include <string>

using namespace pb::gpu;
namespace {
void check(bool condition, const char* message) { if (!condition) throw std::runtime_error(message); }
void near(float a, float b, float epsilon = 1e-3f) { check(std::fabs(a - b) <= epsilon, "kernel float value outside tolerance"); }
template<class F> void invalid(F&& fn) {
    try { fn(); } catch (const ResourceError& error) { check(std::string(error.code) == "GL_ERROR", "incorrect malformed-packet code"); return; }
    throw std::runtime_error("invalid kernel packet was accepted");
}
std::vector<double> tone() {
    std::vector<double> p(TONE_WIRE_SIZE, 0.);
    p[4] = p[5] = p[7] = 1.;
    for (int c = 0; c < 4; ++c)
        for (int i = 0; i < CURVE_LUT_SIZE; ++i)
            p[TONE_CURVE_START + c * CURVE_LUT_SIZE + i] = static_cast<double>(i) / (CURVE_LUT_SIZE - 1);
    return p;
}
float sampleTone(const std::vector<float>& table, int channel, float x) {
    const float f = std::clamp(x, 0.f, 1.f) * (TONE_SIZE - 1);
    const int i = std::min(static_cast<int>(f), TONE_SIZE - 2);
    const size_t pos = static_cast<size_t>(channel * TONE_SIZE + i) * 4;
    return table[pos] + (table[pos + 4] - table[pos]) * (f - i);
}
void toneIdentity() {
    const auto table = buildToneTable(tone());
    for (float x : {0.f, .1f, .25f, .5f, .75f, .9f, 1.f}) for (int c = 0; c < 3; ++c) near(sampleTone(table, c, x), x, .002f);
}
void toneExposure() {
    const auto plain = buildToneTable(tone()); auto p = tone(); p[0] = 1.; const auto bright = buildToneTable(p);
    for (int c = 0; c < 3; ++c) check(sampleTone(bright, c, .4f) > sampleTone(plain, c, .4f) + .05f, "exposure did not brighten all channels");
}
void toneTemperature() {
    const auto plain = buildToneTable(tone()); auto p = tone(); p[1] = 100.; const auto warm = buildToneTable(p);
    check(sampleTone(warm, 0, .5f) > sampleTone(plain, 0, .5f) && sampleTone(warm, 2, .5f) < sampleTone(plain, 2, .5f), "temperature channel direction changed");
    near(sampleTone(warm, 1, .5f), sampleTone(plain, 1, .5f), 1e-6f);
}
void toneTint() {
    const auto plain = buildToneTable(tone()); auto p = tone(); p[2] = 100.; const auto tinted = buildToneTable(p);
    check(sampleTone(tinted, 1, .5f) < sampleTone(plain, 1, .5f), "tint did not reduce green");
    near(sampleTone(tinted, 0, .5f), sampleTone(plain, 0, .5f), 1e-6f); near(sampleTone(tinted, 2, .5f), sampleTone(plain, 2, .5f), 1e-6f);
}
void toneContrast() {
    const auto plain = buildToneTable(tone()); auto p = tone(); p[6] = 50.; const auto contrast = buildToneTable(p);
    check(sampleTone(contrast, 0, .25f) < sampleTone(plain, 0, .25f) && sampleTone(contrast, 0, .75f) > sampleTone(plain, 0, .75f), "contrast direction changed");
    check(sampleTone(contrast, 0, .5f) < sampleTone(plain, 0, .5f) + .001f, "contrast midpoint moved");
}
void toneFade() { auto p = tone(); p[13] = .3; near(sampleTone(buildToneTable(p), 0, 0.f), .3f, .002f); }
void toneLevels() {
    auto p = tone(); p[3] = .1; p[4] = .9; p[5] = 1.5; const auto table = buildToneTable(p);
    check(sampleTone(table, 0, .05f) < sampleTone(table, 0, .5f) && sampleTone(table, 0, .95f) > sampleTone(table, 0, .5f), "levels/gamma mapping changed");
}
void toneLayout() {
    const auto table = buildToneTable(tone()); check(table.size() == TONE_SIZE * 3 * 4, "tone texture layout changed");
    for (size_t i = 0; i < table.size(); i += 4) { near(table[i + 1], 0.f, 0.f); near(table[i + 2], 0.f, 0.f); near(table[i + 3], 1.f, 0.f); }
}
void hslInactive() {
    const auto table = buildHslTable(tone()); check(!table.active, "neutral HSL table is active");
    for (int i = 0; i < HSL_SIZE; ++i) { near(table.rgba[i * 4], 0.f, 0.f); near(table.rgba[i * 4 + 1], 1.f, 0.f); near(table.rgba[i * 4 + 2], 1.f, 0.f); }
}
void hslRedSpread() {
    auto p = tone(); p[19] = 100.; const auto table = buildHslTable(p); check(table.active, "nonzero HSL table inactive");
    near(table.rgba[0], 20.f); near(table.rgba[360 * 4], 20.f); near(table.rgba[30 * 4], 7.5f, .01f);
}
void hslSaturationLuminance() {
    auto p = tone(); p[20] = p[21] = 100.; const auto table = buildHslTable(p);
    near(table.rgba[1], 1.f + 100.f * .008f * 2.f / 3.f); near(table.rgba[2], 1.f + 100.f * .008f * 2.f / 3.f);
}
void hslPartition() {
    for (int hue = 0; hue < 360; ++hue) {
        float weights[8]; ::pb::hslWeights(static_cast<float>(hue), weights); float sum = 0.f;
        for (float w : weights) { check(w >= 0.f, "negative HSL weight"); sum += w; } near(sum, 1.f, 1e-4f);
    }
}
void hslWrap() {
    auto p = tone(); p[40] = 50.; const auto table = buildHslTable(p);
    for (int c = 0; c < 4; ++c) near(table.rgba[c], table.rgba[360 * 4 + c], 0.f);
}
std::vector<float> haze(float value) {
    std::vector<float> image(64 * 64 * 4, value);
    for (size_t i = 3; i < image.size(); i += 4) image[i] = 1.f;
    return image;
}
void dehazeHazy() {
    const auto data = haze(.6f); const auto p = planDehaze(data.data(), data.size(), 64, 64, 1.);
    check(p.has_value(), "hazy image was skipped"); near(p->aR, .6f, .01f); near(p->aG, .6f, .01f); near(p->aB, .6f, .01f); near(p->strength, 1.f); near(p->omega, .92f);
}
void dehazeClear() { const auto data = haze(.02f); check(!planDehaze(data.data(), data.size(), 64, 64, 1.), "clear image not skipped"); }
void dehazeZero() { const auto data = haze(.6f); check(!planDehaze(data.data(), data.size(), 64, 64, 0.), "zero dehaze not skipped"); }
void dehazeScaling() {
    const auto data = haze(.6f); const auto p = planDehaze(data.data(), data.size(), 64, 64, .5);
    check(p.has_value(), "half-strength haze skipped"); near(p->strength, .5f); near(p->omega, .46f);
}
void dehazeLowClamp() {
    const auto data = haze(.05f); const auto p = planDehaze(data.data(), data.size(), 64, 64, 1.);
    if (p) check(p->aR >= .04f, "atmospheric light below floor");
}
void tonePacketValidation() {
    invalid([] { buildToneTable(std::vector<double>(TONE_WIRE_SIZE - 1)); });
    auto p = tone(); p[0] = std::numeric_limits<double>::quiet_NaN(); invalid([&] { buildHslTable(p); });
    auto c = tone(); c[TONE_HSL_SIZE + 10] = 1.5; invalid([&] { buildToneTable(c); });
}
void dehazeInvalidShape() {
    check(!planDehaze(nullptr, 0, 64, 64, 1.) && !planDehaze(nullptr, 0, 7, 7, 1.), "malformed small image was accepted");
}
void dehazeHeapTies() {
    auto data = haze(.6f);
    for (size_t i = 0; i < data.size() / 4; ++i) { data[i * 4 + 1] = .6f + static_cast<float>(i % 5) * .05f; data[i * 4 + 2] = .6f + static_cast<float>(i % 7) * .02f; }
    const auto p = planDehaze(data.data(), data.size(), 64, 64, 1.);
    check(p.has_value(), "heap tie fixture was skipped"); near(p->aR, .6f); near(p->aG, .675f); near(p->aB, .63f);
}
void dehazeCancellation() {
    const auto data = haze(.6f); int checks = 0; bool cancelled = false;
    try { planDehaze(data.data(), data.size(), 64, 64, 1., [&] { if (++checks == 4) throw std::runtime_error("cancelled"); }); }
    catch (const std::runtime_error& e) { cancelled = std::string(e.what()) == "cancelled"; }
    check(cancelled, "dehaze cancellation not propagated");
}
struct Patch {
    int width = 32, height = 32;
    uint32_t background = 0xffa08060U;
    std::vector<uint32_t> pixels = std::vector<uint32_t>(32 * 32, background);
    std::vector<float> skin = std::vector<float>(32 * 32, 1.f);
    std::vector<uint8_t> protect = std::vector<uint8_t>(32 * 32, 1);
    Patch() { pixels[16 * 32 + 16] = 0xff101010U; }
    std::vector<uint32_t> repair(double strength = 1., bool corrected = true, std::vector<BlemishPoint> points = {{16, 16}}, CancelCheck cancel = {}) {
        return repairBlemish(pixels, width, height, 0, 0, width, height, skin, protect, points, strength, 400., corrected, cancel);
    }
};
void blemishZero() { Patch p; check(p.repair(0.) == p.pixels, "zero repair changed pixels"); }
void blemishConstantRegion() {
    Patch p; const auto output = p.repair(); check(output[16 * 32 + 16] == p.background, "constant-ring blemish not repaired");
    check(p.pixels[16 * 32 + 16] == 0xff101010U, "repair mutated caller pixels");
}
void blemishBorder() { Patch p; check(p.repair(1., true, {{2, 2}}) == p.pixels, "out-of-bounds patch was repaired"); }
void blemishInsufficientRing() { Patch p; std::fill(p.skin.begin(), p.skin.end(), .3f); check(p.repair() == p.pixels, "invalid repair ring was used"); }
void blemishProtection() { Patch p; p.protect[16 * 32 + 16] = 0; check(p.repair()[16 * 32 + 16] == p.pixels[16 * 32 + 16], "protected center was repaired"); }
void blemishAlpha() {
    Patch p; p.pixels[16 * 32 + 16] = 0x80000000U;
    check(p.repair(1., true)[16 * 32 + 16] == 0x80000000U, "corrected repair changed translucent pixel");
    check(p.repair(1., false)[16 * 32 + 16] == p.background, "legacy repair alpha semantics changed");
}
void blemishCroppedRoi() {
    const uint32_t bg = 0xffa08060U;
    std::vector<uint32_t> full(64 * 64, bg), crop(40 * 40, bg); full[32 * 64 + 32] = crop[20 * 40 + 20] = 0xff101010U;
    const auto a = repairBlemish(full, 64, 64, 0, 0, 64, 64, std::vector<float>(64 * 64, 1.f), std::vector<uint8_t>(64 * 64, 1), {{32, 32}}, 1., 400., true);
    const auto b = repairBlemish(crop, 40, 40, 12, 12, 64, 64, std::vector<float>(40 * 40, 1.f), std::vector<uint8_t>(40 * 40, 1), {{32, 32}}, 1., 400., true);
    for (int y = 0; y < 40; ++y) for (int x = 0; x < 40; ++x) check(a[(y + 12) * 64 + x + 12] == b[y * 40 + x], "global-to-ROI coordinates changed");
}
void blemishOverlap() { Patch p; check(p.repair(.4, true, {{16, 16}}) == p.repair(.4, true, {{16, 16}, {16, 16}}), "blocked candidate was repaired twice"); }
void blemishCancellation() {
    Patch p; int checks = 0; bool cancelled = false;
    try { p.repair(1., true, {{16, 16}}, [&] { if (++checks == 2) throw std::runtime_error("cancelled"); }); }
    catch (const std::runtime_error& e) { cancelled = std::string(e.what()) == "cancelled"; }
    check(cancelled && p.pixels[16 * 32 + 16] == 0xff101010U, "patch cancellation corrupted source or was lost");
}
void blemishMalformedRoi() { Patch p; p.skin.pop_back(); invalid([&] { p.repair(); }); }
struct Wrinkles {
    static constexpr int W = 128, H = 128;
    std::vector<float> xyz = std::vector<float>(1434, 0.f), skin = std::vector<float>(W * H, 1.f), protect = std::vector<float>(W * H, 0.f);
    std::vector<uint32_t> pixels = std::vector<uint32_t>(W * H, 0xffb0a090U);
    Wrinkles() {
        for (size_t i = 0; i < xyz.size(); i += 3) { xyz[i] = .5f; xyz[i + 1] = .5f; }
        const int oval[] = {10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288, 397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136, 172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109};
        for (size_t k = 0; k < 36; ++k) {
            const double angle = 2. * 3.14159265358979323846 * k / 36.;
            put(oval[k], static_cast<float>(.5 + .35 * std::cos(angle)), static_cast<float>(.5 + .35 * std::sin(angle)));
        }
        put(10, .5f, .15f); put(152, .5f, .85f); put(105, .35f, .32f); put(334, .65f, .32f);
        put(107, .45f, .30f); put(336, .55f, .30f); put(159, .30f, .35f); put(386, .70f, .35f);
        put(129, .45f, .55f); put(61, .40f, .70f); put(358, .55f, .55f); put(291, .60f, .70f);
        for (int x = 35; x <= 90; ++x) pixels[26 * W + x] = 0xff806050U;
    }
    void put(int i, float x, float y) { xyz[i * 3] = x; xyz[i * 3 + 1] = y; }
    void repair(double face = 1., const std::vector<WrinkleRequest>& requests = {{0, 1.}}, CancelCheck cancel = {}) {
        repairWrinkle(pixels, W, H, 0, 0, W, H, skin, protect, xyz, requests, face, cancel);
    }
};
void wrinkleNoop() { Wrinkles p; const auto original = p.pixels; p.repair(0.); p.repair(1., {{0, 0.}}); check(p.pixels == original, "inactive wrinkles changed pixels"); }
void wrinkleDarkLine() {
    Wrinkles p; const auto original = p.pixels; p.repair();
    check((p.pixels[26 * 128 + 64] & 255) > (original[26 * 128 + 64] & 255), "forehead darkline was not repaired");
    check(p.pixels.back() == original.back(), "wrinkle repair changed unrelated image corner");
    for (size_t i = 0; i < p.pixels.size(); ++i) for (int shift : {0, 8, 16}) check(((p.pixels[i] >> shift) & 255) >= ((original[i] >> shift) & 255), "darkline repair darkened a pixel");
}
void wrinkleProtection() {
    Wrinkles p; const auto original = p.pixels; std::fill(p.protect.begin(), p.protect.end(), 1.f); p.repair(); check(p.pixels == original, "wrinkle protection ignored");
    std::fill(p.protect.begin(), p.protect.end(), 0.f); std::fill(p.skin.begin(), p.skin.end(), 0.f); p.repair(); check(p.pixels == original, "non-skin pixels repaired");
}
void wrinkleAlpha() { Wrinkles p; p.pixels[26 * 128 + 64] = 0x80806050U; p.repair(); check(p.pixels[26 * 128 + 64] == 0x80806050U, "wrinkle repair changed translucent pixel"); }
void wrinkleCroppedRoi() {
    Wrinkles p; const auto original = p.pixels; const std::vector<WrinkleRequest> requests{{0, .8}, {4, .5}};
    const auto roi = wrinkleRoi(p.xyz, 128, 128, requests, 2); check(roi.has_value(), "missing wrinkle ROI");
    const int x0 = (*roi)[0], y0 = (*roi)[1], w = (*roi)[2], h = (*roi)[3]; std::vector<uint32_t> crop(static_cast<size_t>(w) * h);
    for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) crop[y * w + x] = original[(y + y0) * 128 + x + x0];
    p.repair(1., requests);
    repairWrinkle(crop, w, h, x0, y0, 128, 128, std::vector<float>(crop.size(), 1.f), std::vector<float>(crop.size(), 0.f), p.xyz, requests, 1.);
    for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) check(crop[y * w + x] == p.pixels[(y + y0) * 128 + x + x0], "wrinkle crop changed ROI blur semantics");
}
void wrinkleRegionVersions() {
    Wrinkles p; const std::vector<WrinkleRequest> bands{{2, 1.}, {3, 1.}};
    check(!wrinkleRoi(p.xyz, 128, 128, bands, 1) && wrinkleRoi(p.xyz, 128, 128, bands, 2).has_value(), "wrinkle region version gate changed");
    check(wrinkleRoi(p.xyz, 128, 128, {{1, 1.}, {4, 1.}, {5, 1.}}, 1).has_value(), "rectangle regions were rejected");
}
void wrinkleCancellation() {
    Wrinkles p; const auto original = p.pixels; int checks = 0; bool cancelled = false;
    try { p.repair(1., {{0, 1.}}, [&] { if (++checks == 3) throw std::runtime_error("cancelled"); }); }
    catch (const std::runtime_error& e) { cancelled = std::string(e.what()) == "cancelled"; }
    check(cancelled && p.pixels == original, "wrinkle cancellation was lost or mutated pixels before mask construction");
}
void maskNearestSampling() {
    const auto sampled = resampleSkinMask({0.f, 1.f, 2.f, 3.f}, 2, 2, 2, 2, 4, 4, 8, 8);
    check(sampled == std::vector<float>({0, 0, 1, 1, 0, 0, 1, 1, 2, 2, 3, 3, 2, 2, 3, 3}), "skin mask nearest sampling changed global coordinates");
}
void roiLandmarkMapping() {
    std::vector<float> xyz(1434, .5f); for (size_t i = 2; i < xyz.size(); i += 3) xyz[i] = .25f;
    const auto shifted = roiLandmarks(xyz, 16, 8, 64, 48, 128, 96);
    near(shifted[0], .75f, 0.f); near(shifted[1], 40.f / 48.f, 0.f); near(shifted[2], .25f, 0.f);
    invalid([&] { roiLandmarks(xyz, 0, 0, 0, 48, 128, 96); });
}
void candidateThresholdCoordinates() {
    std::vector<float> rgba(3 * 2 * 4, 0.f);
    rgba[0] = .045f; rgba[4] = .046f; rgba[8] = .9f; rgba[12] = .9f;
    const auto selected = selectBlemishCandidates(rgba.data(), rgba.size(), 3, 2, 10, 20);
    check(selected.size() == 3, "candidate threshold changed");
    check(selected[0].x == 12 && selected[0].y == 20 && selected[1].x == 10 && selected[1].y == 21 && selected[2].x == 11 && selected[2].y == 20,
        "candidate score/y/x ordering or global coordinates changed");
}
void candidateTop260Ties() {
    std::vector<float> rgba(10 * 30 * 4, 0.f); for (size_t i = 0; i < rgba.size(); i += 4) rgba[i] = .5f;
    const auto selected = selectBlemishCandidates(rgba.data(), rgba.size(), 10, 30, 3, 7);
    check(selected.size() == 260, "candidate cap changed");
    for (size_t i = 0; i < selected.size(); ++i) check(selected[i].x == 3 + static_cast<int>(i % 10) && selected[i].y == 7 + static_cast<int>(i / 10), "Top-260 did not retain canonical tie ordering");
}
}
int main(int argc, char** argv) {
    const std::map<std::string, void(*)()> tests = {
        {"tone_identity", toneIdentity}, {"tone_exposure", toneExposure}, {"tone_temperature", toneTemperature}, {"tone_tint", toneTint},
        {"tone_contrast", toneContrast}, {"tone_fade", toneFade}, {"tone_levels", toneLevels}, {"tone_layout", toneLayout},
        {"hsl_inactive", hslInactive}, {"hsl_red_spread", hslRedSpread}, {"hsl_saturation_luminance", hslSaturationLuminance}, {"hsl_partition", hslPartition}, {"hsl_wrap", hslWrap},
        {"dehaze_hazy", dehazeHazy}, {"dehaze_clear", dehazeClear}, {"dehaze_zero", dehazeZero}, {"dehaze_scaling", dehazeScaling}, {"dehaze_low_clamp", dehazeLowClamp},
        {"tone_packet_validation", tonePacketValidation}, {"dehaze_invalid_shape", dehazeInvalidShape}, {"dehaze_heap_ties", dehazeHeapTies}, {"dehaze_cancellation", dehazeCancellation},
        {"blemish_zero", blemishZero}, {"blemish_constant_region", blemishConstantRegion}, {"blemish_border", blemishBorder}, {"blemish_insufficient_ring", blemishInsufficientRing},
        {"blemish_protection", blemishProtection}, {"blemish_alpha", blemishAlpha}, {"blemish_cropped_roi", blemishCroppedRoi}, {"blemish_overlap", blemishOverlap},
        {"blemish_cancellation", blemishCancellation}, {"blemish_malformed_roi", blemishMalformedRoi},
        {"wrinkle_noop", wrinkleNoop}, {"wrinkle_darkline", wrinkleDarkLine}, {"wrinkle_protection", wrinkleProtection}, {"wrinkle_alpha", wrinkleAlpha},
        {"wrinkle_cropped_roi", wrinkleCroppedRoi}, {"wrinkle_region_versions", wrinkleRegionVersions}, {"wrinkle_cancellation", wrinkleCancellation},
        {"mask_nearest_sampling", maskNearestSampling}, {"roi_landmark_mapping", roiLandmarkMapping},
        {"candidate_threshold_coordinates", candidateThresholdCoordinates}, {"candidate_top260_ties", candidateTop260Ties}
    };
    try {
        if (argc != 2 || !tests.count(argv[1])) throw std::runtime_error("unknown kernel test");
        tests.at(argv[1])(); std::cout << argv[1] << ": PASS\n"; return 0;
    } catch (const std::exception& error) { std::cerr << error.what() << '\n'; return 1; }
}
