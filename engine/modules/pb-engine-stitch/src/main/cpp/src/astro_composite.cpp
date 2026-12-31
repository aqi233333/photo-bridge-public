#include "pb_astro.h"
#include "pb_stack.h"

namespace pbstitch::detail {
namespace {

using Color = std::array<float, 4>;
using Samples = std::array<Color, kMaxAstroBatch>;

float median(std::array<float, kMaxAstroBatch>& values, size_t count) {
    const auto mid = values.begin() + count / 2;
    std::nth_element(values.begin(), mid, values.begin() + count);
    if (count % 2 != 0) return *mid;
    return (*std::max_element(values.begin(), mid) + *mid) * 0.5f;
}

Color reduce(const Samples& samples, size_t count, AstroBlend blend) {
    Color out{};
    std::array<float, kMaxAstroBatch> values{};
    if (blend == AstroBlend::Median || (blend == AstroBlend::SigmaClip && count < 3)) {
        for (size_t channel = 0; channel < 4; ++channel) {
            for (size_t i = 0; i < count; ++i) values[i] = samples[i][channel];
            out[channel] = median(values, count);
        }
        return out;
    }

    std::array<float, kMaxAstroBatch> lumas{};
    float center = 0, limit = std::numeric_limits<float>::infinity();
    if (blend == AstroBlend::SigmaClip) {
        for (size_t i = 0; i < count; ++i) lumas[i] = values[i] = linearLuma(samples[i].data());
        center = median(values, count);
        for (size_t i = 0; i < count; ++i) values[i] = std::abs(lumas[i] - center);
        limit = std::max(0.006f, 4.4478f * median(values, count));
    }
    float weight = 0;
    size_t kept = 0;
    for (int pass = 0; pass < (blend == AstroBlend::SigmaClip ? 3 : 1); ++pass) {
        out = {};
        weight = 0;
        kept = 0;
        float sum = 0, squares = 0;
        for (size_t i = 0; i < count; ++i) {
            if (std::abs(lumas[i] - center) > limit) continue;
            const Color& c = samples[i];
            for (int channel = 0; channel < 3; ++channel) out[channel] += c[channel] * c[3];
            weight += c[3];
            sum += lumas[i];
            squares += lumas[i] * lumas[i];
            ++kept;
        }
        if (kept < 3 || pass == 2 || blend != AstroBlend::SigmaClip) break;
        center = sum / kept;
        const float sigma = std::sqrt(std::max(0.f, squares / kept - center * center));
        limit = std::min(limit, std::max(0.006f, 3.f * sigma));
    }
    if (weight > 0) {
        for (int channel = 0; channel < 3; ++channel) out[channel] /= weight;
        out[3] = weight / kept;
    }
    return out;
}

}

std::vector<size_t> astroInputs(const FrameSource& frames, const std::vector<Affine>& transforms,
                                const CanvasPlan& canvas) {
    if (!canvas.valid || canvas.referenceIndex < 0 || size_t(canvas.referenceIndex) >= frames.count() ||
        frames.count() > kMaxAstroBatch || frames.count() != transforms.size() ||
        frameRejected(canvas, size_t(canvas.referenceIndex)) || canvas.offsetX != 0 || canvas.offsetY != 0) {
        throw std::runtime_error(kErrGeometryInvalid);
    }
    const auto reference = frames.dimensions(canvas.referenceIndex);
    const auto& anchor = transforms[canvas.referenceIndex];
    if (anchor.a != 1 || anchor.d != 1 || anchor.b != 0 || anchor.c != 0 || anchor.tx != 0 || anchor.ty != 0) {
        throw std::runtime_error(kErrGeometryInvalid);
    }
    if (canvas.width != reference.width || canvas.height != reference.height) {
        throw std::runtime_error(kErrGeometryInvalid);
    }
    std::vector<size_t> active;
    for (size_t i = 0; i < frames.count(); ++i) {
        if (frameRejected(canvas, i)) continue;
        const auto frame = frames.dimensions(i);
        if (frame.width <= 0 || frame.height <= 0 || !transforms[i].invertible()) {
            throw std::runtime_error(kErrFrameInvalid);
        }
        active.push_back(i);
    }
    if (active.size() < 2) throw std::runtime_error(kErrTooFewFrames);
    return active;
}

ArgbImage compositeAstroCpu(const FrameSource& frames, const std::vector<Affine>& transforms,
                           const CanvasPlan& canvas, const StitchConfig& config,
                           const ProgressFn& progress, const CancelFn& cancel) {
    const auto active = astroInputs(frames, transforms, canvas);
    std::vector<Affine> inverse;
    inverse.reserve(active.size());
    for (size_t i : active) inverse.push_back(transforms[i].inverse());
    ArgbImage output{canvas.width, canvas.height, {}};
    output.argb.resize(size_t(canvas.width) * canvas.height);
    Samples samples;
    constexpr int tileSize = 128;
    const int64_t total = int64_t(1 + (canvas.width - 1) / tileSize) * (1 + (canvas.height - 1) / tileSize);
    int64_t done = 0;
    struct TileSource {
        FrameRect rect;
        ArgbImage image;
    };
    const size_t referenceLayer = std::find(active.begin(), active.end(), size_t(canvas.referenceIndex)) - active.begin();
    for (int y0 = 0; y0 < canvas.height; y0 += tileSize) {
        for (int x0 = 0; x0 < canvas.width; x0 += tileSize) {
            const FrameRect tile{x0, y0, std::min(tileSize, canvas.width - x0), std::min(tileSize, canvas.height - y0)};
            std::vector<TileSource> tiles;
            tiles.reserve(active.size());
            for (size_t j = 0; j < active.size(); ++j) {
                if (cancel && cancel()) throw std::runtime_error(kErrCancelled);
                const auto bounds = sourceTileBounds(inverse[j], tile, frames.dimensions(active[j]));
                tiles.push_back({bounds, frames.region(active[j], bounds)});
            }
            const auto& reference = tiles[referenceLayer];
            for (int y = y0; y < y0 + tile.height; ++y) {
                if (cancel && cancel()) throw std::runtime_error(kErrCancelled);
                for (int x = x0; x < x0 + tile.width; ++x) {
                    size_t count = 0;
                    for (size_t j = 0; j < active.size(); ++j) {
                        Pt q;
                        inverse[j].map(x + 0.5, y + 0.5, &q.x, &q.y);
                        const auto& source = tiles[j];
                        if (sampleLinearArgb(source.image, q.x - source.rect.x, q.y - source.rect.y,
                                             samples[count].data()) && samples[count][3] > 1e-3f) ++count;
                    }
                    const size_t pixel = size_t(y) * canvas.width + x;
                    if (count == 0) {
                        output.argb[pixel] = reference.image.argb[size_t(y - reference.rect.y) *
                                                                 reference.rect.width + x - reference.rect.x];
                        continue;
                    }
                    const Color color = reduce(samples, count, config.astroBlend);
                    output.argb[pixel] = packArgb(uint8_t(std::lround(clampf(color[3], 0, 1) * 255)),
                                                  linearToSrgb8(color[0]), linearToSrgb8(color[1]),
                                                  linearToSrgb8(color[2]));
                }
            }
            ++done;
            if (progress) progress("composite", double(done) / total);
        }
    }
    return output;
}

}
