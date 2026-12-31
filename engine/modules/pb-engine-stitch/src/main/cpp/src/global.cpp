#include "pb_global.h"

#include <algorithm>
#include <cmath>
#include <limits>

namespace pbstitch {
namespace detail {
namespace {

constexpr double kHuberPx = 3.0;
constexpr int kMaxIterations = 8;

double huberWeight(double residual) {
    const double a = std::fabs(residual);
    return a <= kHuberPx ? 1.0 : kHuberPx / a;
}

bool solveDense(std::vector<double>& a, std::vector<double>& b, int n) {
    for (int col = 0; col < n; ++col) {
        int pivot = col;
        double best = std::fabs(a[static_cast<size_t>(col) * n + col]);
        for (int row = col + 1; row < n; ++row) {
            const double v = std::fabs(a[static_cast<size_t>(row) * n + col]);
            if (v > best) {
                best = v;
                pivot = row;
            }
        }
        if (best < 1e-12) return false;
        if (pivot != col) {
            for (int j = 0; j < n; ++j) {
                std::swap(a[static_cast<size_t>(col) * n + j], a[static_cast<size_t>(pivot) * n + j]);
            }
            std::swap(b[col], b[pivot]);
        }
        const double diag = a[static_cast<size_t>(col) * n + col];
        for (int row = col + 1; row < n; ++row) {
            const double f = a[static_cast<size_t>(row) * n + col] / diag;
            if (f == 0.0) continue;
            for (int j = col; j < n; ++j) {
                a[static_cast<size_t>(row) * n + j] -= f * a[static_cast<size_t>(col) * n + j];
            }
            b[row] -= f * b[col];
        }
    }
    for (int row = n - 1; row >= 0; --row) {
        double sum = b[row];
        for (int j = row + 1; j < n; ++j) sum -= a[static_cast<size_t>(row) * n + j] * b[j];
        b[row] = sum / a[static_cast<size_t>(row) * n + row];
    }
    return true;
}

double evaluate(const std::vector<Affine>& transforms, const std::vector<Link>& links) {
    double cost = 0.0;
    for (const Link& link : links) {
        const Affine& tm = transforms[link.movingIndex];
        const Affine& tr = transforms[link.referenceIndex];
        for (size_t k = 0; k < link.moving.size(); ++k) {
            double mx, my, rx, ry;
            tm.map(link.moving[k].x, link.moving[k].y, &mx, &my);
            tr.map(link.reference[k].x, link.reference[k].y, &rx, &ry);
            const double ex = mx - rx;
            const double ey = my - ry;
            const double w = huberWeight(std::sqrt(ex * ex + ey * ey));
            cost += w * (ex * ex + ey * ey);
        }
    }
    return cost;
}

bool plausible(const Affine& m) {
    if (!m.finite() || !m.invertible()) return false;
    const double det = m.determinant();
    return det > 0.1 && det < 10.0;
}

struct Term {
    int offset;
    double coeff[6];
};

void accumulate(
    std::vector<double>& a,
    std::vector<double>& g,
    int dim,
    const Term* terms,
    int count,
    double residual,
    double weight) {
    for (int t = 0; t < count; ++t) {
        const int o = terms[t].offset;
        for (int r = 0; r < 6; ++r) {
            const double jr = terms[t].coeff[r];
            g[o + r] += weight * jr * residual;
            for (int u = 0; u < count; ++u) {
                const int offset = terms[u].offset;
                for (int c = 0; c < 6; ++c) {
                    a[static_cast<size_t>(o + r) * dim + offset + c] +=
                        weight * jr * terms[u].coeff[c];
                }
            }
        }
    }
}

}

void refineTransforms(std::vector<Affine>& transforms, const std::vector<Link>& links) {
    const int frames = static_cast<int>(transforms.size());
    if (frames < 3 || links.empty()) return;
    const int dim = 6 * (frames - 1);
    double lambda = 1e-3;
    double cost = evaluate(transforms, links);
    std::vector<double> a(static_cast<size_t>(dim) * dim);
    std::vector<double> g(static_cast<size_t>(dim));

    for (int iter = 0; iter < kMaxIterations; ++iter) {
        std::fill(a.begin(), a.end(), 0.0);
        std::fill(g.begin(), g.end(), 0.0);
        for (const Link& link : links) {
            const Affine& tm = transforms[link.movingIndex];
            const Affine& tr = transforms[link.referenceIndex];
            const int om = link.movingIndex == 0 ? -1 : (link.movingIndex - 1) * 6;
            const int orf = link.referenceIndex == 0 ? -1 : (link.referenceIndex - 1) * 6;
            for (size_t k = 0; k < link.moving.size(); ++k) {
                const Pt q = link.moving[k];
                const Pt p = link.reference[k];
                double mx, my, rx, ry;
                tm.map(q.x, q.y, &mx, &my);
                tr.map(p.x, p.y, &rx, &ry);
                const double ex = mx - rx;
                const double ey = my - ry;
                const double w = huberWeight(std::sqrt(ex * ex + ey * ey));

                Term xTerms[2];
                Term yTerms[2];
                int xCount = 0;
                int yCount = 0;
                if (om >= 0) {
                    xTerms[xCount++] = Term{om, {q.x, q.y, 1.0, 0.0, 0.0, 0.0}};
                    yTerms[yCount++] = Term{om, {0.0, 0.0, 0.0, q.x, q.y, 1.0}};
                }
                if (orf >= 0) {
                    xTerms[xCount++] = Term{orf, {-p.x, -p.y, -1.0, 0.0, 0.0, 0.0}};
                    yTerms[yCount++] = Term{orf, {0.0, 0.0, 0.0, -p.x, -p.y, -1.0}};
                }
                accumulate(a, g, dim, xTerms, xCount, ex, w);
                accumulate(a, g, dim, yTerms, yCount, ey, w);
            }
        }

        std::vector<double> damped = a;
        for (int i = 0; i < dim; ++i) {
            damped[static_cast<size_t>(i) * dim + i] += lambda * (a[static_cast<size_t>(i) * dim + i] + 1e-3);
        }
        std::vector<double> delta(static_cast<size_t>(dim));
        for (int i = 0; i < dim; ++i) delta[i] = -g[i];
        if (!solveDense(damped, delta, dim)) break;

        std::vector<Affine> candidate = transforms;
        double maxTranslationStep = 0.0;
        for (int f = 1; f < frames; ++f) {
            Affine& m = candidate[static_cast<size_t>(f)];
            const int o = (f - 1) * 6;
            m.a += delta[o];
            m.b += delta[o + 1];
            m.tx += delta[o + 2];
            m.c += delta[o + 3];
            m.d += delta[o + 4];
            m.ty += delta[o + 5];
            maxTranslationStep = std::max(
                maxTranslationStep,
                std::max(std::fabs(delta[o + 2]), std::fabs(delta[o + 5])));
        }
        bool valid = true;
        for (int f = 1; f < frames; ++f) valid = valid && plausible(candidate[static_cast<size_t>(f)]);
        const double next = valid ? evaluate(candidate, links) : std::numeric_limits<double>::infinity();
        if (valid && next < cost && maxTranslationStep < 20.0) {
            transforms = candidate;
            cost = next;
            lambda = std::max(1e-7, lambda * 0.3);
        } else {
            lambda *= 10.0;
            if (lambda > 1e6) break;
        }
    }
}

}
}
