#include "pb_ransac.h"

#include <random>

namespace pbstitch {
namespace detail {

namespace {

std::optional<Affine> solveFromThree(
    const Pt& s0, const Pt& s1, const Pt& s2,
    const Pt& d0, const Pt& d1, const Pt& d2) {
    double a[36];
    double b[6];
    const Pt* s[3] = {&s0, &s1, &s2};
    const Pt* d[3] = {&d0, &d1, &d2};
    for (int i = 0; i < 3; ++i) {
        const int r0 = i * 2;
        const int r1 = r0 + 1;
        a[r0 * 6 + 0] = s[i]->x;
        a[r0 * 6 + 1] = s[i]->y;
        a[r0 * 6 + 2] = 1.0;
        a[r0 * 6 + 3] = 0.0;
        a[r0 * 6 + 4] = 0.0;
        a[r0 * 6 + 5] = 0.0;
        b[r0] = d[i]->x;
        a[r1 * 6 + 0] = 0.0;
        a[r1 * 6 + 1] = 0.0;
        a[r1 * 6 + 2] = 0.0;
        a[r1 * 6 + 3] = s[i]->x;
        a[r1 * 6 + 4] = s[i]->y;
        a[r1 * 6 + 5] = 1.0;
        b[r1] = d[i]->y;
    }
    double x[6];
    if (!solveDense(6, a, b, x)) return std::nullopt;
    Affine m;
    m.a = x[0];
    m.b = x[1];
    m.tx = x[2];
    m.c = x[3];
    m.d = x[4];
    m.ty = x[5];
    if (!m.finite() || std::fabs(m.determinant()) < 1e-6) return std::nullopt;
    return m;
}

std::optional<Affine> refine(const std::vector<Pt>& src, const std::vector<Pt>& dst, const std::vector<int>& indices) {
    if (indices.size() < 3) return std::nullopt;

    double sx = 0, sy = 0, sxx = 0, sxy = 0, syy = 0;
    double sxd = 0, syd = 0;
    double sxdy = 0, sydy = 0;
    for (int index : indices) {
        const Pt& p = src[static_cast<size_t>(index)];
        const Pt& q = dst[static_cast<size_t>(index)];
        sx += p.x;
        sy += p.y;
        sxx += p.x * p.x;
        sxy += p.x * p.y;
        syy += p.y * p.y;
        sxd += p.x * q.x;
        syd += p.y * q.x;
        sxdy += p.x * q.y;
        sydy += p.y * q.y;
    }
    double sumQx = 0.0;
    double sumQy = 0.0;
    for (int index : indices) {
        sumQx += dst[static_cast<size_t>(index)].x;
        sumQy += dst[static_cast<size_t>(index)].y;
    }
    const double n = static_cast<double>(indices.size());

    double ax[9] = {sxx, sxy, sx, sxy, syy, sy, sx, sy, n};
    double bx[3] = {sxd, syd, sumQx};
    double rx[3];
    double ay[9] = {sxx, sxy, sx, sxy, syy, sy, sx, sy, n};
    double by[3] = {sxdy, sydy, sumQy};
    double ry[3];
    if (!solveDense(3, ax, bx, rx)) return std::nullopt;
    if (!solveDense(3, ay, by, ry)) return std::nullopt;

    Affine m;
    m.a = rx[0];
    m.b = rx[1];
    m.tx = rx[2];
    m.c = ry[0];
    m.d = ry[1];
    m.ty = ry[2];
    if (!m.finite() || std::fabs(m.determinant()) < 1e-6) return std::nullopt;
    return m;
}

std::vector<int> collectInliers(
    const Affine& model,
    const std::vector<Pt>& src,
    const std::vector<Pt>& dst,
    double thresholdSq) {
    std::vector<int> inliers;
    inliers.reserve(src.size());
    for (int i = 0; i < static_cast<int>(src.size()); ++i) {
        const Pt& p = src[static_cast<size_t>(i)];
        const Pt& q = dst[static_cast<size_t>(i)];
        double px = 0;
        double py = 0;
        model.map(p.x, p.y, &px, &py);
        const double dx = px - q.x;
        const double dy = py - q.y;
        if (dx * dx + dy * dy <= thresholdSq) inliers.push_back(i);
    }
    return inliers;
}

}

std::optional<AffineFit> ransacAffine(
    const std::vector<Pt>& src,
    const std::vector<Pt>& dst,
    const AlignConfig& config,
    double thresholdPx) {
    const int count = static_cast<int>(src.size());
    if (count < 3 || count != static_cast<int>(dst.size())) return std::nullopt;
    const double threshold = std::max(0.125, thresholdPx);
    const double thresholdSq = threshold * threshold;
    const int iterations = clampi(config.ransacIterations, 32, 20000);

    std::mt19937_64 rng(config.seed);
    auto pick = [&rng, count]() { return static_cast<int>(rng() % static_cast<uint64_t>(count)); };

    Affine bestModel;
    std::vector<int> bestInliers;
    for (int iter = 0; iter < iterations; ++iter) {
        const int i0 = pick();
        int i1 = pick();
        int i2 = pick();
        if (i0 == i1 || i0 == i2 || i1 == i2) continue;
        const Pt& s0 = src[static_cast<size_t>(i0)];
        const Pt& s1 = src[static_cast<size_t>(i1)];
        const Pt& s2 = src[static_cast<size_t>(i2)];
        const double cross = (s1.x - s0.x) * (s2.y - s0.y) - (s1.y - s0.y) * (s2.x - s0.x);
        if (std::fabs(cross) < 4.0) continue;
        const auto model = solveFromThree(
            s0, s1, s2,
            dst[static_cast<size_t>(i0)], dst[static_cast<size_t>(i1)], dst[static_cast<size_t>(i2)]);
        if (!model) continue;
        std::vector<int> inliers = collectInliers(*model, src, dst, thresholdSq);
        if (inliers.size() > bestInliers.size()) {
            bestInliers = std::move(inliers);
            bestModel = *model;
            if (static_cast<int>(bestInliers.size()) > 0.9 * count && bestInliers.size() > 30) break;
        }
    }
    if (bestInliers.size() < 3) return std::nullopt;

    for (int pass = 0; pass < 3; ++pass) {
        const auto refined = refine(src, dst, bestInliers);
        if (!refined) break;
        std::vector<int> inliers = collectInliers(*refined, src, dst, thresholdSq);
        if (inliers.size() >= bestInliers.size()) {
            bestModel = *refined;
            bestInliers = std::move(inliers);
        } else {
            break;
        }
    }

    AffineFit fit;
    fit.model = bestModel;
    fit.inliers = std::move(bestInliers);
    return fit;
}

}
}
