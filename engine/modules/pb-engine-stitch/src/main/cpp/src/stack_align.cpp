#include "pb_stack.h"

#include "pb_ransac.h"
#include "pb_astro.h"

#include <complex>

namespace pbstitch::detail {
namespace {

constexpr int kPatchRadius = 6;

void checkCancelled(const CancelFn& cancel) {
    if (cancel && cancel()) throw std::runtime_error(kErrCancelled);
}

struct Correlation {
    double sumA = 0, sumB = 0, sumAB = 0, sumAA = 0, sumBB = 0;
    int count = 0;

    void add(double a, double b) {
        sumA += a;
        sumB += b;
        sumAA += a * a;
        sumAB += a * b;
        sumBB += b * b;
        ++count;
    }

    double score(int minCount) const {
        if (count < minCount) return -1;
        const double a = sumAA - sumA * sumA / count;
        const double b = sumBB - sumB * sumB / count;
        if (std::min(a, b) < 6.0 * count) return -1;
        return (sumAB - sumA * sumB / count) / std::sqrt(a * b);
    }
};

double shiftedCorrelation(const GrayImage& reference, const GrayImage& moving, int dx, int dy) {
    const int left = std::max(2, 2 - dx);
    const int top = std::max(2, 2 - dy);
    const int right = std::min(reference.w - 2, moving.w - 2 - dx);
    const int bottom = std::min(reference.h - 2, moving.h - 2 - dy);
    if (right - left < reference.w / 2 || bottom - top < reference.h / 2) return -1;
    Correlation correlation;
    for (int y = top; y < bottom; y += 2) {
        for (int x = left; x < right; x += 2) {
            const float a = reference.at(x, y);
            const float b = moving.at(x + dx, y + dy);
            if (a > 5 && a < 249 && b > 5 && b < 249) correlation.add(a, b);
        }
    }
    return correlation.score(48);
}

std::optional<Affine> coarseTranslation(const ArgbImage& reference, const ArgbImage& moving,
                                        const CancelFn& cancel) {
    const auto a = buildPyramid(toGray(reference), 9);
    const auto b = buildPyramid(toGray(moving), 9);
    const int last = static_cast<int>(std::min(a.size(), b.size())) - 1;
    int tx = 0, ty = 0;
    for (int level = last; level >= 0; --level) {
        const int radius = level == last ? std::min(24, std::min(a[level].w, a[level].h) / 3) : 2;
        const int centerX = tx * 2, centerY = ty * 2;
        double best = -1;
        for (int y = centerY - radius; y <= centerY + radius; ++y) {
            checkCancelled(cancel);
            for (int x = centerX - radius; x <= centerX + radius; ++x) {
                const double score = shiftedCorrelation(a[level], b[level], x, y);
                if (score > best) {
                    best = score;
                    tx = x;
                    ty = y;
                }
            }
        }
        if (best < 0.4) return std::nullopt;
    }
    return Affine::translation(-tx, -ty);
}

float grayAt(const ArgbImage& frame, int x, int y) {
    const uint32_t p = frame.argb[size_t(y) * frame.width + x];
    return (p >> 24) < 200 ? -1.f : luma(p);
}

double graySample(const ArgbImage& frame, double x, double y) {
    x -= 0.5;
    y -= 0.5;
    if (x < 0 || y < 0 || x >= frame.width - 1 || y >= frame.height - 1) return -1;
    const int ix = int(x), iy = int(y);
    const double a = grayAt(frame, ix, iy), b = grayAt(frame, ix + 1, iy);
    const double c = grayAt(frame, ix, iy + 1), d = grayAt(frame, ix + 1, iy + 1);
    if (std::min({a, b, c, d}) < 0) return -1;
    const double fx = x - ix, fy = y - iy;
    return (a + (b - a) * fx) * (1 - fy) + (c + (d - c) * fx) * fy;
}

template <class Sample>
double alignmentLuma(double x, double y, int spacing, const Sample& sample) {
    if (spacing == 0) return sample(x, y);
    double sum = 0;
    for (int dy : {-spacing, 0, spacing}) {
        for (int dx : {-spacing, 0, spacing}) {
            const double value = sample(x + dx, y + dy);
            if (value < 0) return -1;
            sum += value * (dx == 0 ? 2 : 1) * (dy == 0 ? 2 : 1);
        }
    }
    return sum / 16.0;
}

struct PatchSample {
    Pt predicted;
    float reference;
};

std::vector<PatchSample> patch(const ArgbImage& reference, const Affine& inverse, int x, int y, int spacing, int stride) {
    std::vector<PatchSample> samples;
    samples.reserve((kPatchRadius * 2 + 1) * (kPatchRadius * 2 + 1));
    for (int v = -kPatchRadius; v <= kPatchRadius; ++v) {
        for (int u = -kPatchRadius; u <= kPatchRadius; ++u) {
            const float value = float(alignmentLuma(x + stride*u, y + stride*v, spacing, [&](double sx, double sy) {
                if (sx < 0 || sy < 0 || sx >= reference.width || sy >= reference.height) return -1.f;
                return grayAt(reference, int(sx), int(sy));
            }));
            if (value <= 5 || value >= 249) continue;
            Pt p;
            inverse.map(x + stride*u + 0.5, y + stride*v + 0.5, &p.x, &p.y);
            samples.push_back({p, value});
        }
    }
    return samples;
}

double patchScore(const std::vector<PatchSample>& samples, const ArgbImage& moving, Pt offset, int spacing) {
    Correlation correlation;
    for (const auto& sample : samples) {
        const double v = alignmentLuma(sample.predicted.x + offset.x, sample.predicted.y + offset.y, spacing,
                                       [&](double x, double y) { return graySample(moving, x, y); });
        if (v > 5 && v < 249) correlation.add(sample.reference, v);
    }
    if (correlation.count * 4 < int(samples.size()) * 3) return -1;
    return correlation.score(64);
}

std::optional<Pt> matchPatch(const std::vector<PatchSample>& samples, const ArgbImage& moving,
                             int searchRadius, double minimumScore, int spacing) {
    Pt best{};
    double score = -1;
    for (double step : {1.0, 0.5, 0.25, 0.125, 0.0625, 0.03125}) {
        const Pt center = best;
        const int radius = step == 1.0 ? searchRadius : 1;
        for (int y = -radius; y <= radius; ++y) {
            for (int x = -radius; x <= radius; ++x) {
                if (step < 1.0 && x == 0 && y == 0) continue;
                const Pt offset{center.x + x * step, center.y + y * step};
                const double candidate = patchScore(samples, moving, offset, spacing);
                if (candidate > score) {
                    score = candidate;
                    best = offset;
                }
            }
        }
    }
    if (score < minimumScore || std::max(std::abs(best.x), std::abs(best.y)) >= searchRadius + 0.5) {
        return std::nullopt;
    }
    return best;
}

std::optional<Affine> refine(const ArgbImage& reference, const ArgbImage& moving, Affine initial,
                             int searchRadius, const StitchConfig& config, AlignStats& stats,
                             const CancelFn& cancel, std::optional<std::pair<Pt, double>> disk = std::nullopt) {
    const Affine inverse = initial.inverse();
    std::vector<Pt> src, dst;
    int tested = 0;
    const int stride = disk ? std::clamp(int(std::round(disk->second / 120)), 1, 12) : 1;
    const double tolerance = std::clamp(stride / 4.0, 1.0, 3.0);
    const int cells = stride > 1 ? 16 : 12;
    const Pt midpoint = disk ? disk->first : Pt{reference.width * 0.5, reference.height * 0.5};
    const double rx = disk ? disk->second : reference.width * 0.5;
    const double ry = disk ? disk->second : reference.height * 0.5;
    for (int v = 0; v < cells; ++v) {
        checkCancelled(cancel);
        for (int u = 0; u < cells; ++u) {
            const double gridX = (2 * u + 1.0) / cells - 1.0;
            const double gridY = (2 * v + 1.0) / cells - 1.0;
            if (disk && gridX * gridX + gridY * gridY > 0.82) continue;
            const int x = int(midpoint.x + rx * gridX);
            const int y = int(midpoint.y + ry * gridY);
            if (x < kPatchRadius || y < kPatchRadius ||
                x >= reference.width - kPatchRadius || y >= reference.height - kPatchRadius) continue;
            ++tested;
            const bool focus = config.mode == StitchMode::FocusStack;
            const int spacing = focus ? 3 : (disk || config.mode == StitchMode::PixelShift) ? 1 : 0;
            const auto samples = patch(reference, inverse, x, y, spacing, stride);
            const auto offset = matchPatch(samples, moving, searchRadius, focus ? 0.75 : 0.79, spacing);
            if (!offset) continue;
            Pt from;
            inverse.map(x + 0.5, y + 0.5, &from.x, &from.y);
            src.push_back({from.x + offset->x, from.y + offset->y});
            dst.push_back({x + 0.5, y + 0.5});
        }
    }
    stats.matches = static_cast<int>(src.size());
    stats.inliers = 0;
    stats.inlierRatio = 0;
    stats.refinementRms = -1;
    const bool pixelShift = config.mode == StitchMode::PixelShift;
    const auto fit = ransacAffine(src, dst, config.align, pixelShift ? 0.30 : 0.40 * tolerance);
    if (!fit || tested == 0) return std::nullopt;
    stats.inliers = static_cast<int>(fit->inliers.size());
    stats.inlierRatio = double(fit->inliers.size()) / tested;
    if (stats.inlierRatio < 0.15 || stats.inliers < std::max(6, config.align.minInliers)) return std::nullopt;

    std::array<bool, 4> quadrants{};
    double squared = 0.0;
    for (int i : fit->inliers) {
        Pt mapped;
        fit->model.map(src[i].x, src[i].y, &mapped.x, &mapped.y);
        const double dx = mapped.x - dst[i].x;
        const double dy = mapped.y - dst[i].y;
        squared += dx * dx + dy * dy;
        quadrants[(dst[i].x >= midpoint.x) + 2 * (dst[i].y >= midpoint.y)] = true;
    }
    const double rms = std::sqrt(squared / fit->inliers.size());
    stats.refinementRms = rms;
    const double limit = pixelShift ? 0.2 : 0.3 * tolerance;
    if (rms > limit || std::count(quadrants.begin(), quadrants.end(), true) < 3 ||
        fit->model.determinant() < 0.5 || fit->model.determinant() > 2.0) return std::nullopt;
    stats.trusted = true;
    return fit->model;
}

class PhasePatches {
public:
    PhasePatches(int size, bool focus)
        : size_(size), roots_(size), reversals_(size), window_(size),
          radius_(focus ? 8 : 5), floor_(focus ? 0.025 : (size == 32 ? 1.0 : 4.0)),
          minimumPeak_(focus ? 0.11 : 0.15), kernel_(2 * radius_ + 1),
          horizontal_(size * (size + 2 * radius_)), a_(size * size), b_(size * size), column_(size) {
        const double pi = std::acos(-1.0);
        for (int i = 0; i < size_; ++i) {
            roots_[i] = std::polar(1.0, -2 * pi * i / size_);
            window_[i] = 0.5 - 0.5 * std::cos(2 * pi * i / (size_ - 1));
            int reversed = 0;
            for (int n = size_, k = i; n > 1; n /= 2, k /= 2) reversed = 2 * reversed + (k & 1);
            reversals_[i] = reversed;
        }
        const double sigma = focus ? 2.25 : 1.25;
        double total = 0;
        for (int d = -radius_; d <= radius_; ++d) {
            kernel_[d + radius_] = std::exp(-d * d / (2 * sigma * sigma));
            total += kernel_[d + radius_];
        }
        for (double& weight : kernel_) weight /= total;
    }

    struct Evidence {
        int patches = 0;
        std::vector<double> surface;
    };

    int margin() const { return size_ / 2 + radius_; }

    void accumulate(const ArgbImage& ref, const ArgbImage& moving, int x, int y, Evidence& evidence) {
        if (!prepare(ref, x, y, a_) || !prepare(moving, x, y, b_)) return;
        Correlation common;
        for (size_t i = 0; i < a_.size(); ++i) common.add(a_[i].real(), b_[i].real());
        if (common.score(size_ * size_) < 0.45) return;
        apodize(a_);
        apodize(b_);
        fft2(a_, false);
        fft2(b_, false);
        for (size_t i = 0; i < a_.size(); ++i) {
            const auto power = b_[i] * std::conj(a_[i]);
            a_[i] = power / (std::abs(power) + floor_);
        }
        a_[0] = 0;
        fft2(a_, true);
        const auto peak = std::max_element(a_.begin(), a_.end(), [](auto l, auto r) { return l.real() < r.real(); });
        const int offset = int(peak - a_.begin());
        if (distance(offset % size_) > 4 || distance(offset / size_) > 4 ||
            peak->real() < minimumPeak_ * size_ * size_) return;
        if (evidence.surface.empty()) evidence.surface.resize(a_.size());
        for (size_t i = 0; i < a_.size(); ++i) evidence.surface[i] += a_[i].real() / (size_ * size_);
        ++evidence.patches;
    }

    std::optional<Pt> displacement(const Evidence& evidence) const {
        if (evidence.patches < 4) return std::nullopt;
        const auto& surface = evidence.surface;
        const auto peak = std::max_element(surface.begin(), surface.end());
        const int offset = int(peak - surface.begin()), x = offset % size_, y = offset / size_;
        if (distance(x) > 3 || distance(y) > 3) return std::nullopt;
        for (int row = 0; row < size_; ++row) for (int col = 0; col < size_; ++col) {
            if (distance(col - x) <= 2 && distance(row - y) <= 2) continue;
            if (surface[row * size_ + col] > *peak - 0.02 * evidence.patches) return std::nullopt;
        }
        const auto at = [&](int col, int row) {
            return surface[((row + size_) % size_) * size_ + (col + size_) % size_];
        };
        const auto fraction = [&](double left, double right) {
            const double curvature = 2 * (left + right - 2 * *peak);
            return curvature < 0 ? std::clamp((left - right) / curvature, -0.5, 0.5) : 0.0;
        };
        const int dx = x < size_ / 2 ? x : x - size_, dy = y < size_ / 2 ? y : y - size_;
        return Pt{dx + fraction(at(x - 1, y), at(x + 1, y)), dy + fraction(at(x, y - 1), at(x, y + 1))};
    }

private:
    using Complex = std::complex<double>;

    int distance(int d) const {
        const int magnitude = std::abs(d);
        return std::min(magnitude, size_ - magnitude);
    }

    bool prepare(const ArgbImage& frame, int cx, int cy, std::vector<Complex>& values) {
        const int left = cx - size_ / 2, top = cy - size_ / 2;
        for (int y = -radius_; y < size_ + radius_; ++y) for (int x = 0; x < size_; ++x) {
            double sum = 0;
            for (int d = -radius_; d <= radius_; ++d) {
                const float value = grayAt(frame, left + x + d, top + y);
                if (value < 0) return false;
                sum += kernel_[d + radius_] * value;
            }
            horizontal_[(y + radius_) * size_ + x] = sum;
        }
        double sum = 0, squared = 0;
        for (int y = 0; y < size_; ++y) for (int x = 0; x < size_; ++x) {
            double value = 0;
            for (int k = 0; k < int(kernel_.size()); ++k) value += kernel_[k] * horizontal_[(y + k) * size_ + x];
            values[y * size_ + x] = value;
            sum += value;
            squared += value * value;
        }
        const double count = size_ * size_;
        return squared - sum * sum / count >= 6.25 * count;
    }

    void apodize(std::vector<Complex>& values) const {
        double sum = 0;
        for (auto value : values) sum += value.real();
        const double mean = sum / values.size();
        for (int y = 0; y < size_; ++y) for (int x = 0; x < size_; ++x) {
            values[y * size_ + x] = (values[y * size_ + x] - mean) * (window_[y] * window_[x]);
        }
    }

    void fft(Complex* values, bool inverse) const {
        for (int i = 0; i < size_; ++i) {
            if (reversals_[i] > i) std::swap(values[i], values[reversals_[i]]);
        }
        for (int width = 2; width <= size_; width *= 2) {
            const int half = width / 2, stride = size_ / width;
            for (int base = 0; base < size_; base += width) for (int j = 0; j < half; ++j) {
                const auto root = roots_[j * stride];
                const auto even = values[base + j], odd = values[base + j + half] * (inverse ? std::conj(root) : root);
                values[base + j] = even + odd;
                values[base + j + half] = even - odd;
            }
        }
    }

    void fft2(std::vector<Complex>& values, bool inverse) {
        for (int y = 0; y < size_; ++y) fft(values.data() + y * size_, inverse);
        for (int x = 0; x < size_; ++x) {
            for (int y = 0; y < size_; ++y) column_[y] = values[y * size_ + x];
            fft(column_.data(), inverse);
            for (int y = 0; y < size_; ++y) values[y * size_ + x] = column_[y];
        }
    }

    int size_;
    std::vector<Complex> roots_;
    std::vector<int> reversals_;
    std::vector<double> window_;
    int radius_;
    double floor_, minimumPeak_;
    std::vector<double> kernel_, horizontal_;
    std::vector<Complex> a_, b_, column_;
};

std::optional<Affine> phaseTranslation(const ArgbImage& reference, const ArgbImage& moving,
                                       const StitchConfig& config, AlignStats& stats, const CancelFn& cancel) {
    const bool pixelShift = config.mode == StitchMode::PixelShift;
    const bool focus = config.mode == StitchMode::FocusStack;
    const double limit = pixelShift ? 0.2 : 0.3;
    const int size = pixelShift ? 64 : 32;
    PhasePatches registration(size, focus);
    std::array<std::array<PhasePatches::Evidence, 2>, 4> evidence;
    const int step = std::max({2 * registration.margin(), std::min(reference.width, reference.height) / 30,
                               std::max(reference.width, reference.height) / 48});
    int row = 0;
    for (int y = registration.margin(); y + registration.margin() < reference.height; y += step, ++row) {
        checkCancelled(cancel);
        int column = 0;
        for (int x = registration.margin(); x + registration.margin() < reference.width; x += step, ++column) {
            const int quadrant = (x >= reference.width / 2) + 2 * (y >= reference.height / 2);
            registration.accumulate(reference, moving, x, y, evidence[quadrant][(row + column) & 1]);
        }
    }
    std::vector<Pt> shifts;
    for (const auto& quadrant : evidence) {
        const auto fit = registration.displacement(quadrant[0]);
        const auto holdout = registration.displacement(quadrant[1]);
        if (!fit || !holdout) continue;
        if (std::hypot(fit->x - holdout->x, fit->y - holdout->y) > limit) return std::nullopt;
        shifts.push_back(*fit);
        shifts.push_back(*holdout);
    }
    if (shifts.size() < 6) return std::nullopt;
    Pt displacement{};
    for (auto shift : shifts) {
        displacement.x += shift.x / shifts.size();
        displacement.y += shift.y / shifts.size();
    }
    double sum = 0;
    for (auto shift : shifts) {
        const double dx = shift.x - displacement.x, dy = shift.y - displacement.y;
        const double error = dx * dx + dy * dy;
        if (error > limit * limit) return std::nullopt;
        sum += error;
    }
    stats.matches = 8;
    stats.inliers = int(shifts.size());
    stats.inlierRatio = double(shifts.size()) / 8;
    stats.refinementRms = std::sqrt(sum / shifts.size());
    stats.trusted = true;
    return Affine::translation(-displacement.x, -displacement.y);
}


struct ReferenceScore {
    float exposed = 0;
    float luma = 0;
    float detail = 0;
};

ReferenceScore scoreReference(const ArgbImage& frame) {
    ReferenceScore score;
    int total = 0, exposed = 0;
    const int step = std::max(1, std::min(frame.width, frame.height) / 160);
    for (int y = 1; y + 1 < frame.height; y += step) {
        for (int x = 1; x + 1 < frame.width; x += step) {
            const float value = grayAt(frame, x, y);
            ++total;
            if (value <= 5 || value >= 249) continue;
            const float dx = grayAt(frame, x + 1, y) - grayAt(frame, x - 1, y);
            const float dy = grayAt(frame, x, y + 1) - grayAt(frame, x, y - 1);
            score.detail += std::min(1600.f, dx * dx + dy * dy);
            score.luma += value;
            ++exposed;
        }
    }
    score.exposed = float(exposed) / std::max(1, total);
    score.detail /= std::max(1, exposed);
    score.luma /= std::max(1, exposed);
    return score;
}

std::optional<Affine> bracketShift(const ArgbImage& ref, const ArgbImage& moving,
                                   AlignStats& stats, const CancelFn& cancel) {
    std::array<std::vector<PatchSample>, 2> groups;
    const int step = std::max(2, std::max(ref.width, ref.height) / 800);
    for (int y = 10; y < ref.height - 10; y += step) {
        checkCancelled(cancel);
        for (int x = 10; x < ref.width - 10; x += step) {
            float v = grayAt(ref, x, y);
            if (v < 20 || v > 220) continue;
            float dx = grayAt(ref, x+4, y) - grayAt(ref, x-4, y);
            float dy = grayAt(ref, x, y+4) - grayAt(ref, x, y-4);
            if (dx*dx + dy*dy < 400) continue;
            groups[(x/step + y/step) & 1].push_back({{x+0.5, y+0.5}, v});
        }
    }
    std::array<Pt, 2> offsets;
    for (int i = 0; i < 2; ++i) {
        checkCancelled(cancel);
        if (groups[i].size() < 128) return std::nullopt;
        auto shift = matchPatch(groups[i], moving, 5, 0.90, 0);
        if (!shift) return std::nullopt;
        offsets[i] = *shift;
    }
    const auto a = offsets[0], b = offsets[1];
    const double error = std::hypot(a.x-b.x, a.y-b.y);
    if (error > 0.3) return std::nullopt;
    stats.matches = stats.inliers = 2;
    stats.inlierRatio = 1;
    stats.refinementRms = error / 2;
    stats.trusted = true;
    return Affine::translation(-(a.x+b.x)/2, -(a.y+b.y)/2);
}

std::optional<Affine> focusSimilarity(const ArgbImage& ref, const ArgbImage& moving,
                                      AlignStats& stats, const CancelFn& cancel) {
    const int levels = std::max(ref.width, ref.height) > 900 ? 3 : 2;
    const auto a = blur3x3(buildPyramid(toGray(ref), levels).back());
    const auto b = blur3x3(buildPyramid(toGray(moving), levels).back());
    const double radius = std::max(a.w, a.h) * 0.5;
    if (std::min(a.w, a.h) < 64) return std::nullopt;
    std::array<double, 4> params{};
    auto model = [&]() {
        const double scale = 1 + params[2]/radius, rot = params[3]/radius;
        return Affine::translation(-a.w*0.5, -a.h*0.5)
            .then(Affine{scale, -rot, params[0], rot, scale, params[1]})
            .then(Affine::translation(a.w*0.5, a.h*0.5));
    };
    double best = nccOverlap(a, b, Affine::translation(0.5, 0.5), 2);
    for (double step : {8., 4., 2., 1., 0.5, 0.25, 0.125, 0.0625}) {
        checkCancelled(cancel);
        for (int pass = 0; pass < 4; ++pass) {
            bool changed = false;
            for (double& value : params) {
                const double start = value;
                double chosen = start;
                for (int sign : {-1, 1}) {
                    value = start + sign*step;
                    const double score = nccOverlap(a, b, model().then(Affine::translation(0.5, 0.5)), 2);
                    if (score > best) { best = score; chosen = value; }
                }
                value = chosen;
                changed |= chosen != start;
            }
            if (!changed) break;
        }
    }
    if (best < 0.97 || std::hypot(params[0], params[1]) > radius*0.2 ||
        std::hypot(params[2], params[3]) > radius*0.08) return std::nullopt;
    stats.ncc = best;
    const auto fit = model();
    int valid = 0, matched = 0;
    const auto inv = fit.inverse();
    for (int j = 0; j < 6; ++j) for (int i = 0; i < 8; ++i) {
        Correlation c;
        for (int y = j*a.h/6; y < (j+1)*a.h/6; ++y)
            for (int x = i*a.w/8; x < (i+1)*a.w/8; ++x) {
                double u,v;
                inv.map(x+0.5,y+0.5,&u,&v);
                if (u >= 0.5 && v >= 0.5 && u <= b.w-0.5 && v <= b.h-0.5)
                    c.add(a.at(x,y), bilinearGray(b,u-0.5,v-0.5));
            }
        if (c.count < 64 || c.sumAA*c.count-c.sumA*c.sumA < 100.0*c.count*c.count) continue;
        ++valid;
        if (c.score(64) > 0.89) ++matched;
    }
    if (matched < 6 || matched < valid*0.7) return std::nullopt;
    stats.matches = valid;
    stats.inliers = matched;
    stats.inlierRatio = double(matched)/valid;
    stats.trusted = true;
    const double factor = double(ref.width)/a.w;
    return Affine::scale(1/factor,1/factor).then(fit).then(Affine::scale(factor,factor));
}


int chooseReference(const std::vector<ArgbImage>& working, StitchMode mode, const CancelFn& cancel) {
    std::vector<ReferenceScore> scores;
    std::vector<float> lumas;
    for (const auto& frame : working) {
        checkCancelled(cancel);
        scores.push_back(scoreReference(frame));
        if (scores.back().exposed > 0.5 && scores.back().detail > 2) lumas.push_back(scores.back().luma);
    }
    if (lumas.empty()) return -1;
    const auto middle = lumas.begin() + lumas.size() / 2;
    std::nth_element(lumas.begin(), middle, lumas.end());
    int best = -1;
    double bestScore = -1;
    for (int i = 0; i < static_cast<int>(scores.size()); ++i) {
        const auto& candidate = scores[i];
        if (candidate.exposed <= 0.5 || candidate.detail <= 2) continue;
        double score = candidate.exposed * candidate.detail;
        if (mode == StitchMode::MultiExposure) {
            const float offset = (candidate.luma - *middle) / 30.f;
            score /= 1 + offset * offset;
        }
        if (score > bestScore) {
            best = i;
            bestScore = score;
        }
    }
    return best;
}

}

std::optional<Affine> refineAstroDisk(const ArgbImage& reference, const ArgbImage& moving,
                                     const Affine& initial, Pt center, double radius,
                                     const StitchConfig& config, AlignStats& stats, const CancelFn& cancel) {
    const int search = std::clamp(int(std::ceil(radius / 220)), 3, 8);
    return refine(reference, moving, initial, search, config, stats, cancel, std::make_pair(center, radius));
}

StitchPlan planStack(const FrameSource& frames, const std::vector<ArgbImage>& working,
                     double factor, const StitchConfig& config, const ProgressFn& progress,
                     const CancelFn& cancel) {
    StitchPlan plan;
    const int ref = chooseReference(working, config.mode, cancel);
    if (ref < 0) {
        plan.code = kErrAlignInsufficientFeatures;
        plan.message = "no sufficiently exposed, textured reference frame";
        return plan;
    }
    const auto reference = frames.full(ref);
    if (int64_t(reference->width) * reference->height > config.maxOutputPixels) {
        plan.code = kErrBudgetExceeded;
        plan.message = "reference crop exceeds output budget";
        return plan;
    }
    plan.workingWidth = working[ref].width;
    plan.workingHeight = working[ref].height;
    plan.canvas = {reference->width, reference->height, 0, 0, true, ref};
    plan.transforms.resize(frames.count());
    plan.pairs.reserve(frames.count() - 1);
    const int radius = int(std::ceil(std::min(8.0, 2.0 / factor)));
    for (int i = 0; i < static_cast<int>(frames.count()); ++i) {
        if (i == ref) continue;
        checkCancelled(cancel);
        const auto featurePair = estimateAffine(working[ref], working[i], config.align);
        AlignStats stats = featurePair.stats;
        stats.trusted = false;
        const auto moving = frames.full(i);
        const Affine movingToWorking = Affine::scale(double(working[i].width) / moving->width,
                                                    double(working[i].height) / moving->height);
        const Affine referenceToOriginal = Affine::scale(double(reference->width) / working[ref].width,
                                                        double(reference->height) / working[ref].height);
        const auto refineWorking = [&](const Affine& coarse) {
            const auto initial = movingToWorking.then(coarse).then(referenceToOriginal);
            return refine(*reference, *moving, initial, radius, config, stats, cancel);
        };
        auto fit = featurePair.ok() ? refineWorking(featurePair.transform) : std::nullopt;
        if (!fit) {
            const auto translation = coarseTranslation(working[ref], working[i], cancel);
            if (translation) fit = refineWorking(*translation);
        }
        if (!fit && reference->width == moving->width && reference->height == moving->height) {
            fit = phaseTranslation(*reference, *moving, config, stats, cancel);
        }
        if (!fit && reference->width == moving->width && reference->height == moving->height) {
            if (config.mode == StitchMode::MultiExposure)
                fit = bracketShift(*reference, *moving, stats, cancel);
            if (config.mode == StitchMode::FocusStack && working[ref].width == working[i].width &&
                working[ref].height == working[i].height) {
                auto similarity = focusSimilarity(working[ref], working[i], stats, cancel);
                if (similarity) fit = movingToWorking.then(*similarity).then(referenceToOriginal);
            }
        }
        plan.pairs.push_back(stats);
        if (!fit) {
            plan.code = kErrAlignmentUntrusted;
            plan.message = "could not refine frame " + std::to_string(i) +
                           " against reference " + std::to_string(ref) +
                           " (patches=" + std::to_string(stats.matches) +
                           ", inliers=" + std::to_string(stats.inliers) +
                           ", RMS=" + std::to_string(stats.refinementRms) + " px)";
            return plan;
        }
        plan.transforms[i] = *fit;
        if (progress) progress("align", double(plan.pairs.size()) / double(frames.count() - 1));
    }
    return plan;
}

}