#include "pb_features.h"

#include <algorithm>
#include <cmath>

namespace pbstitch {
namespace detail {

namespace {

constexpr int kCircle[16][2] = {
    {0, -3}, {1, -3}, {2, -2}, {3, -1}, {3, 0}, {3, 1}, {2, 2}, {1, 3},
    {0, 3},  {-1, 3}, {-2, 2}, {-3, 1}, {-3, 0}, {-3, -1}, {-2, -2}, {-1, -3},
};

constexpr int kBriefRadius = 15;
constexpr int kMargin = 24;
constexpr int kGridCell = 24;
constexpr int kMaxPerCell = 6;
constexpr int kMaxPatternBits = 512;

struct Pattern {
    int ax[kMaxPatternBits]{};
    int ay[kMaxPatternBits]{};
    int bx[kMaxPatternBits]{};
    int by[kMaxPatternBits]{};
};

Pattern makePattern() {
    Pattern p;
    uint64_t state = 0x243F6A8885A308D3ULL;
    auto next = [&state]() {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        return state;
    };
    auto uniform = [&]() { return (next() >> 11) * (1.0 / 9007199254740992.0); };
    auto gaussian = [&]() {
        const double u1 = std::max(uniform(), 1e-12);
        const double u2 = uniform();
        const double r = std::sqrt(-2.0 * std::log(u1));
        return r * std::cos(2.0 * kPi * u2) * 7.0;
    };
    auto quantize = [](double v) {
        return clampi(static_cast<int>(std::lround(v)), -kBriefRadius, kBriefRadius);
    };
    for (int i = 0; i < kMaxPatternBits; ++i) {
        int ax = 0, ay = 0, bx = 0, by = 0;
        do {
            ax = quantize(gaussian());
            ay = quantize(gaussian());
            bx = quantize(gaussian());
            by = quantize(gaussian());
        } while (ax == bx && ay == by);
        p.ax[i] = ax;
        p.ay[i] = ay;
        p.bx[i] = bx;
        p.by[i] = by;
    }
    return p;
}

const Pattern& pattern() {
    static const Pattern p = makePattern();
    return p;
}

struct Candidate {
    int x = 0;
    int y = 0;
    float score = 0.0f;
    float ox = 0.0f;
    float oy = 0.0f;
};

bool fastCornerScore(
    const GrayImage& image,
    int x,
    int y,
    float threshold,
    float* scoreOut) {
    const float c = image.at(x, y);
    float values[16];
    for (int i = 0; i < 16; ++i) values[i] = image.at(x + kCircle[i][0], y + kCircle[i][1]);

    int brightCompass = 0;
    int darkCompass = 0;
    const int compass[4] = {0, 4, 8, 12};
    for (int i = 0; i < 4; ++i) {
        const float v = values[compass[i]];
        if (v > c + threshold) ++brightCompass;
        if (v < c - threshold) ++darkCompass;
    }
    if (brightCompass < 3 && darkCompass < 3) return false;

    float best = 0.0f;
    for (int start = 0; start < 16; ++start) {
        bool allBright = true;
        bool allDark = true;
        float sumBright = 0.0f;
        float sumDark = 0.0f;
        for (int j = 0; j < 9; ++j) {
            const float v = values[(start + j) & 15];
            const float diff = std::fabs(v - c);
            if (v > c + threshold) sumBright += diff;
            else allBright = false;
            if (v < c - threshold) sumDark += diff;
            else allDark = false;
        }
        if (allBright) best = std::max(best, sumBright);
        if (allDark) best = std::max(best, sumDark);
    }
    if (best <= 0.0f) return false;
    *scoreOut = best;
    return true;
}

void subpixelOffset(const GrayImage& image, int x, int y, float threshold, Candidate* candidate) {
    double weight = candidate->score;
    double sumX = 0.0;
    double sumY = 0.0;
    for (int dy = -1; dy <= 1; ++dy) {
        for (int dx = -1; dx <= 1; ++dx) {
            if (dx == 0 && dy == 0) continue;
            float score = 0.0f;
            if (!fastCornerScore(image, x + dx, y + dy, threshold, &score)) continue;
            const double w = score * score;
            weight += w;
            sumX += dx * w;
            sumY += dy * w;
        }
    }
    if (weight > 1e-9) {
        candidate->ox = static_cast<float>(clampd(sumX / weight, -0.5, 0.5));
        candidate->oy = static_cast<float>(clampd(sumY / weight, -0.5, 0.5));
    }
}

float orientationAt(const GrayImage& image, double cx, double cy) {
    double m10 = 0.0;
    double m01 = 0.0;
    for (int dy = -kBriefRadius; dy <= kBriefRadius; ++dy) {
        for (int dx = -kBriefRadius; dx <= kBriefRadius; ++dx) {
            const double w = bilinearGray(image, cx + dx, cy + dy);
            m10 += dx * w;
            m01 += dy * w;
        }
    }
    if (m10 == 0.0 && m01 == 0.0) return 0.0f;
    return static_cast<float>(std::atan2(m01, m10));
}

void describeAt(
    const GrayImage& image,
    double cx,
    double cy,
    float angle,
    int bits,
    std::array<uint64_t, 8>* desc) {
    const Pattern& p = pattern();
    desc->fill(0);
    const float cs = std::cos(angle);
    const float sn = std::sin(angle);
    for (int i = 0; i < bits; ++i) {
        const float ax = cs * p.ax[i] - sn * p.ay[i];
        const float ay = sn * p.ax[i] + cs * p.ay[i];
        const float bx = cs * p.bx[i] - sn * p.by[i];
        const float by = sn * p.bx[i] + cs * p.by[i];
        const double va = bilinearGray(image, cx + ax, cy + ay);
        const double vb = bilinearGray(image, cx + bx, cy + by);
        if (va < vb) (*desc)[i >> 6] |= (1ULL << (i & 63));
    }
}

std::vector<Candidate> suppressNonMaxima(const std::vector<Candidate>& candidates, int width, int height, int limit) {
    std::vector<Candidate> sorted = candidates;
    std::sort(sorted.begin(), sorted.end(), [](const Candidate& a, const Candidate& b) {
        return a.score > b.score;
    });
    std::vector<Candidate> kept;
    kept.reserve(static_cast<size_t>(std::min<int>(limit, static_cast<int>(sorted.size()))));
    const int gridW = std::max(1, (width + kGridCell - 1) / kGridCell);
    const int gridH = std::max(1, (height + kGridCell - 1) / kGridCell);
    std::vector<int> cellCount(static_cast<size_t>(gridW) * gridH, 0);
    for (const Candidate& candidate : sorted) {
        if (static_cast<int>(kept.size()) >= limit) break;
        bool suppressed = false;
        for (const Candidate& other : kept) {
            if (std::abs(other.x - candidate.x) <= 3 && std::abs(other.y - candidate.y) <= 3) {
                suppressed = true;
                break;
            }
        }
        if (suppressed) continue;
        const int cell = (candidate.y / kGridCell) * gridW + candidate.x / kGridCell;
        if (cellCount[static_cast<size_t>(cell)] >= kMaxPerCell) continue;
        ++cellCount[static_cast<size_t>(cell)];
        kept.push_back(candidate);
    }
    return kept;
}

}

std::vector<Keypoint> detectAndDescribe(const std::vector<GrayImage>& pyramid, const AlignConfig& config) {
    std::vector<Keypoint> keypoints;
    if (pyramid.empty()) return keypoints;
    const int bits = clampi(config.descriptorBytes * 8, 64, kMaxPatternBits);
    const int levelCount = static_cast<int>(pyramid.size());
    const int perLevel = std::max(1, config.maxFeatures / levelCount);
    const float threshold = static_cast<float>(clampi(config.fastThreshold, 1, 255));

    for (int level = 0; level < levelCount; ++level) {
        const GrayImage& image = pyramid[static_cast<size_t>(level)];
        if (image.w <= 2 * kMargin || image.h <= 2 * kMargin) continue;
        const GrayImage blurred = blur3x3(image);
        std::vector<Candidate> candidates;
        for (int y = kMargin; y < image.h - kMargin; ++y) {
            for (int x = kMargin; x < image.w - kMargin; ++x) {
                float score = 0.0f;
                if (fastCornerScore(image, x, y, threshold, &score)) {
                    Candidate candidate{x, y, score, 0.0f, 0.0f};
                    subpixelOffset(image, x, y, threshold, &candidate);
                    candidates.push_back(candidate);
                }
            }
        }
        const std::vector<Candidate> kept = suppressNonMaxima(candidates, image.w, image.h, perLevel);
        const float scale = static_cast<float>(1 << level);
        for (const Candidate& candidate : kept) {
            const double cx = candidate.x + candidate.ox;
            const double cy = candidate.y + candidate.oy;
            Keypoint kp;
            kp.x = static_cast<float>((cx + 0.5) * scale - 0.5);
            kp.y = static_cast<float>((cy + 0.5) * scale - 0.5);
            kp.score = candidate.score;
            kp.level = level;
            kp.angle = orientationAt(blurred, cx, cy);
            describeAt(blurred, cx, cy, kp.angle, bits, &kp.desc);
            keypoints.push_back(kp);
        }
    }
    return keypoints;
}

int descriptorDistance(const Keypoint& a, const Keypoint& b, int words) {
    int distance = 0;
    for (int i = 0; i < words; ++i) distance += popcount64(a.desc[i] ^ b.desc[i]);
    return distance;
}

}
}
