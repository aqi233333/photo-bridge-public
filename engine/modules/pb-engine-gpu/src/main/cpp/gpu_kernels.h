#pragma once

#include <cstddef>
#include <cstdint>
#include <functional>
#include <optional>
#include <vector>
#include <array>

namespace pb::gpu {

using CancelCheck = std::function<void()>;
constexpr int TONE_SIZE = 2048, HSL_SIZE = 361, CURVE_LUT_SIZE = 1024;
constexpr int TONE_HSL_SIZE = 43, TONE_CURVE_START = TONE_HSL_SIZE, TONE_CHANNEL_CURVE_START = TONE_CURVE_START + CURVE_LUT_SIZE;
constexpr int TONE_WIRE_SIZE = TONE_CHANNEL_CURVE_START + 3 * CURVE_LUT_SIZE;

std::vector<float> buildToneTable(const std::vector<double>& parameters);
struct HslTable { bool active; std::vector<float> rgba; };
HslTable buildHslTable(const std::vector<double>& parameters);

struct DehazePlan { float aR, aG, aB, strength, omega, meanDark; };
std::optional<DehazePlan> planDehaze(const float* rgba, size_t length, int width, int height,
    double strength, const CancelCheck& cancel = {});

struct BlemishPoint { int x, y; };
struct BlemishCandidate { int x, y; float score; };
std::vector<BlemishCandidate> selectBlemishCandidates(const float* rgba, size_t length,
    int width, int height, int offsetX, int offsetY, const CancelCheck& cancel = {});
std::vector<uint32_t> repairBlemish(const std::vector<uint32_t>& pixels,
    int roiWidth, int roiHeight, int roiX, int roiY, int imageWidth, int imageHeight,
    const std::vector<float>& skin, const std::vector<uint8_t>& protectLow,
    const std::vector<BlemishPoint>& candidates, double strength, double faceWidth,
    bool corrected, const CancelCheck& cancel = {});

struct WrinkleRequest { int region; double amount; };
std::optional<std::array<int, 4>> wrinkleRoi(const std::vector<float>& xyz, int width, int height,
    const std::vector<WrinkleRequest>& requests, int version, const CancelCheck& cancel = {});
void repairWrinkle(std::vector<uint32_t>& pixels, int roiWidth, int roiHeight, int roiX, int roiY, int imageWidth, int imageHeight,
    const std::vector<float>& skin, const std::vector<float>& protect, const std::vector<float>& xyz,
    const std::vector<WrinkleRequest>& requests, double faceAmount, const CancelCheck& cancel = {});
std::vector<float> resampleSkinMask(const std::vector<float>& weights, int maskWidth, int maskHeight,
    int roiX, int roiY, int roiWidth, int roiHeight, int imageWidth, int imageHeight);
std::vector<float> roiLandmarks(const std::vector<float>& xyz, int roiX, int roiY, int roiWidth, int roiHeight, int imageWidth, int imageHeight);
std::vector<float> cpuSkinProtection(const std::vector<float>& xyz,int width,int height,const CancelCheck& cancel={});

}
