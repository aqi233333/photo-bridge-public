
#include "pbstitch/stitch.h"
#include "pb_stack.h"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

using namespace pbstitch;

namespace {

constexpr double kPi = 3.14159265358979323846;
constexpr double kDeg = kPi / 180.0;

int g_failures = 0;

void checkImpl(bool condition, const char* expr, const char* file, int line) {
    if (!condition) {
        std::fprintf(stderr, "  CHECK failed at %s:%d: %s\n", file, line, expr);
        ++g_failures;
    }
}

#define CHECK(cond) checkImpl((cond), #cond, __FILE__, __LINE__)

double deg(double radians) { return radians / kDeg; }


double hash01(uint64_t v) {
    v ^= v >> 33;
    v *= 0xff51afd7ed558ccdULL;
    v ^= v >> 33;
    v *= 0xc4ceb9fe1a85ec53ULL;
    v ^= v >> 33;
    return static_cast<double>(v >> 11) * (1.0 / 9007199254740992.0);
}

double lattice(int ix, int iy, uint64_t seed) {
    uint64_t v = seed * 0x9E3779B97F4A7C15ULL;
    v += static_cast<uint64_t>(static_cast<int64_t>(ix)) * 0xBF58476D1CE4E5B9ULL;
    v += static_cast<uint64_t>(static_cast<int64_t>(iy)) * 0x94D049BB133111EBULL;
    return hash01(v);
}

double smoothstep(double t) { return t * t * (3.0 - 2.0 * t); }

double valueNoise(double x, double y, uint64_t seed) {
    const double gx = std::floor(x);
    const double gy = std::floor(y);
    const int ix = static_cast<int>(gx);
    const int iy = static_cast<int>(gy);
    const double fx = smoothstep(x - gx);
    const double fy = smoothstep(y - gy);
    const double v00 = lattice(ix, iy, seed);
    const double v10 = lattice(ix + 1, iy, seed);
    const double v01 = lattice(ix, iy + 1, seed);
    const double v11 = lattice(ix + 1, iy + 1, seed);
    const double top = v00 + (v10 - v00) * fx;
    const double bottom = v01 + (v11 - v01) * fx;
    return top + (bottom - top) * fy;
}

ArgbImage makeScene(int width, int height, uint64_t seed) {
    ArgbImage img;
    img.width = width;
    img.height = height;
    img.argb.resize(static_cast<size_t>(width) * height);

    auto shade = [](int gray) {
        const uint32_t r = static_cast<uint32_t>(gray);
        const uint32_t g = static_cast<uint32_t>(std::max(0, std::min(255, gray / 2 + 40)));
        const uint32_t b = static_cast<uint32_t>(std::max(0, std::min(255, 255 - gray / 3)));
        return (0xFFu << 24) | (r << 16) | (g << 8) | b;
    };

    for (int y = 0; y < height; ++y) {
        for (int x = 0; x < width; ++x) {
            const double n = 0.55 * valueNoise(x / 96.0, y / 96.0, seed + 1) +
                             0.30 * valueNoise(x / 29.0, y / 29.0, seed + 2) +
                             0.15 * valueNoise(x / 8.0, y / 8.0, seed + 3);
            const int gray = std::max(0, std::min(255, static_cast<int>(std::lround(25.0 + 205.0 * n))));
            img.argb[static_cast<size_t>(y) * width + x] = shade(gray);
        }
    }

    uint64_t rng = seed * 0x9E3779B97F4A7C15ULL + 12345;
    auto next01 = [&rng]() { return hash01(rng += 0x9E3779B97F4A7C15ULL); };
    const int discCount = std::max(320, width * height / 4375);
    for (int i = 0; i < discCount; ++i) {
        const double cx = next01() * width;
        const double cy = next01() * height;
        const double r = 2.0 + next01() * 11.0;
        const int value = 15 + static_cast<int>(next01() * 230.0);
        const int y0 = std::max(0, static_cast<int>(std::floor(cy - r)));
        const int y1 = std::min(height - 1, static_cast<int>(std::ceil(cy + r)));
        const int x0 = std::max(0, static_cast<int>(std::floor(cx - r)));
        const int x1 = std::min(width - 1, static_cast<int>(std::ceil(cx + r)));
        for (int y = y0; y <= y1; ++y) {
            for (int x = x0; x <= x1; ++x) {
                const double dx = x + 0.5 - cx;
                const double dy = y + 0.5 - cy;
                if (dx * dx + dy * dy <= r * r) {
                    img.argb[static_cast<size_t>(y) * width + x] = shade(value);
                }
            }
        }
    }
    return img;
}

void sampleScene(const ArgbImage& scene, double sx, double sy, int* a, int* r, int* g, int* b) {
    double fx = sx - 0.5;
    double fy = sy - 0.5;
    fx = std::max(0.0, std::min(static_cast<double>(scene.width - 1), fx));
    fy = std::max(0.0, std::min(static_cast<double>(scene.height - 1), fy));
    const int x0 = static_cast<int>(std::floor(fx));
    const int y0 = static_cast<int>(std::floor(fy));
    const int x1 = std::min(scene.width - 1, x0 + 1);
    const int y1 = std::min(scene.height - 1, y0 + 1);
    const double wx = fx - x0;
    const double wy = fy - y0;

    auto at = [&](int x, int y, int channel) {
        const uint32_t p = scene.argb[static_cast<size_t>(y) * scene.width + x];
        return static_cast<int>((p >> (24 - 8 * channel)) & 0xFFu);
    };
    int out[4];
    for (int c = 0; c < 4; ++c) {
        const double v00 = at(x0, y0, c);
        const double v10 = at(x1, y0, c);
        const double v01 = at(x0, y1, c);
        const double v11 = at(x1, y1, c);
        const double top = v00 + (v10 - v00) * wx;
        const double bottom = v01 + (v11 - v01) * wx;
        out[c] = static_cast<int>(std::lround(top + (bottom - top) * wy));
    }
    *a = out[0];
    *r = out[1];
    *g = out[2];
    *b = out[3];
}

Affine viewTransform(double cx, double cy, double theta, double s, int vw, int vh) {
    return Affine::translation(-vw * 0.5, -vh * 0.5)
        .then(Affine::scale(s, s))
        .then(Affine::rotation(theta))
        .then(Affine::translation(cx, cy));
}

ArgbImage renderView(
    const ArgbImage& scene, double cx, double cy, double theta, double s, int vw, int vh) {
    const Affine viewToScene = viewTransform(cx, cy, theta, s, vw, vh);
    ArgbImage out;
    out.width = vw;
    out.height = vh;
    out.argb.resize(static_cast<size_t>(vw) * vh);
    for (int y = 0; y < vh; ++y) {
        for (int x = 0; x < vw; ++x) {
            double sx = 0.0;
            double sy = 0.0;
            viewToScene.map(x + 0.5, y + 0.5, &sx, &sy);
            int a = 0, r = 0, g = 0, b = 0;
            sampleScene(scene, sx, sy, &a, &r, &g, &b);
            out.argb[static_cast<size_t>(y) * vw + x] =
                (static_cast<uint32_t>(a) << 24) | (static_cast<uint32_t>(r) << 16) |
                (static_cast<uint32_t>(g) << 8) | static_cast<uint32_t>(b);
        }
    }
    return out;
}


double maxCornerError(const Affine& est, const Affine& gt, int w, int h) {
    const double corners[4][2] = {
        {0.0, 0.0}, {static_cast<double>(w), 0.0},
        {static_cast<double>(w), static_cast<double>(h)}, {0.0, static_cast<double>(h)}};
    double worst = 0.0;
    for (const auto& pt : corners) {
        double gx = 0.0, gy = 0.0, ex = 0.0, ey = 0.0;
        gt.map(pt[0], pt[1], &gx, &gy);
        est.map(pt[0], pt[1], &ex, &ey);
        worst = std::max(worst, std::hypot(gx - ex, gy - ey));
    }
    return worst;
}

void unpack(uint32_t p, int* a, int* r, int* g, int* b) {
    *a = static_cast<int>((p >> 24) & 0xFFu);
    *r = static_cast<int>((p >> 16) & 0xFFu);
    *g = static_cast<int>((p >> 8) & 0xFFu);
    *b = static_cast<int>(p & 0xFFu);
}

struct ColorError {
    double mean = 0.0;
    int samples = 0;
};

ColorError compareToScene(
    const ArgbImage& stitched,
    const CanvasPlan& canvas,
    const ArgbImage& scene,
    const Affine& view0,
    const std::vector<Affine>& frameToFrame0,
    const std::vector<std::pair<int, int>>& sizes) {
    ColorError err;
    double sum = 0.0;
    for (int y = 0; y < stitched.height; y += 12) {
        for (int x = 0; x < stitched.width; x += 12) {
            const double f0x = x + 0.5 - canvas.offsetX;
            const double f0y = y + 0.5 - canvas.offsetY;
            if (f0x < 8.0 || f0y < 8.0 || f0x > sizes[0].first - 8.0 ||
                f0y > sizes[0].second - 8.0) {
                continue;
            }
            bool covered = true;
            for (size_t i = 1; i < frameToFrame0.size(); ++i) {
                double ux = 0.0, uy = 0.0;
                frameToFrame0[i].inverse().map(f0x, f0y, &ux, &uy);
                if (ux < 8.0 || uy < 8.0 || ux > sizes[i].first - 8.0 ||
                    uy > sizes[i].second - 8.0) {
                    covered = false;
                    break;
                }
            }
            if (!covered) continue;
            double sx = 0.0, sy = 0.0;
            view0.map(f0x, f0y, &sx, &sy);
            int a = 0, r = 0, g = 0, b = 0;
            sampleScene(scene, sx, sy, &a, &r, &g, &b);
            int pa = 0, pr = 0, pg = 0, pb = 0;
            unpack(stitched.argb[static_cast<size_t>(y) * stitched.width + x], &pa, &pr, &pg, &pb);
            sum += (std::abs(pr - r) + std::abs(pg - g) + std::abs(pb - b)) / 3.0;
            ++err.samples;
        }
    }
    err.mean = err.samples > 0 ? sum / err.samples : 0.0;
    return err;
}


void testAffineAlgebra() {
    std::printf("[affine algebra]\n");
    const Affine t = Affine::translation(10.0, -4.0);
    const Affine r = Affine::rotation(30.0 * kDeg);
    const Affine composed = t.then(r);
    double x = 0.0, y = 0.0;
    composed.map(1.0, 2.0, &x, &y);
    const double c = std::cos(30.0 * kDeg);
    const double s = std::sin(30.0 * kDeg);
    const double ex = c * 11.0 + s * 2.0;
    const double ey = s * 11.0 - c * 2.0;
    CHECK(std::abs(x - ex) < 1e-9);
    CHECK(std::abs(y - ey) < 1e-9);

    const Affine inv = composed.inverse();
    double bx = 0.0, by = 0.0;
    inv.map(x, y, &bx, &by);
    CHECK(std::hypot(bx - 1.0, by - 2.0) < 1e-9);
    CHECK(std::abs(composed.determinant() - 1.0) < 1e-9);

    const Affine scaled = Affine::scale(2.0, 0.5);
    CHECK(std::abs(scaled.determinant() - 1.0) < 1e-9);
}

void testPairTranslation() {
    std::printf("[pair: pure translation]\n");
    const ArgbImage scene = makeScene(1400, 1000, 11);
    const ArgbImage a = renderView(scene, 700, 500, 0.0, 1.0, 700, 500);
    const ArgbImage b = renderView(scene, 650, 470, 0.0, 1.0, 700, 500);

    const Affine gt = viewTransform(650, 470, 0.0, 1.0, 700, 500)
                          .then(viewTransform(700, 500, 0.0, 1.0, 700, 500).inverse());
    const AlignResult res = estimateAffine(a, b);
    std::printf("  features=%d/%d matches=%d inliers=%d ratio=%.2f ncc=%.3f err=%.2fpx %s\n",
                res.stats.featuresRef, res.stats.featuresMov, res.stats.matches,
                res.stats.inliers, res.stats.inlierRatio, res.stats.ncc,
                res.ok() ? maxCornerError(res.transform, gt, b.width, b.height) : -1.0,
                res.ok() ? "" : res.code.c_str());
    CHECK(res.ok());
    if (res.ok()) {
        CHECK(maxCornerError(res.transform, gt, b.width, b.height) < 2.0);
        CHECK(res.stats.trusted);
    }
}

void testPairRotation30Scale() {
    std::printf("[pair: rotation 30deg + scale 1.1]\n");
    const ArgbImage scene = makeScene(1400, 1000, 21);
    const ArgbImage a = renderView(scene, 700, 500, 0.0, 1.0, 700, 500);
    const ArgbImage b = renderView(scene, 700, 500, 30.0 * kDeg, 1.1, 600, 560);

    const Affine gt = viewTransform(700, 500, 30.0 * kDeg, 1.1, 600, 560)
                          .then(viewTransform(700, 500, 0.0, 1.0, 700, 500).inverse());
    const AlignResult res = estimateAffine(a, b);
    std::printf("  features=%d/%d matches=%d inliers=%d ratio=%.2f ncc=%.3f err=%.2fpx %s\n",
                res.stats.featuresRef, res.stats.featuresMov, res.stats.matches,
                res.stats.inliers, res.stats.inlierRatio, res.stats.ncc,
                res.ok() ? maxCornerError(res.transform, gt, b.width, b.height) : -1.0,
                res.ok() ? "" : res.code.c_str());
    CHECK(res.ok());
    if (res.ok()) {
        CHECK(maxCornerError(res.transform, gt, b.width, b.height) < 3.0);
        CHECK(res.stats.trusted);
    }
}

void testPairRotation90() {
    std::printf("[pair: rotation 90deg, landscape vs portrait]\n");
    const ArgbImage scene = makeScene(1400, 1000, 31);
    const ArgbImage a = renderView(scene, 700, 500, 0.0, 1.0, 700, 500);
    const ArgbImage b = renderView(scene, 700, 500, 90.0 * kDeg, 0.9, 450, 630);

    const Affine gt = viewTransform(700, 500, 90.0 * kDeg, 0.9, 450, 630)
                          .then(viewTransform(700, 500, 0.0, 1.0, 700, 500).inverse());
    const AlignResult res = estimateAffine(a, b);
    std::printf("  features=%d/%d matches=%d inliers=%d ratio=%.2f ncc=%.3f err=%.2fpx %s\n",
                res.stats.featuresRef, res.stats.featuresMov, res.stats.matches,
                res.stats.inliers, res.stats.inlierRatio, res.stats.ncc,
                res.ok() ? maxCornerError(res.transform, gt, b.width, b.height) : -1.0,
                res.ok() ? "" : res.code.c_str());
    CHECK(res.ok());
    if (res.ok()) {
        CHECK(maxCornerError(res.transform, gt, b.width, b.height) < 3.0);
        const double turn = std::fabs(deg(std::atan2(res.transform.b, res.transform.a)));
        CHECK(turn > 85.0);
        CHECK(turn < 95.0);
    }
}

void testRejectUnrelated() {
    std::printf("[pair: unrelated images are refused]\n");
    const ArgbImage sceneA = makeScene(1400, 1000, 41);
    const ArgbImage sceneB = makeScene(1400, 1000, 42);
    const ArgbImage a = renderView(sceneA, 700, 500, 0.0, 1.0, 700, 500);
    const ArgbImage b = renderView(sceneB, 700, 500, 0.0, 1.0, 700, 500);
    const AlignResult res = estimateAffine(a, b);
    std::printf("  matches=%d inliers=%d ratio=%.2f ncc=%.3f code=%s\n",
                res.stats.matches, res.stats.inliers, res.stats.inlierRatio,
                res.stats.ncc, res.ok() ? "<accepted>" : res.code.c_str());
    CHECK(!res.ok());
}

void testStitchThreeViews() {
    std::printf("[stitch: 3 views, mixed rotation/scale/orientation]\n");
    const ArgbImage scene = makeScene(1400, 1000, 51);
    const double thetaA = 0.0;
    const double thetaB = 20.0 * kDeg;
    const double thetaC = 90.0 * kDeg;
    const int wA = 700, hA = 500;
    const int wB = 640, hB = 520;
    const int wC = 560, hC = 600;
    const Affine viewA = viewTransform(700, 500, thetaA, 1.0, wA, hA);
    const Affine viewB = viewTransform(690, 510, thetaB, 0.95, wB, hB);
    const Affine viewC = viewTransform(680, 520, thetaC, 0.9, wC, hC);
    const std::vector<ArgbImage> frames = {
        renderView(scene, 700, 500, thetaA, 1.0, wA, hA),
        renderView(scene, 690, 510, thetaB, 0.95, wB, hB),
        renderView(scene, 680, 520, thetaC, 0.9, wC, hC),
    };
    const std::vector<Affine> gtTransforms = {
        Affine::identity(),
        viewB.then(viewA.inverse()),
        viewC.then(viewA.inverse()),
    };
    const std::vector<std::pair<int, int>> sizes = {
        {wA, hA}, {wB, hB}, {wC, hC}};

    StitchConfig config;
    config.workingLongEdge = 2048;
    const StitchResult result = stitchCpu(frames, config);
    if (!result.ok()) {
        std::printf("  FAILED code=%s msg=%s\n", result.code.c_str(), result.message.c_str());
        CHECK(false);
        return;
    }

    const CanvasPlan gtCanvas = planCanvas(gtTransforms, sizes, config);
    std::printf("  canvas=%dx%d gt=%dx%d  offset=(%.1f,%.1f) gt=(%.1f,%.1f)\n",
                result.image.width, result.image.height, gtCanvas.width, gtCanvas.height,
                result.diagnostics.canvas.offsetX, result.diagnostics.canvas.offsetY,
                gtCanvas.offsetX, gtCanvas.offsetY);
    for (size_t i = 1; i < result.diagnostics.transforms.size(); ++i) {
        const double err = maxCornerError(
            result.diagnostics.transforms[i], gtTransforms[i], sizes[i].first, sizes[i].second);
        std::printf("  frame %zu corner error %.2fpx\n", i, err);
        CHECK(err < 4.0);
    }
    CHECK(std::abs(result.image.width - gtCanvas.width) <= 2);
    CHECK(std::abs(result.image.height - gtCanvas.height) <= 2);
    CHECK(std::abs(result.diagnostics.canvas.offsetX - gtCanvas.offsetX) <= 2.0);
    CHECK(std::abs(result.diagnostics.canvas.offsetY - gtCanvas.offsetY) <= 2.0);

    const ColorError err = compareToScene(
        result.image, result.diagnostics.canvas, scene, viewA, gtTransforms, sizes);
    std::printf("  color vs scene: mean=%.2f over %d samples\n", err.mean, err.samples);
    CHECK(err.samples > 100);
    CHECK(err.mean < 10.0);
}

void testStitchEightViews() {
    std::printf("[stitch: 8 views, chained drift]\n");
    const ArgbImage scene = makeScene(3200, 1400, 53);
    constexpr int kCount = 8;
    const int w = 620;
    const int h = 460;
    std::vector<ArgbImage> frames;
    std::vector<Affine> views;
    std::vector<std::pair<int, int>> sizes;
    for (int i = 0; i < kCount; ++i) {
        const double cx = 500.0 + i * 260.0;
        const double cy = 700.0 + (i % 2 == 0 ? 4.0 : -4.0);
        const double theta = (i % 2 == 0 ? 1.0 : -1.0) * (0.35 * i) * kDeg;
        const double scale = 1.0 + 0.004 * i;
        views.push_back(viewTransform(cx, cy, theta, scale, w, h));
        frames.push_back(renderView(scene, cx, cy, theta, scale, w, h));
        sizes.push_back({w, h});
    }
    std::vector<Affine> gtTransforms;
    for (int i = 0; i < kCount; ++i) {
        gtTransforms.push_back(views[i].then(views[0].inverse()));
    }

    StitchConfig config;
    config.workingLongEdge = 4096;
    config.maxFrames = 8;
    for (int i = 1; i < kCount; ++i) {
        const AlignResult pair = estimateAffine(frames[i - 1], frames[i], config.align);
        std::printf("  pair %d->%d feats=%d/%d matches=%d inliers=%d ratio=%.2f ncc=%.3f code=%s\n",
                    i, i - 1, pair.stats.featuresRef, pair.stats.featuresMov,
                    pair.stats.matches, pair.stats.inliers, pair.stats.inlierRatio,
                    pair.stats.ncc, pair.ok() ? "<accepted>" : pair.code.c_str());
    }
    const StitchResult result = stitchCpu(frames, config);
    if (!result.ok()) {
        std::printf("  FAILED code=%s msg=%s\n", result.code.c_str(), result.message.c_str());
        CHECK(false);
        return;
    }

    const CanvasPlan gtCanvas = planCanvas(gtTransforms, sizes, config);
    std::printf("  canvas=%dx%d gt=%dx%d\n",
                result.image.width, result.image.height, gtCanvas.width, gtCanvas.height);
    double worst = 0.0;
    for (size_t i = 1; i < result.diagnostics.transforms.size(); ++i) {
        const double err = maxCornerError(
            result.diagnostics.transforms[i], gtTransforms[i], sizes[i].first, sizes[i].second);
        std::printf("  frame %zu corner error %.2fpx\n", i, err);
        worst = std::max(worst, err);
    }
    std::printf("  worst corner error %.2fpx\n", worst);
    CHECK(worst < 9.0);
    CHECK(std::abs(result.image.width - gtCanvas.width) <= 6);
    CHECK(std::abs(result.image.height - gtCanvas.height) <= 6);
}

void testOriginalResolutionOutput() {
    std::printf("[pipeline: alignment at working resolution, output at original size]\n");
    const ArgbImage scene = makeScene(2400, 1600, 55);
    const int w = 1200;
    const int h = 900;
    const Affine viewA = viewTransform(600, 450, 0.0, 1.0, w, h);
    const Affine viewB = viewTransform(660, 450, 0.0, 1.0, w, h);
    const std::vector<ArgbImage> frames = {
        renderView(scene, 600, 450, 0.0, 1.0, w, h),
        renderView(scene, 660, 450, 0.0, 1.0, w, h),
    };
    const std::vector<Affine> gtTransforms = {
        Affine::identity(),
        viewB.then(viewA.inverse()),
    };
    const std::vector<std::pair<int, int>> sizes = {{w, h}, {w, h}};

    StitchConfig config;
    config.workingLongEdge = 600;
    const StitchResult result = stitchCpu(frames, config);
    if (!result.ok()) {
        std::printf("  FAILED code=%s msg=%s\n", result.code.c_str(), result.message.c_str());
        CHECK(false);
        return;
    }

    const CanvasPlan gtCanvas = planCanvas(gtTransforms, sizes, config);
    std::printf("  canvas=%dx%d gt=%dx%d working=%dx%d tx=%.3f\n",
                result.image.width, result.image.height, gtCanvas.width, gtCanvas.height,
                result.diagnostics.workingWidth, result.diagnostics.workingHeight,
                result.diagnostics.transforms[1].tx);
    CHECK(result.diagnostics.workingWidth == 600);
    CHECK(result.diagnostics.workingHeight == 450);
    CHECK(std::abs(result.image.width - gtCanvas.width) <= 2);
    CHECK(std::abs(result.image.height - gtCanvas.height) <= 2);
    CHECK(std::abs(result.diagnostics.transforms[1].tx - 60.0) <= 2.0);
    CHECK(std::abs(result.diagnostics.transforms[1].ty) <= 2.0);
    const double corner = maxCornerError(
        result.diagnostics.transforms[1], gtTransforms[1], w, h);
    std::printf("  frame 1 corner error %.2fpx (original coords)\n", corner);
    CHECK(corner < 3.0);

    const ColorError err = compareToScene(
        result.image, result.diagnostics.canvas, scene, viewA, gtTransforms, sizes);
    std::printf("  color vs scene: mean=%.2f over %d samples\n", err.mean, err.samples);
    CHECK(err.samples > 100);
    CHECK(err.mean < 10.0);
}

void testFillOnRotatedSingleFrame() {
    std::printf("[canvas: rotated frame leaves fill color]\n");
    const ArgbImage scene = makeScene(1000, 900, 61);
    const ArgbImage frame = renderView(scene, 500, 450, 37.0 * kDeg, 1.0, 400, 300);
    const std::vector<ArgbImage> frames = {frame};
    const std::vector<Affine> transforms = {Affine::rotation(37.0 * kDeg)};
    const std::vector<std::pair<int, int>> sizes = {{400, 300}};

    StitchConfig config;
    config.fillArgb = 0xFFFF00FFu;
    const CanvasPlan canvas = planCanvas(transforms, sizes, config);
    CHECK(canvas.width > 400);
    CHECK(canvas.height > 300);
    const ArgbImage out = compositeCpu(frames, transforms, canvas, config);
    CHECK(out.width == canvas.width && out.height == canvas.height);

    const uint32_t corner = out.argb[0];
    const uint32_t center =
        out.argb[static_cast<size_t>(out.height / 2) * out.width + out.width / 2];
    std::printf("  corner=0x%08X center=0x%08X\n", corner, center);
    CHECK(corner == config.fillArgb);
    CHECK(center != config.fillArgb);
}

void testKnownOffsetsAndSeam() {
    std::printf("[canvas + composite: known integer translation]\n");
    const ArgbImage scene = makeScene(1000, 800, 71);
    const ArgbImage a = renderView(scene, 500, 400, 0.0, 1.0, 700, 500);
    const ArgbImage b = a;
    const std::vector<ArgbImage> frames = {a, b};
    const std::vector<Affine> transforms = {Affine::identity(), Affine::translation(250.0, 0.0)};
    const std::vector<std::pair<int, int>> sizes = {{700, 500}, {700, 500}};

    StitchConfig config;
    const CanvasPlan canvas = planCanvas(transforms, sizes, config);
    CHECK(canvas.width == 950);
    CHECK(canvas.height == 500);
    CHECK(canvas.offsetX == 0.0);
    CHECK(canvas.offsetY == 0.0);

    const ArgbImage out = compositeCpu(frames, transforms, canvas, config);
    CHECK(out.width == 950 && out.height == 500);

    const struct {
        int x, y;
    } probes[] = {{100, 100}, {900, 400}, {80, 250}};
    for (const auto& p : probes) {
        uint32_t expected = 0;
        if (p.x < 700) {
            expected = a.argb[static_cast<size_t>(p.y) * 700 + p.x];
        } else {
            expected = b.argb[static_cast<size_t>(p.y) * 700 + (p.x - 250)];
        }
        int ea = 0, er = 0, eg = 0, eb = 0, oa = 0, orr = 0, og = 0, ob = 0;
        unpack(expected, &ea, &er, &eg, &eb);
        unpack(out.argb[static_cast<size_t>(p.y) * 950 + p.x], &oa, &orr, &og, &ob);
        const int diff = (std::abs(er - orr) + std::abs(eg - og) + std::abs(eb - ob)) / 3;
        CHECK(diff <= 2);
    }
}

void testCancel() {
    std::printf("[pipeline: cancellation]\n");
    const ArgbImage scene = makeScene(1200, 900, 81);
    const std::vector<ArgbImage> frames = {
        renderView(scene, 600, 450, 0.0, 1.0, 600, 400),
        renderView(scene, 620, 460, 10.0 * kDeg, 1.0, 600, 400),
    };
    const StitchResult result = stitchCpu(frames, StitchConfig(), nullptr, [] { return true; });
    std::printf("  code=%s\n", result.code.c_str());
    CHECK(result.code == kErrCancelled);
}

void testBudget() {
    std::printf("[pipeline: output budget]\n");
    const ArgbImage scene = makeScene(1200, 900, 91);
    const std::vector<ArgbImage> frames = {
        renderView(scene, 600, 450, 0.0, 1.0, 600, 400),
        renderView(scene, 620, 460, 20.0 * kDeg, 1.0, 600, 400),
    };
    StitchConfig config;
    config.maxOutputPixels = 1000;
    const StitchResult result = stitchCpu(frames, config);
    std::printf("  code=%s msg=%s\n", result.code.c_str(), result.message.c_str());
    CHECK(result.code == kErrBudgetExceeded);
}

void testFocusPlanesAndTileContinuity() {
    ArgbImage left{512, 256, std::vector<uint32_t>(512*256, 0xff808080u)};
    auto right = left;
    for (int y = 0; y < 256; ++y) {
        for (int x = 0; x < 512; ++x) {
            auto& frame = x < 256 ? left : right;
            frame.argb[y*512+x] = (x/5+y/5)%2 ? 0xffeeeeeeu : 0xff222222u;
        }
    }
    StitchConfig config;
    config.mode = StitchMode::FocusStack;
    auto out = compositeCpu({left, right}, {Affine{}, Affine{}}, {512,256,0,0,true,0}, config);
    for (int x : {120, 380}) {
        const auto& sharp = x < 256 ? left : right;
        CHECK(out.argb[128*512+x] == sharp.argb[128*512+x]);
    }
    ArgbImage tile{301, 231, {}};
    for (int y = 11; y < 242; ++y) {
        auto row = left.argb.begin() + y*512 + 107;
        tile.argb.insert(tile.argb.end(), row, row+301);
    }
    const auto full = detail::focusMap(left, 0, 0, {});
    const auto part = detail::focusMap(tile, 107, 11, {});
    for (int j = 12; j < 17; ++j)
        for (int i = 12; i < 26; ++i)
            CHECK(full.at(i+107/8, j+11/8) == part.at(i,j));
}

void testStackRegistrationAndFusion() {
    const auto scene = makeScene(800, 600, 87);
    const std::vector<ArgbImage> frames = {
        renderView(scene, 400, 300, 0, 1, 512, 384),
        renderView(scene, 404, 297, 0, 1, 512, 384)};
    for (auto mode : {StitchMode::MultiExposure, StitchMode::FocusStack, StitchMode::PixelShift}) {
        StitchConfig config;
        config.mode = mode;
        const auto result = stitchCpu(frames, config);
        CHECK(result.ok());
        if (!result.ok()) continue;
        const auto& transforms = result.diagnostics.transforms;
        double ax, ay, bx, by;
        transforms[0].map(256, 192, &ax, &ay);
        transforms[1].map(252, 195, &bx, &by);
        CHECK(std::hypot(ax - bx, ay - by) < 0.25);
        const auto& ref = frames[result.diagnostics.canvas.referenceIndex];
        CHECK(result.image.argb.size() == ref.argb.size());
        if (result.image.argb.size() != ref.argb.size()) continue;
        double error = 0;
        for (size_t i = 0; i < ref.argb.size(); ++i) {
            for (int shift : {0, 8, 16}) {
                error += std::abs(int((ref.argb[i] >> shift) & 255) -
                                  int((result.image.argb[i] >> shift) & 255));
            }
        }
        CHECK(error / (3 * ref.argb.size()) < 2);
    }
}

void testTooFewFrames() {
    std::printf("[pipeline: too few frames]\n");
    const ArgbImage scene = makeScene(400, 400, 101);
    const std::vector<ArgbImage> frames = {renderView(scene, 200, 200, 0.0, 1.0, 300, 300)};
    const StitchResult result = stitchCpu(frames, StitchConfig());
    CHECK(result.code == kErrTooFewFrames);
}

}

int main() {
    testAffineAlgebra();
    testPairTranslation();
    testPairRotation30Scale();
    testPairRotation90();
    testRejectUnrelated();
    testStitchThreeViews();
    testStitchEightViews();
    testOriginalResolutionOutput();
    testFillOnRotatedSingleFrame();
    testKnownOffsetsAndSeam();
    testCancel();
    testBudget();
    testFocusPlanesAndTileContinuity();
    testStackRegistrationAndFusion();
    testTooFewFrames();

    if (g_failures == 0) {
        std::printf("ALL TESTS PASSED\n");
        return 0;
    }
    std::printf("%d CHECK(S) FAILED\n", g_failures);
    return 1;
}
