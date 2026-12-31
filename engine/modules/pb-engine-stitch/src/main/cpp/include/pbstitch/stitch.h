#pragma once

#include <cstdint>
#include <functional>
#include <string>
#include <utility>
#include <vector>

namespace pbstitch {

struct ArgbImage {
    int width = 0;
    int height = 0;
    std::vector<uint32_t> argb;
};

struct Affine {
    double a = 1.0;
    double b = 0.0;
    double tx = 0.0;
    double c = 0.0;
    double d = 1.0;
    double ty = 0.0;

    static Affine identity();
    static Affine translation(double dx, double dy);
    static Affine rotation(double radians);
    static Affine scale(double sx, double sy);

    void map(double x, double y, double* outX, double* outY) const;
    double determinant() const;
    bool finite() const;
    bool invertible() const;
    Affine inverse() const;

    Affine then(const Affine& next) const;
};

struct AlignConfig {
    int maxFeatures = 1200;
    int pyramidLevels = 4;
    int fastThreshold = 20;
    int descriptorBytes = 32;
    float matchRatio = 0.78f;
    int ransacIterations = 2000;
    double ransacThresholdPx = 3.0;
    int minInliers = 12;
    double minInlierRatio = 0.15;
    double minNcc = 0.55;
    uint64_t seed = 0x9E3779B97F4A7C15ULL;
};

struct AlignStats {
    int featuresRef = 0;
    int featuresMov = 0;
    int matches = 0;
    int inliers = 0;
    double inlierRatio = 0.0;
    double ncc = 0.0;
    bool trusted = false;
    double refinementRms = -1.0;
};

struct AlignResult {
    Affine transform;
    AlignStats stats;
    std::string code;
    std::string message;
    bool ok() const { return code.empty(); }
};

enum class StitchMode { Panorama = 0, MultiExposure = 1, FocusStack = 2, PixelShift = 3, LunarStack = 4, StarStack = 5 };
enum class ExposureBlend { Average = 0, Lighten = 1, Screen = 2, Weighted65_35 = 3, Multiply = 4 };
enum class AstroBlend { Mean = 0, Median = 1, SigmaClip = 2 };

struct StitchConfig {
    int workingLongEdge = 1536;
    int maxFrames = 8;
    double featherFraction = 0.02;
    double featherMinPx = 6.0;
    uint32_t fillArgb = 0xFF000000u;
    int64_t maxOutputPixels = 64'000'000;
    AlignConfig align;
    StitchMode mode = StitchMode::Panorama;
    ExposureBlend exposureBlend = ExposureBlend::Average;
    AstroBlend astroBlend = AstroBlend::SigmaClip;
};

struct CanvasPlan {
    int width = 0;
    int height = 0;
    double offsetX = 0.0;
    double offsetY = 0.0;
    bool valid = false;
    int referenceIndex = -1;
    uint64_t rejectedMask = 0;
};

struct StitchDiagnostics {
    std::vector<Affine> transforms;
    std::vector<AlignStats> pairs;
    CanvasPlan canvas;
    int workingWidth = 0;
    int workingHeight = 0;
    double totalMs = 0.0;
};

struct StitchResult {
    ArgbImage image;
    StitchDiagnostics diagnostics;
    std::string code;
    std::string message;
    bool ok() const { return code.empty(); }
};

struct StitchPlan {
    std::vector<Affine> transforms;
    std::vector<AlignStats> pairs;
    CanvasPlan canvas;
    int workingWidth = 0;
    int workingHeight = 0;
    std::string code;
    std::string message;
    bool ok() const { return code.empty(); }
};

using ProgressFn = std::function<void(const char* stage, double fraction)>;
using CancelFn = std::function<bool()>;

ArgbImage resizeArgb(const ArgbImage& src, int width, int height);

AlignResult estimateAffine(
    const ArgbImage& reference,
    const ArgbImage& moving,
    const AlignConfig& config = AlignConfig());

CanvasPlan planCanvas(
    const std::vector<Affine>& transforms,
    const std::vector<std::pair<int, int>>& sizes,
    const StitchConfig& config = StitchConfig());

ArgbImage compositeCpu(
    const std::vector<ArgbImage>& frames,
    const std::vector<Affine>& transforms,
    const CanvasPlan& canvas,
    const StitchConfig& config,
    ProgressFn progress = nullptr,
    CancelFn cancel = nullptr);

StitchPlan planStitch(
    const std::vector<ArgbImage>& frames,
    const StitchConfig& config,
    ProgressFn progress = nullptr,
    CancelFn cancel = nullptr);

StitchResult stitchCpu(
    const std::vector<ArgbImage>& frames,
    const StitchConfig& config,
    ProgressFn progress = nullptr,
    CancelFn cancel = nullptr);

constexpr const char* kErrTooFewFrames = "STITCH_TOO_FEW_FRAMES";
constexpr const char* kErrTooManyFrames = "STITCH_TOO_MANY_FRAMES";
constexpr const char* kErrFrameInvalid = "STITCH_FRAME_INVALID";
constexpr const char* kErrAlignInsufficientFeatures = "STITCH_ALIGN_INSUFFICIENT_FEATURES";
constexpr const char* kErrAlignFewMatches = "STITCH_ALIGN_FEW_MATCHES";
constexpr const char* kErrAlignDegenerate = "STITCH_ALIGN_DEGENERATE";
constexpr const char* kErrAlignLowInliers = "STITCH_ALIGN_LOW_INLIERS";
constexpr const char* kErrAlignLowCorrelation = "STITCH_ALIGN_LOW_CORRELATION";
constexpr const char* kErrAlignmentUntrusted = "STITCH_ALIGNMENT_UNTRUSTED";
constexpr const char* kErrGeometryInvalid = "STITCH_GEOMETRY_INVALID";
constexpr const char* kErrNoMoon = "STITCH_LUNAR_DISK_NOT_FOUND";
constexpr const char* kErrNoStars = "STITCH_STAR_MATCH_INSUFFICIENT";
constexpr const char* kErrScratchIo = "STITCH_SCRATCH_IO_FAILED";
constexpr const char* kErrSessionState = "STITCH_SESSION_UNAVAILABLE";
constexpr const char* kErrExposureOverlap = "STITCH_EXPOSURE_OVERLAP_INVALID";
constexpr const char* kErrBudgetExceeded = "STITCH_BUDGET_EXCEEDED";
constexpr const char* kErrCancelled = "STITCH_CANCELLED";
constexpr const char* kErrConfigInvalid = "STITCH_CONFIG_INVALID";
constexpr const char* kErrInternal = "STITCH_INTERNAL_ERROR";

}
