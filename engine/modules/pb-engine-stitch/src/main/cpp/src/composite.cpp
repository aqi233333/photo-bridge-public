#include "pb_composite.h"
#include "pb_stack.h"

#include <cmath>

namespace pbstitch {
namespace detail {

namespace {

constexpr int kTile = 256;

void linearizeRect(
    const ArgbImage& frame,
    int x0,
    int y0,
    int x1,
    int y1,
    LinearRgbaImage* out) {
    out->w = x1 - x0 + 1;
    out->h = y1 - y0 + 1;
    out->v.resize(static_cast<size_t>(out->w) * out->h * 4);
    for (int y = 0; y < out->h; ++y) {
        for (int x = 0; x < out->w; ++x) {
            uint8_t a = 0, r = 0, g = 0, b = 0;
            unpackArgb(frame.argb[static_cast<size_t>(y0 + y) * frame.width + (x0 + x)], &a, &r, &g, &b);
            const size_t o = (static_cast<size_t>(y) * out->w + x) * 4;
            out->v[o + 0] = srgbToLinear8(r);
            out->v[o + 1] = srgbToLinear8(g);
            out->v[o + 2] = srgbToLinear8(b);
            out->v[o + 3] = a / 255.0f;
        }
    }
}

struct Bounds {
    int x0 = 0;
    int y0 = 0;
    int x1 = -1;
    int y1 = -1;
    bool empty() const { return x1 < x0 || y1 < y0; }
};

Bounds sourceBounds(const FramePlacement& placement, int tx, int ty, int tw, int th) {
    const ArgbImage& frame = *placement.image;
    const double corners[4][2] = {
        {static_cast<double>(tx), static_cast<double>(ty)},
        {static_cast<double>(tx + tw), static_cast<double>(ty)},
        {static_cast<double>(tx + tw), static_cast<double>(ty + th)},
        {static_cast<double>(tx), static_cast<double>(ty + th)},
    };
    double minX = std::numeric_limits<double>::infinity();
    double minY = std::numeric_limits<double>::infinity();
    double maxX = -std::numeric_limits<double>::infinity();
    double maxY = -std::numeric_limits<double>::infinity();
    for (const auto& corner : corners) {
        double x = 0.0;
        double y = 0.0;
        placement.canvasToFrame.map(corner[0], corner[1], &x, &y);
        if (!std::isfinite(x) || !std::isfinite(y)) return Bounds{};
        minX = std::min(minX, x);
        minY = std::min(minY, y);
        maxX = std::max(maxX, x);
        maxY = std::max(maxY, y);
    }
    Bounds bounds;
    bounds.x0 = std::max(0, static_cast<int>(std::floor(minX)) - 1);
    bounds.y0 = std::max(0, static_cast<int>(std::floor(minY)) - 1);
    bounds.x1 = std::min(frame.width - 1, static_cast<int>(std::ceil(maxX)) + 1);
    bounds.y1 = std::min(frame.height - 1, static_cast<int>(std::ceil(maxY)) + 1);
    return bounds;
}

}

ArgbImage compositeTiles(
    const std::vector<FramePlacement>& placements,
    const CanvasPlan& canvas,
    const StitchConfig& config,
    ProgressFn progress,
    CancelFn cancel) {
    if (!canvas.valid || canvas.width <= 0 || canvas.height <= 0) {
        throw std::runtime_error(kErrGeometryInvalid);
    }
    const bool stack = config.mode != StitchMode::Panorama;
    StackFusion fusion;
    configureStackBlend(&fusion, config);
    const bool lighten = fusion.lighten;
    const bool direct = fusion.screen || fusion.multiply;
    const ArgbImage* reference = stack ? placements[canvas.referenceIndex].image : nullptr;

    ArgbImage out;
    out.width = canvas.width;
    out.height = canvas.height;
    out.argb.assign(static_cast<size_t>(canvas.width) * canvas.height, config.fillArgb);

    const int tilesX = (canvas.width + kTile - 1) / kTile;
    const int tilesY = (canvas.height + kTile - 1) / kTile;
    const int totalTiles = tilesX * tilesY;
    int completed = 0;

    std::vector<float> accumR(static_cast<size_t>(kTile) * kTile);
    std::vector<float> accumG(static_cast<size_t>(kTile) * kTile);
    std::vector<float> accumB(static_cast<size_t>(kTile) * kTile);
    std::vector<float> accumA(static_cast<size_t>(kTile) * kTile);
    std::vector<float> weight(static_cast<size_t>(kTile) * kTile);
    std::vector<float> geomWeight(static_cast<size_t>(kTile) * kTile);
    LinearRgbaImage source;
    std::vector<GrayImage> maps;
    if (fusion.focus) {
        for (const auto& p : placements) maps.push_back(focusMap(*p.image, 0, 0, cancel));
    }

    for (int tileY = 0; tileY < tilesY; ++tileY) {
        for (int tileX = 0; tileX < tilesX; ++tileX) {
            if (cancel && cancel()) throw std::runtime_error(kErrCancelled);
            const int tx = tileX * kTile;
            const int ty = tileY * kTile;
            const int tw = std::min(kTile, canvas.width - tx);
            const int th = std::min(kTile, canvas.height - ty);
            const int count = tw * th;
            std::fill(accumR.begin(), accumR.begin() + count, fusion.multiply ? 1.0f : 0.0f);
            std::fill(accumG.begin(), accumG.begin() + count, fusion.multiply ? 1.0f : 0.0f);
            std::fill(accumB.begin(), accumB.begin() + count, fusion.multiply ? 1.0f : 0.0f);
            std::fill(accumA.begin(), accumA.begin() + count, 0.0f);
            std::fill(weight.begin(), weight.begin() + count, 0.0f);
            std::fill(geomWeight.begin(), geomWeight.begin() + count, 0.0f);

            for (const FramePlacement& placement : placements) {
                if (cancel && cancel()) throw std::runtime_error(kErrCancelled);
                const ArgbImage& frame = *placement.image;
                const Bounds bounds = sourceBounds(placement, tx, ty, tw, th);
                if (bounds.empty()) continue;
                linearizeRect(frame, bounds.x0, bounds.y0, bounds.x1, bounds.y1, &source);

                const double shortSide = std::min(frame.width, frame.height);
                const double featherPx = std::max(config.featherMinPx, shortSide * config.featherFraction);
                for (int py = 0; py < th; ++py) {
                    const double canvasY = ty + py + 0.5;
                    for (int px = 0; px < tw; ++px) {
                        const double canvasX = tx + px + 0.5;
                        double fx = 0.0;
                        double fy = 0.0;
                        placement.canvasToFrame.map(canvasX, canvasY, &fx, &fy);
                        if (!stack && (fx < -0.5 || fy < -0.5 || fx > frame.width - 0.5 || fy > frame.height - 0.5)) {
                            continue;
                        }
                        const double edgeDistance = std::min(std::min(fx, fy), std::min(frame.width - fx, frame.height - fy));
                        if (edgeDistance <= 0.0) continue;
                        const double t = clampd(edgeDistance / std::max(featherPx, 1e-3), 0.0, 1.0);
                        const double smooth = t * t * (3.0 - 2.0 * t);
                        float rgba[4];
                        const double center = stack ? 0.5 : 0.0;
                        if (!bilinearLinear(source, fx - bounds.x0 - center, fy - bounds.y0 - center, rgba)) continue;
                        float geometric = static_cast<float>(smooth);
                        const float alpha = rgba[3];
                        const int index = py * tw + px;
                        if (lighten) {
                            if (alpha <= 1e-3f) continue;
                            accumR[index] = std::max(accumR[index], rgba[0]);
                            accumG[index] = std::max(accumG[index], rgba[1]);
                            accumB[index] = std::max(accumB[index], rgba[2]);
                            accumA[index] = std::max(accumA[index], alpha);
                            weight[index] = 1.f;
                            geomWeight[index] = 1.f;
                            continue;
                        }
                        if (direct) {
                            if (alpha <= 1e-3f) continue;
                            float layerWeight = 1.f;
                            if (&frame != reference) {
                                float referenceColor[4]{};
                                sampleLinearArgb(*reference, canvasX, canvasY, referenceColor);
                                layerWeight = stackWeight(fusion, rgba, placement.gain,
                                                          referenceColor, false);
                                for (int c = 0; c < 3; ++c) rgba[c] = clampf(rgba[c], 0.f, 1.f);
                            }
                            if (layerWeight <= 1e-6f) continue;
                            if (fusion.screen) {
                                accumR[index] += layerWeight * rgba[0] * (1.f - accumR[index]);
                                accumG[index] += layerWeight * rgba[1] * (1.f - accumG[index]);
                                accumB[index] += layerWeight * rgba[2] * (1.f - accumB[index]);
                            } else {
                                accumR[index] *= (1.f - layerWeight) + layerWeight * rgba[0];
                                accumG[index] *= (1.f - layerWeight) + layerWeight * rgba[1];
                                accumB[index] *= (1.f - layerWeight) + layerWeight * rgba[2];
                            }
                            accumA[index] += layerWeight * alpha * (1.f - accumA[index]);
                            weight[index] = 1.f;
                            geomWeight[index] = 1.f;
                            continue;
                        }
                        if (fusion.focus) {
                            const auto& map = maps[&placement - placements.data()];
                            geometric *= float(bilinearGray(map, fx/8 - 0.5, fy/8 - 0.5));
                        } else if (stack) {
                            if (fusion.weighted) {
                                const float base = &frame == reference
                                    ? 0.65f
                                    : 0.35f / static_cast<float>(std::max<size_t>(1, placements.size() - 1));
                                geometric *= base;
                            }
                            float referenceColor[4]{};
                            if (&frame != reference) {
                                sampleLinearArgb(*reference, canvasX, canvasY, referenceColor);
                            }
                            geometric *= stackWeight(fusion, rgba, placement.gain,
                                                     referenceColor, &frame == reference);
                        }
                        const float colorWeight = geometric * alpha;
                        if (colorWeight <= 1e-6f) continue;
                        if (fusion.focus && &frame != reference) sampleFocusRgb(frame, fx, fy, rgba);
                        accumR[static_cast<size_t>(index)] += rgba[0] * colorWeight;
                        accumG[static_cast<size_t>(index)] += rgba[1] * colorWeight;
                        accumB[static_cast<size_t>(index)] += rgba[2] * colorWeight;
                        accumA[static_cast<size_t>(index)] += alpha * geometric;
                        weight[static_cast<size_t>(index)] += colorWeight;
                        geomWeight[static_cast<size_t>(index)] += geometric;
                    }
                }
            }

            for (int py = 0; py < th; ++py) {
                for (int px = 0; px < tw; ++px) {
                    const int index = py * tw + px;
                    const float w = weight[static_cast<size_t>(index)];
                    const float gw = geomWeight[static_cast<size_t>(index)];
                    uint32_t pixel;
                    if (w > 1e-6f) {
                        const float inv = 1.0f / w;
                        const uint8_t r = linearToSrgb8(accumR[static_cast<size_t>(index)] * inv);
                        const uint8_t g = linearToSrgb8(accumG[static_cast<size_t>(index)] * inv);
                        const uint8_t b = linearToSrgb8(accumB[static_cast<size_t>(index)] * inv);
                        uint8_t a = static_cast<uint8_t>(clampi(static_cast<int>(std::lround((accumA[static_cast<size_t>(index)] / std::max(gw, 1e-6f)) * 255.0f)), 0, 255));
                        pixel = packArgb(a, r, g, b);
                    } else {
                        pixel = reference ? reference->argb[size_t(ty + py) * canvas.width + tx + px] : config.fillArgb;
                    }
                    out.argb[static_cast<size_t>(ty + py) * canvas.width + (tx + px)] = pixel;
                }
            }

            ++completed;
            if (progress) progress("composite", static_cast<double>(completed) / std::max(1, totalTiles));
        }
    }
    return out;
}

}
}
