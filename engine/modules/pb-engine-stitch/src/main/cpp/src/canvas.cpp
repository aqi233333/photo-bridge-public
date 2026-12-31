#include "pb_common.h"

#include <cmath>

namespace pbstitch {

CanvasPlan planCanvas(
    const std::vector<Affine>& transforms,
    const std::vector<std::pair<int, int>>& sizes,
    const StitchConfig& config) {
    if (transforms.size() != sizes.size() || transforms.empty()) {
        throw std::runtime_error(kErrGeometryInvalid);
    }
    double minX = std::numeric_limits<double>::infinity();
    double minY = std::numeric_limits<double>::infinity();
    double maxX = -std::numeric_limits<double>::infinity();
    double maxY = -std::numeric_limits<double>::infinity();
    for (size_t i = 0; i < transforms.size(); ++i) {
        const int w = sizes[i].first;
        const int h = sizes[i].second;
        if (w <= 0 || h <= 0) throw std::runtime_error(kErrFrameInvalid);
        const Affine& m = transforms[i];
        if (!m.finite() || !m.invertible()) throw std::runtime_error(kErrGeometryInvalid);
        const double corners[4][2] = {{0.0, 0.0}, {static_cast<double>(w), 0.0}, {static_cast<double>(w), static_cast<double>(h)}, {0.0, static_cast<double>(h)}};
        for (const auto& corner : corners) {
            double x = 0.0;
            double y = 0.0;
            m.map(corner[0], corner[1], &x, &y);
            if (!std::isfinite(x) || !std::isfinite(y)) throw std::runtime_error(kErrGeometryInvalid);
            minX = std::min(minX, x);
            minY = std::min(minY, y);
            maxX = std::max(maxX, x);
            maxY = std::max(maxY, y);
        }
    }
    const double spanX = maxX - minX;
    const double spanY = maxY - minY;
    if (!(spanX > 0.0) || !(spanY > 0.0)) throw std::runtime_error(kErrGeometryInvalid);
    const double widthD = std::ceil(spanX);
    const double heightD = std::ceil(spanY);
    if (widthD > 100000.0 || heightD > 100000.0) throw std::runtime_error(kErrBudgetExceeded);
    const int width = static_cast<int>(widthD);
    const int height = static_cast<int>(heightD);
    const int64_t pixels = static_cast<int64_t>(width) * height;
    if (pixels <= 0 || pixels > config.maxOutputPixels) {
        throw std::runtime_error(kErrBudgetExceeded);
    }

    CanvasPlan plan;
    plan.width = width;
    plan.height = height;
    plan.offsetX = -minX;
    plan.offsetY = -minY;
    plan.valid = true;
    return plan;
}

}
