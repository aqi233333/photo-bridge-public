#include "gpu_kernels.h"
#include "gpu_resources.h"
#include "pb_pixel_ops.h"
#include "pb_hsl.h"
#include <algorithm>
#include <cmath>
#include <limits>

namespace pb::gpu {
namespace {
void validateTone(const std::vector<double>& values) {
    if (values.size() != TONE_WIRE_SIZE) throw ResourceError("GL_ERROR", "Tone packet must contain TONE_WIRE_SIZE parameters");
    for (size_t i = 0; i < values.size(); ++i) {
        const double value = values[i];
        if (!std::isfinite(value) || (i >= TONE_HSL_SIZE && (value < 0. || value > 1.)))
            throw ResourceError("GL_ERROR", "Invalid tone parameter");
    }
}
void current(const CancelCheck& cancel) { if (cancel) cancel(); }
int rounded(double value) {
    if (std::isnan(value)) throw ResourceError("GL_ERROR", "Cannot quantize a non-finite pixel");
    return static_cast<int>(std::clamp(std::floor(value + .5),
        static_cast<double>(std::numeric_limits<int>::min()), static_cast<double>(std::numeric_limits<int>::max())));
}
double smoothstep(double a, double b, double value) {
    const double t = std::clamp((value - a) / (b - a), 0., 1.);
    return t * t * (3 - 2 * t);
}
uint32_t argb(double r, double g, double b) {
    const auto channel = [](double value) { return static_cast<uint32_t>(rounded(std::clamp(value, 0., 255.))); };
    return 0xff000000U | (channel(r) << 16) | (channel(g) << 8) | channel(b);
}
void validRoi(int rw, int rh, int rx, int ry, int w, int h) {
    if (rw < 1 || rh < 1 || w < 1 || h < 1 || w > 32768 || h > 32768 || rx < 0 || ry < 0 ||
        rw > w || rh > h || rx > w - rw || ry > h - rh) throw ResourceError("GL_ERROR", "Invalid portrait ROI geometry");
}
struct WrinkleGeometry {
    const std::vector<float>& xyz;
    int w, h;
    double fw, fh;
    static constexpr int oval[] = {10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288,
        397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136, 172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109};
    WrinkleGeometry(const std::vector<float>& coordinates, int width, int height) : xyz(coordinates), w(width), h(height), fw(8.), fh(0.) {
        if (xyz.size() != 1434 || w < 1 || h < 1 || w > 32768 || h > 32768) throw ResourceError("GL_ERROR", "Invalid wrinkle landmarks");
        for (float value : xyz) if (!std::isfinite(value) || std::fabs(value) > 16.f) throw ResourceError("GL_ERROR", "Invalid wrinkle landmark coordinate");
        double left = std::numeric_limits<double>::max(), right = -left;
        for (int i : oval) { left = std::min(left, x(i)); right = std::max(right, x(i)); }
        fw = std::max(8., right - left); fh = std::fabs(y(10) - y(152));
    }
    double x(int i) const { return static_cast<double>(xyz[i * 3] * static_cast<float>(w)) - .5; }
    double y(int i) const { return static_cast<double>(xyz[i * 3 + 1] * static_cast<float>(h)) - .5; }
    std::array<int, 4> rectangle(int region) const {
        const int eye = region == 4 ? 159 : 386;
        const double cx = region == 1 ? (x(107) + x(336)) * .5 : x(eye);
        const double cy = region == 1 ? (y(107) + y(336)) * .5 + fh * .02 : y(eye) + fh * .012;
        const double hw = fw * (region == 1 ? .05 : .085), hh = fh * (region == 1 ? .05 : .045);
        return {std::max(0, static_cast<int>(cx - hw)), std::min(w, static_cast<int>(cx + hw + 1)),
            std::max(0, static_cast<int>(cy - hh)), std::min(h, static_cast<int>(cy + hh + 1))};
    }
    std::array<double, 8> band(int region) const {
        const int wing = region == 2 ? 129 : 358, mouth = region == 2 ? 61 : 291;
        const double dx = x(mouth) - x(wing), dy = y(mouth) - y(wing), length = std::hypot(dx, dy) + .001;
        const double half = fw * .035, nx = -dy / length * half, ny = dx / length * half;
        return {x(wing) + nx, y(wing) + ny, x(mouth) + nx, y(mouth) + ny,
            x(mouth) - nx, y(mouth) - ny, x(wing) - nx, y(wing) - ny};
    }
    static bool inside(const std::array<double, 8>& p, double px, double py) {
        bool result = false; int j = 3;
        for (int i = 0; i < 4; ++i) {
            const double xi = p[i * 2], yi = p[i * 2 + 1], xj = p[j * 2], yj = p[j * 2 + 1];
            if ((yi > py) != (yj > py) && px < (xj - xi) * (py - yi) / (yj - yi + 1e-9) + xi) result = !result;
            j = i;
        }
        return result;
    }
    bool hasRegion(int region, const CancelCheck& cancel) const {
        if (region == 2 || region == 3) {
            const auto p = band(region);
            double minY = p[1], maxY = p[1];
            for (int k = 1; k < 4; ++k) { minY = std::min(minY, p[k * 2 + 1]); maxY = std::max(maxY, p[k * 2 + 1]); }
            for (int row = std::max(0, static_cast<int>(minY) - 2); row < std::min(h, static_cast<int>(maxY) + 3); ++row) {
                current(cancel);
                std::array<double, 4> intersections{}; int count = 0, j = 3;
                for (int i = 0; i < 4; ++i) {
                    const double yi = p[i * 2 + 1], yj = p[j * 2 + 1];
                    if ((yi > row) != (yj > row)) intersections[count++] = (p[j * 2] - p[i * 2]) * (row - yi) / (yj - yi + 1e-9) + p[i * 2];
                    j = i;
                }
                std::sort(intersections.begin(), intersections.begin() + count);
                for (int k = 0; k < count; k += 2) {
                    const int start = std::max(0, static_cast<int>(std::floor(intersections[k])));
                    for (int col = start; col <= std::min(w - 1, start + 1); ++col) if (inside(p, col, row)) return true;
                }
            }
            return false;
        }
        if (region == 0) {
            const double top = y(10), brows = (y(105) + y(334)) * .5;
            if (brows - top <= fh * .04) return false;
            const double cx = (x(105) + x(334)) * .5, cy = (top + brows) * .5;
            const double nx = (std::clamp(cx, 0., w - 1.) - cx) / (fw * .4);
            const double ny = (std::clamp(cy, 0., h - 1.) - cy) / ((brows - top) * .42);
            return nx * nx + ny * ny < 1.;
        }
        if (fh <= 0.) return false;
        const auto bounds = rectangle(region);
        return bounds[0] < bounds[1] && bounds[2] < bounds[3];
    }
};

std::vector<float> wrinkleBlur(const std::vector<float>& input, int w, int h, int radius, const CancelCheck& cancel) {
    std::vector<float> tmp(input.size()), out(input.size());
    for (int y = 0; y < h; ++y) {
        if ((y & 31) == 0) current(cancel);
        const size_t row = static_cast<size_t>(y) * w;
        double sum = 0.; int count = 0;
        for (int x = 0; x <= std::min(radius, w - 1); ++x) { sum += input[row + x]; ++count; }
        for (int x = 0; x < w; ++x) {
            tmp[row + x] = static_cast<float>(sum / count);
            const int add = x + radius + 1, remove = x - radius;
            if (add < w) { sum += input[row + add]; ++count; }
            if (remove >= 0) { sum -= input[row + remove]; --count; }
        }
    }
    for (int x = 0; x < w; ++x) {
        if ((x & 31) == 0) current(cancel);
        double sum = 0.; int count = 0;
        for (int y = 0; y <= std::min(radius, h - 1); ++y) { sum += tmp[static_cast<size_t>(y) * w + x]; ++count; }
        for (int y = 0; y < h; ++y) {
            out[static_cast<size_t>(y) * w + x] = static_cast<float>(sum / count);
            const int add = y + radius + 1, remove = y - radius;
            if (add < h) { sum += tmp[static_cast<size_t>(add) * w + x]; ++count; }
            if (remove >= 0) { sum -= tmp[static_cast<size_t>(remove) * w + x]; --count; }
        }
    }
    return out;
}
std::vector<float> wrinkleMaximum(const std::vector<float>& input, int w, int h, int radius, const CancelCheck& cancel) {
    std::vector<float> tmp(input.size()), out(input.size());
    std::vector<int> deque(static_cast<size_t>(std::max(w, h)));
    for (int y = 0; y < h; ++y) {
        if ((y & 31) == 0) current(cancel);
        const size_t row = static_cast<size_t>(y) * w; int head = 0, tail = 0;
        for (int i = 0; i < w; ++i) {
            const float value = input[row + i];
            while (tail > head && input[row + deque[tail - 1]] <= value) --tail;
            deque[tail++] = i; const int p = i - radius;
            if (p >= 0) { while (deque[head] < p - radius) ++head; tmp[row + p] = input[row + deque[head]]; }
        }
        for (int p = std::max(0, w - radius); p < w; ++p) { while (deque[head] < p - radius) ++head; tmp[row + p] = input[row + deque[head]]; }
    }
    for (int x = 0; x < w; ++x) {
        if ((x & 31) == 0) current(cancel);
        int head = 0, tail = 0;
        for (int i = 0; i < h; ++i) {
            const float value = tmp[static_cast<size_t>(i) * w + x];
            while (tail > head && tmp[static_cast<size_t>(deque[tail - 1]) * w + x] <= value) --tail;
            deque[tail++] = i; const int p = i - radius;
            if (p >= 0) { while (deque[head] < p - radius) ++head; out[static_cast<size_t>(p) * w + x] = tmp[static_cast<size_t>(deque[head]) * w + x]; }
        }
        for (int p = std::max(0, h - radius); p < h; ++p) { while (deque[head] < p - radius) ++head; out[static_cast<size_t>(p) * w + x] = tmp[static_cast<size_t>(deque[head]) * w + x]; }
    }
    return out;
}
}

std::vector<float> buildToneTable(const std::vector<double>& values) {
    validateTone(values);
    ::pb::Params parameters;
    parameters.exposure = values[0]; parameters.temperature = values[1]; parameters.tint = values[2];
    parameters.blackPoint = values[3]; parameters.whitePoint = values[4]; parameters.gamma = values[5];
    parameters.contrast = values[6]; parameters.fade = values[13];
    ::pb::ToneLut table;
    table.build(parameters, values.data() + TONE_CURVE_START, CURVE_LUT_SIZE,
                values.data() + TONE_CHANNEL_CURVE_START, CURVE_LUT_SIZE);
    std::vector<float> rgba(TONE_SIZE * 3 * 4, 0.f);
    for (int channel = 0; channel < 3; ++channel) {
        for (int i = 0; i < TONE_SIZE; ++i) {
            const size_t dst = static_cast<size_t>(channel * TONE_SIZE + i) * 4;
            rgba[dst] = table.t[channel][i]; rgba[dst + 3] = 1.f;
        }
    }
    return rgba;
}

HslTable buildHslTable(const std::vector<double>& values) {
    validateTone(values);
    ::pb::HslParams parameters;
    for (int band = 0; band < 8; ++band)
        for (int channel = 0; channel < 3; ++channel) parameters.v[band][channel] = static_cast<float>(values[19 + band * 3 + channel]);
    HslTable result{parameters.active(), std::vector<float>(HSL_SIZE * 4, 1.f)};
    ::pb::HslLut table;
    if (result.active) table.build(parameters);
    for (int i = 0; i < HSL_SIZE; ++i) {
        result.rgba[i * 4] = result.active ? table.dh[i] : 0.f;
        result.rgba[i * 4 + 1] = result.active ? table.ks[i] : 1.f;
        result.rgba[i * 4 + 2] = result.active ? table.kl[i] : 1.f;
    }
    return result;
}

std::optional<DehazePlan> planDehaze(const float* rgba, size_t length, int width, int height,
    double strength, const CancelCheck& cancel) {
    if (strength <= .001 || width < 8 || height < 8) return {};
    const size_t n = static_cast<size_t>(width) * height;
    if (!rgba || n > length / 4) return {};
    std::vector<float> dark(n), tmp(n);
    for (int y = 0; y < height; ++y) {
        if ((y & 31) == 0) current(cancel);
        for (int x = 0; x < width; ++x) {
            const size_t i = static_cast<size_t>(y) * width + x;
            dark[i] = std::min(std::min(rgba[i * 4], rgba[i * 4 + 1]), rgba[i * 4 + 2]);
        }
    }
    for (int y = 0; y < height; ++y) {
        if ((y & 31) == 0) current(cancel);
        for (int x = 0; x < width; ++x) {
            float m = std::numeric_limits<float>::max();
            for (int dx = -1; dx <= 1; ++dx) m = std::min(m, dark[static_cast<size_t>(y) * width + std::clamp(x + dx, 0, width - 1)]);
            tmp[static_cast<size_t>(y) * width + x] = m;
        }
    }
    double sum = 0.;
    for (int y = 0; y < height; ++y) {
        if ((y & 31) == 0) current(cancel);
        const size_t up = static_cast<size_t>(std::max(0, y - 1)) * width;
        const size_t row = static_cast<size_t>(y) * width;
        const size_t down = static_cast<size_t>(std::min(height - 1, y + 1)) * width;
        for (int x = 0; x < width; ++x) {
            dark[row + x] = std::min(std::min(tmp[up + x], tmp[row + x]), tmp[down + x]);
            sum += dark[row + x];
        }
    }
    const float mean = static_cast<float>(sum / n);
    const float gate = std::clamp((mean - .04f) / .30f, 0.f, 1.f);
    const float effective = std::clamp(static_cast<float>(strength) * gate, 0.f, 1.f);
    if (effective < .02f) return {};
    const size_t sample = std::max<size_t>(1, n / 1000);
    std::vector<size_t> heap(sample);
    size_t size = 0;
    for (size_t i = 0; i < n; ++i) {
        if ((i & 4095) == 0) current(cancel);
        if (size < sample) {
            size_t child = size++; heap[child] = i;
            while (child > 0) {
                const size_t parent = (child - 1) / 2;
                if (dark[heap[parent]] <= dark[heap[child]]) break;
                std::swap(heap[parent], heap[child]); child = parent;
            }
        } else if (dark[i] > dark[heap[0]]) {
            heap[0] = i;
            size_t parent = 0;
            while (true) {
                const size_t left = parent * 2 + 1;
                if (left >= size) break;
                const size_t right = left + 1;
                const size_t child = right < size && dark[heap[right]] < dark[heap[left]] ? right : left;
                if (dark[heap[parent]] <= dark[heap[child]]) break;
                std::swap(heap[parent], heap[child]); parent = child;
            }
        }
    }
    double ar = 0., ag = 0., ab = 0.;
    for (size_t i : heap) { ar += rgba[i * 4]; ag += rgba[i * 4 + 1]; ab += rgba[i * 4 + 2]; }
    current(cancel);
    return DehazePlan{std::clamp(static_cast<float>(ar / sample), .04f, 1.f),
        std::clamp(static_cast<float>(ag / sample), .04f, 1.f), std::clamp(static_cast<float>(ab / sample), .04f, 1.f),
        effective, .92f * effective, mean};
}

std::vector<BlemishCandidate> selectBlemishCandidates(const float* rgba, size_t length,
    int width, int height, int offsetX, int offsetY, const CancelCheck& cancel) {
    if (!rgba || width < 1 || height < 1 || offsetX < 0 || offsetY < 0 ||
        offsetX > std::numeric_limits<int>::max() - width || offsetY > std::numeric_limits<int>::max() - height ||
        static_cast<size_t>(width) * height > length / 4) throw ResourceError("GL_ERROR", "Invalid blemish score plane");
    std::vector<BlemishCandidate> candidates;
    for (int y = 0; y < height; ++y) {
        if ((y & 31) == 0) current(cancel);
        for (int x = 0; x < width; ++x) {
            const float score = rgba[(static_cast<size_t>(y) * width + x) * 4];
            if (score > .045f) candidates.push_back({offsetX + x, offsetY + y, score});
        }
    }
    const auto order = [](const BlemishCandidate& a, const BlemishCandidate& b) {
        if (a.score != b.score) return a.score > b.score;
        if (a.y != b.y) return a.y < b.y;
        return a.x < b.x;
    };
    if (candidates.size() > 260) { std::partial_sort(candidates.begin(), candidates.begin() + 260, candidates.end(), order); candidates.resize(260); }
    else std::sort(candidates.begin(), candidates.end(), order);
    current(cancel);
    return candidates;
}

std::vector<uint32_t> repairBlemish(const std::vector<uint32_t>& pixels,
    int roiWidth, int roiHeight, int roiX, int roiY, int imageWidth, int imageHeight,
    const std::vector<float>& skin, const std::vector<uint8_t>& protectLow,
    const std::vector<BlemishPoint>& candidates, double strength, double faceWidth,
    bool corrected, const CancelCheck& cancel) {
    if (roiWidth < 1 || roiHeight < 1 || imageWidth < 1 || imageHeight < 1 || roiX < 0 || roiY < 0 ||
        roiWidth > imageWidth || roiHeight > imageHeight || roiX > imageWidth - roiWidth || roiY > imageHeight - roiHeight ||
        pixels.size() != static_cast<size_t>(roiWidth) * roiHeight || skin.size() != pixels.size() || protectLow.size() != pixels.size() ||
        !std::isfinite(strength) || !std::isfinite(faceWidth)) throw ResourceError("GL_ERROR", "Invalid blemish ROI packet");
    auto output = pixels;
    if (strength <= 0.) return output;
    for (float value : skin) if (!std::isfinite(value)) throw ResourceError("GL_ERROR", "Non-finite skin weight");
    if (5. * faceWidth / 400. > std::min({roiWidth, roiHeight, imageWidth, imageHeight})) return output;
    const int rb = std::max(1, rounded(5. * faceWidth / 400.)), rin = std::max(1, rb - 1);
    std::vector<uint8_t> blocked(pixels.size(), 0);
    for (const auto& point : candidates) {
        current(cancel);
        const int cx = point.x, cy = point.y;
        if (cx < rb || cy < rb || cx >= imageWidth - rb || cy >= imageHeight - rb) continue;
        const int lcx = cx - roiX, lcy = cy - roiY;
        if (lcx < rb || lcy < rb || lcx >= roiWidth - rb || lcy >= roiHeight - rb) continue;
        if (blocked[static_cast<size_t>(lcy) * roiWidth + lcx]) continue;
        const int side = rb * 2 + 1, side3 = side * 3;
        std::vector<float> f(static_cast<size_t>(side) * side * 3);
        std::vector<uint8_t> fixed(static_cast<size_t>(side) * side, 0);
        double ringR = 0., ringG = 0., ringB = 0.; int ringCount = 0;
        for (int dy = -rb; dy <= rb; ++dy) {
            for (int dx = -rb; dx <= rb; ++dx) {
                const size_t si = static_cast<size_t>(lcy + dy) * roiWidth + lcx + dx;
                const size_t li = static_cast<size_t>(dy + rb) * side + dx + rb;
                const auto color = pixels[si];
                f[li * 3] = static_cast<float>((color >> 16) & 255); f[li * 3 + 1] = static_cast<float>((color >> 8) & 255); f[li * 3 + 2] = static_cast<float>(color & 255);
                if ((std::abs(dx) == rb || std::abs(dy) == rb) && skin[si] > .4f && protectLow[si]) {
                    fixed[li] = 1; ringR += (color >> 16) & 255; ringG += (color >> 8) & 255; ringB += color & 255; ++ringCount;
                }
            }
        }
        if (ringCount < 12) continue;
        const float meanR = static_cast<float>(ringR / ringCount), meanG = static_cast<float>(ringG / ringCount), meanB = static_cast<float>(ringB / ringCount);
        for (size_t li = 0; li < fixed.size(); ++li)
            if (!fixed[li]) { f[li * 3] = meanR; f[li * 3 + 1] = meanG; f[li * 3 + 2] = meanB; }
        for (int iteration = 0; iteration < 80; ++iteration) {
            if ((iteration & 15) == 0) current(cancel);
            for (int gy = 1; gy < side - 1; ++gy) {
                for (int gx = 1; gx < side - 1; ++gx) {
                    const size_t gi = static_cast<size_t>(gy) * side + gx;
                    if (fixed[gi]) continue;
                    const size_t b = gi * 3;
                    f[b] = .25f * (f[b - 3] + f[b + 3] + f[b - side3] + f[b + side3]);
                    f[b + 1] = .25f * (f[b - 2] + f[b + 4] + f[b - side3 + 1] + f[b + side3 + 1]);
                    f[b + 2] = .25f * (f[b - 1] + f[b + 5] + f[b - side3 + 2] + f[b + side3 + 2]);
                }
            }
        }
        for (int dy = -rin; dy <= rin; ++dy) {
            for (int dx = -rin; dx <= rin; ++dx) {
                if (dx * dx + dy * dy > rin * rin) continue;
                const size_t si = static_cast<size_t>(lcy + dy) * roiWidth + lcx + dx;
                if (!protectLow[si] || skin[si] <= .01f || (corrected && (pixels[si] >> 24) != 255)) continue;
                const size_t li = (static_cast<size_t>(dy + rb) * side + dx + rb) * 3;
                const double feather = 1. - smoothstep(.55, 1., std::sqrt(static_cast<double>(dx * dx + dy * dy)) / rin);
                const double opacity = skin[si] * feather * strength;
                const auto color = output[si];
                const int cr = (color >> 16) & 255, cg = (color >> 8) & 255, cb = color & 255;
                output[si] = argb(cr + (f[li] - cr) * opacity, cg + (f[li + 1] - cg) * opacity, cb + (f[li + 2] - cb) * opacity);
            }
        }
        for (int dy = -rb; dy <= rb; ++dy)
            for (int dx = -rb; dx <= rb; ++dx) blocked[static_cast<size_t>(lcy + dy) * roiWidth + lcx + dx] = 1;
    }
    current(cancel);
    return output;
}

std::optional<std::array<int, 4>> wrinkleRoi(const std::vector<float>& xyz, int width, int height,
    const std::vector<WrinkleRequest>& requests, int version, const CancelCheck& cancel) {
    const WrinkleGeometry geometry(xyz, width, height);
    const double top = geometry.y(10), brows = (geometry.y(105) + geometry.y(334)) * .5;
    const int pad = std::max(1, rounded(geometry.fw * 25 / 400)) + 8;
    int left = std::numeric_limits<int>::max(), topY = left, right = std::numeric_limits<int>::min(), bottom = right;
    const auto add = [&](double x0, double y0, double x1, double y1) {
        if (x1 < x0 || y1 < y0) return;
        left = std::min(left, static_cast<int>(std::floor(x0)) - pad); topY = std::min(topY, static_cast<int>(std::floor(y0)) - pad);
        right = std::max(right, static_cast<int>(std::ceil(x1)) + pad); bottom = std::max(bottom, static_cast<int>(std::ceil(y1)) + pad);
    };
    for (const auto& request : requests) {
        current(cancel);
        if (request.region < 0 || request.region > 5) throw ResourceError("GL_ERROR", "Invalid wrinkle region");
        if (request.region == 0) {
            if (brows - top <= geometry.fh * .04) continue;
            const double cx = (geometry.x(105) + geometry.x(334)) * .5, cy = (top + brows) * .5;
            const double rx = geometry.fw * .4, ry = (brows - top) * .42;
            if (ry <= 0.) continue;
            add(cx - rx, cy - ry, cx + rx, cy + ry);
        } else if (request.region == 1 || request.region >= 4) {
            if (!geometry.hasRegion(request.region, cancel)) continue;
            const auto bounds = geometry.rectangle(request.region);
            if (bounds[1] <= bounds[0] || bounds[3] <= bounds[2]) continue;
            add(bounds[0], bounds[2], bounds[1] - 1., bounds[3] - 1.);
        } else {
            if (version < 2 || !geometry.hasRegion(request.region, cancel)) continue;
            const auto polygon = geometry.band(request.region);
            double x0 = polygon[0], x1 = x0, y0 = polygon[1], y1 = y0;
            for (int k = 1; k < 4; ++k) {
                x0 = std::min(x0, polygon[k * 2]); x1 = std::max(x1, polygon[k * 2]);
                y0 = std::min(y0, polygon[k * 2 + 1]); y1 = std::max(y1, polygon[k * 2 + 1]);
            }
            add(x0, y0, x1, y1);
        }
    }
    if (right < left || bottom < topY) return {};
    const int x0 = std::clamp(left, 0, width - 1), y0 = std::clamp(topY, 0, height - 1);
    const int x1 = std::clamp(right, 0, width - 1), y1 = std::clamp(bottom, 0, height - 1);
    if (x1 < x0 || y1 < y0) return {};
    return std::array<int, 4>{x0, y0, x1 - x0 + 1, y1 - y0 + 1};
}

void repairWrinkle(std::vector<uint32_t>& pixels, int roiWidth, int roiHeight, int roiX, int roiY, int imageWidth, int imageHeight,
    const std::vector<float>& skin, const std::vector<float>& protect, const std::vector<float>& xyz,
    const std::vector<WrinkleRequest>& requests, double faceAmount, const CancelCheck& cancel) {
    if (faceAmount <= 0. || requests.empty()) return;
    validRoi(roiWidth, roiHeight, roiX, roiY, imageWidth, imageHeight);
    if (pixels.size() != static_cast<size_t>(roiWidth) * roiHeight || skin.size() != pixels.size() || protect.size() != pixels.size() ||
        !std::isfinite(faceAmount)) throw ResourceError("GL_ERROR", "Invalid wrinkle ROI packet");
    for (size_t i = 0; i < skin.size(); ++i)
        if (!std::isfinite(skin[i]) || !std::isfinite(protect[i])) throw ResourceError("GL_ERROR", "Non-finite wrinkle weight");
    const WrinkleGeometry geometry(xyz, imageWidth, imageHeight);
    const double top = geometry.y(10), brows = (geometry.y(105) + geometry.y(334)) * .5;
    const int radius = std::max(1, rounded(geometry.fw * 25 / 400)), pad = radius + 8;
    for (const auto& request : requests) {
        current(cancel);
        const int region = request.region;
        if (region < 0 || region > 5 || !std::isfinite(request.amount)) throw ResourceError("GL_ERROR", "Invalid wrinkle request");
        if (request.amount <= 0.) continue;
        if (region == 0 && brows - top <= geometry.fh * .04) continue;
        if (region != 0 && !geometry.hasRegion(region, cancel)) continue;
        const auto polygon = geometry.band(region);
        const auto bounds = geometry.rectangle(region);
        const double cx = (geometry.x(105) + geometry.x(334)) * .5, cy = (top + brows) * .5;
        const double rx = geometry.fw * .4, ry = (brows - top) * .42;
        double gx0, gy0, gx1, gy1;
        if (region == 0) {
            gx0 = cx - rx; gx1 = cx + rx; gy0 = cy - ry; gy1 = cy + ry;
        } else if (region == 1 || region >= 4) {
            if (bounds[1] <= bounds[0] || bounds[3] <= bounds[2]) continue;
            gx0 = bounds[0]; gx1 = bounds[1] - 1.; gy0 = bounds[2]; gy1 = bounds[3] - 1.;
        } else {
            gx0 = gx1 = polygon[0]; gy0 = gy1 = polygon[1];
            for (int k = 1; k < 4; ++k) {
                gx0 = std::min(gx0, polygon[k * 2]); gx1 = std::max(gx1, polygon[k * 2]);
                gy0 = std::min(gy0, polygon[k * 2 + 1]); gy1 = std::max(gy1, polygon[k * 2 + 1]);
            }
        }
        const int lx0 = std::max(0, static_cast<int>(std::floor(gx0)) - pad - roiX), ly0 = std::max(0, static_cast<int>(std::floor(gy0)) - pad - roiY);
        const int lx1 = std::min(roiWidth - 1, static_cast<int>(std::ceil(gx1)) + pad - roiX), ly1 = std::min(roiHeight - 1, static_cast<int>(std::ceil(gy1)) + pad - roiY);
        if (lx1 < lx0 || ly1 < ly0) continue;
        const int sw = lx1 - lx0 + 1, sh = ly1 - ly0 + 1;
        std::vector<float> mask(static_cast<size_t>(sw) * sh, 0.f), lum(mask.size());
        for (int y = 0; y < sh; ++y) {
            current(cancel);
            const int row = roiY + ly0 + y; const size_t offset = static_cast<size_t>(y) * sw;
            for (int x = 0; x < sw; ++x) {
                const int col = roiX + lx0 + x; const size_t i = offset + x;
                if (region == 0) {
                    const double dx = (col - cx) / rx, dy = (row - cy) / ry, nd = dx * dx + dy * dy;
                    if (nd < 1.) mask[i] = static_cast<float>((1. - nd) * (1. - nd));
                } else if (region == 1 || region >= 4) {
                    if (col >= bounds[0] && col < bounds[1] && row >= bounds[2] && row < bounds[3]) mask[i] = 1.f;
                } else if (WrinkleGeometry::inside(polygon, col, row)) mask[i] = 1.f;
                const auto color = pixels[static_cast<size_t>(ly0 + y) * roiWidth + lx0 + x];
                lum[i] = static_cast<float>((.299 * ((color >> 16) & 255) + .587 * ((color >> 8) & 255) + .114 * (color & 255)) / 255);
            }
        }
        const auto feather = wrinkleBlur(mask, sw, sh, radius, cancel);
        const auto reference = wrinkleBlur(wrinkleMaximum(lum, sw, sh, 5, cancel), sw, sh, 3, cancel);
        for (int y = 0; y < sh; ++y) {
            current(cancel);
            const size_t offset = static_cast<size_t>(y) * sw, pixelRow = static_cast<size_t>(ly0 + y) * roiWidth + lx0;
            for (int x = 0; x < sw; ++x) {
                const size_t i = offset + x, pi = pixelRow + x; const auto color = pixels[pi];
                const double mm = feather[i] * request.amount * faceAmount * (1.f - protect[pi]) * skin[pi];
                if ((color >> 24) != 255 || mm <= .003 || lum[i] < .08f) continue;
                const float d = reference[i] - lum[i];
                if (d <= .008f) continue;
                const double delta = d * std::min(1., d / .05) * mm * .85 * 255;
                pixels[pi] = (color & 0xff000000U) | (argb(((color >> 16) & 255) + delta, ((color >> 8) & 255) + delta, (color & 255) + delta) & 0xffffffU);
            }
        }
    }
}

std::vector<float> resampleSkinMask(const std::vector<float>& weights, int maskWidth, int maskHeight,
    int roiX, int roiY, int roiWidth, int roiHeight, int imageWidth, int imageHeight) {
    validRoi(roiWidth, roiHeight, roiX, roiY, imageWidth, imageHeight);
    if (maskWidth < 1 || maskHeight < 1 || maskWidth > 32768 || maskHeight > 32768 ||
        weights.size() != static_cast<size_t>(maskWidth) * maskHeight) throw ResourceError("GL_ERROR", "Invalid skin mask packet");
    std::vector<float> output(static_cast<size_t>(roiWidth) * roiHeight);
    for (int y = 0; y < roiHeight; ++y) {
        const int my = std::min(maskHeight - 1, (roiY + y) * maskHeight / imageHeight);
        for (int x = 0; x < roiWidth; ++x) {
            const int mx = std::min(maskWidth - 1, (roiX + x) * maskWidth / imageWidth);
            output[static_cast<size_t>(y) * roiWidth + x] = weights[static_cast<size_t>(my) * maskWidth + mx];
        }
    }
    return output;
}
std::vector<float> roiLandmarks(const std::vector<float>& xyz, int roiX, int roiY, int roiWidth, int roiHeight, int imageWidth, int imageHeight) {
    validRoi(roiWidth, roiHeight, roiX, roiY, imageWidth, imageHeight);
    if (xyz.size() != 1434) throw ResourceError("GL_ERROR", "Invalid ROI landmark packet");
    auto shifted = xyz;
    for (size_t i = 0; i < xyz.size(); i += 3) {
        shifted[i] = (xyz[i] * static_cast<float>(imageWidth) - static_cast<float>(roiX)) / static_cast<float>(roiWidth);
        shifted[i + 1] = (xyz[i + 1] * static_cast<float>(imageHeight) - static_cast<float>(roiY)) / static_cast<float>(roiHeight);
    }
    return shifted;
}

std::vector<float> cpuSkinProtection(const std::vector<float>& xyz,int w,int h,const CancelCheck& cancel) {
    if(xyz.size()!=1434||w<1||h<1||w>32768||h>32768||static_cast<int64_t>(w)*h>100000000)
        throw ResourceError("GL_ERROR","Invalid CPU protection shape");
    for(float v:xyz)if(!std::isfinite(v)||std::abs(v)>16)throw ResourceError("GL_ERROR","Invalid CPU protection landmark");
    std::vector<float> px(478),py(478),result(static_cast<size_t>(w)*h,0.f);
    for(int i=0;i<478;++i){px[i]=xyz[i*3]*w-.5f;py[i]=xyz[i*3+1]*h-.5f;}
    const std::vector<std::vector<int>> regions{{33,160,158,133,153,144},{362,385,387,263,373,380},
        {70,63,105,66,107,55,65,52,53,46},{336,296,334,293,300,276,283,282,295,285},
        {61,40,37,0,267,270,291,321,314,17,84,91}};
    for(const auto& region:regions){
        current(cancel);float cx=0,cy=0;
        for(int i:region){cx+=px[i];cy+=py[i];}cx/=region.size();cy/=region.size();
        std::vector<float> xs,ys;
        for(int i:region){xs.push_back(cx+(px[i]-cx)*1.12f);ys.push_back(cy+(py[i]-cy)*1.25f);}
        const int x0=std::max(0,static_cast<int>(*std::min_element(xs.begin(),xs.end()))),x1=std::min(w-1,static_cast<int>(std::ceil(*std::max_element(xs.begin(),xs.end()))));
        const int y0=std::max(0,static_cast<int>(*std::min_element(ys.begin(),ys.end()))),y1=std::min(h-1,static_cast<int>(std::ceil(*std::max_element(ys.begin(),ys.end()))));
        for(int y=y0;y<=y1;++y){current(cancel);for(int x=x0;x<=x1;++x){
            bool inside=false;const auto n=static_cast<int>(xs.size());
            for(int i=0,j=n-1;i<n;j=i++)if((ys[i]>y)!=(ys[j]>y)&&x<(xs[j]-xs[i])*(y-ys[i])/(ys[j]-ys[i]+1e-9f)+xs[i])inside=!inside;
            if(inside)result[static_cast<size_t>(y)*w+x]=1.f;
        }}
    }
    const int oval[]={10,338,297,332,284,251,389,356,454,323,361,288,397,365,379,378,400,377,152,148,176,149,150,136,172,58,132,93,234,127,162,21,54,103,67,109};
    float lo=1e9f,hi=-1e9f;for(int i:oval){lo=std::min(lo,px[i]);hi=std::max(hi,px[i]);}
    const int rad=std::max(1,static_cast<int>(std::lround(std::max(8.f,hi-lo)*2/400.f)));
    const auto soft=wrinkleBlur(result,w,h,rad,cancel);
    for(size_t i=0;i<result.size();++i)result[i]=std::max(result[i],soft[i]);
    current(cancel);return result;
}
}
