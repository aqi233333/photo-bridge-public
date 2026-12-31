#include <map>
#include "pb_astro.h"

#include <queue>

namespace pbstitch::detail {
namespace {

void checkCancelled(const CancelFn& cancel) {
    if (cancel && cancel()) throw std::runtime_error(kErrCancelled);
}

struct Disk {
    Pt center;
    double radius;
    double sharpness;
};

std::optional<Disk> findDisk(const ArgbImage& frame, int maxEdge, const CancelFn& cancel) {
    const double factor = std::min(1.0, double(std::min(maxEdge, 640)) / std::max(frame.width, frame.height));
    const int w = std::max(1, int(std::lround(frame.width * factor)));
    const int h = std::max(1, int(std::lround(frame.height * factor)));
    const auto gray = toGray(resizeArgb(frame, w, h));
    std::array<int, 256> hist{};
    for (float v : gray.v) ++hist[int(v)];
    size_t sum = 0;
    int bg = 0, bright = 255;
    for (int bin = 0; bin < 256; ++bin) {
        sum += hist[bin];
        if (sum < gray.v.size() / 2) bg = bin;
        if (sum >= gray.v.size() * 0.999) {
            bright = bin;
            break;
        }
    }
    if (bright - bg < 20) return std::nullopt;
    const double threshold = bg + std::max(12.0, 0.22 * (bright - bg));
    std::vector<uint8_t> visited(gray.v.size());
    std::vector<int> pixels;
    std::optional<Disk> best;
    size_t bestArea = 0;
    for (int y = 1; y + 1 < h; ++y) {
        checkCancelled(cancel);
        for (int x = 1; x + 1 < w; ++x) {
            const int i = y * w + x;
            if (gray.v[i] < threshold || visited[i]) continue;
            pixels.assign(1, i);
            visited[i] = 1;
            int minX = x, maxX = x, minY = y, maxY = y;
            double sx = 0, sy = 0;
            for (size_t head = 0; head < pixels.size(); ++head) {
                if ((head & 4095) == 0) checkCancelled(cancel);
                const int k = pixels[head], px = k % w, py = k / w;
                minX = std::min(minX, px); maxX = std::max(maxX, px);
                minY = std::min(minY, py); maxY = std::max(maxY, py);
                sx += px + 0.5; sy += py + 0.5;
                if (px == 0 || py == 0 || px + 1 == w || py + 1 == h) continue;
                for (int n : {k - 1, k + 1, k - w, k + w}) {
                    if (!visited[n] && gray.v[n] >= threshold) {
                        visited[n] = 1;
                        pixels.push_back(n);
                    }
                }
            }
            const int width = maxX - minX + 1, height = maxY - minY + 1;
            const double aspect = double(width) / height;
            const double fill = double(pixels.size()) / (width * height);
            if (pixels.size() <= bestArea || pixels.size() < 100 ||
                minX < 2 || minY < 2 || maxX >= w - 2 || maxY >= h - 2 ||
                aspect < 0.55 || aspect > 1.8 || fill < 0.48 || fill > 0.95) continue;
            const double area = double(pixels.size());
            best = Disk{{sx / area * frame.width / w, sy / area * frame.height / h},
                        std::sqrt(area / kPi) / factor, 0};
            bestArea = pixels.size();
        }
    }
    if (!best) return std::nullopt;

    double energy = 0;
    int count = 0;
    const auto& disk = *best;
    const int step = std::max(1, int(disk.radius / 64));
    for (int y = std::max(2, int(disk.center.y - disk.radius)); y < std::min(frame.height - 2.0, disk.center.y + disk.radius); y += step) {
        checkCancelled(cancel);
        for (int x = std::max(2, int(disk.center.x - disk.radius)); x < std::min(frame.width - 2.0, disk.center.x + disk.radius); x += step) {
            const double dx = x + 0.5 - disk.center.x, dy = y + 0.5 - disk.center.y;
            if (dx * dx + dy * dy > 0.58 * disk.radius * disk.radius) continue;
            const size_t i = size_t(y) * frame.width + x;
            const double a = luma(frame.argb[i]);
            const double g = 4 * a - luma(frame.argb[i - 1]) - luma(frame.argb[i + 1]) -
                             luma(frame.argb[i - frame.width]) - luma(frame.argb[i + frame.width]);
            energy += std::min(400.0, g * g);
            ++count;
        }
    }
    best->sharpness = energy / std::max(1, count);
    return best;
}

float lunarSample(const ArgbImage& frame, double x, double y) {
    x -= 0.5; y -= 0.5;
    if (x < 0 || y < 0 || x >= frame.width - 1 || y >= frame.height - 1) return -1.f;
    const int ix = int(x), iy = int(y);
    const double fx = x - ix, fy = y - iy;
    const size_t i = size_t(iy) * frame.width + ix;
    const double a = luma(frame.argb[i]), b = luma(frame.argb[i + 1]);
    const double c = luma(frame.argb[i + frame.width]), d = luma(frame.argb[i + frame.width + 1]);
    return float((a + (b - a) * fx) * (1 - fy) + (c + (d - c) * fx) * fy);
}

double lunarCorrelation(const ArgbImage& reference, const ArgbImage& moving, const Disk& disk, const Affine& inverse) {
    double a = 0, b = 0, aa = 0, bb = 0, ab = 0;
    int n = 0;
    constexpr int grid = 20;
    for (int y = -grid; y <= grid; ++y) {
        for (int x = -grid; x <= grid; ++x) {
            if (x * x + y * y > grid * grid * 0.66) continue;
            const Pt p{disk.center.x + x * disk.radius / grid, disk.center.y + y * disk.radius / grid};
            Pt q;
            inverse.map(p.x, p.y, &q.x, &q.y);
            const double u = lunarSample(reference, p.x, p.y), v = lunarSample(moving, q.x, q.y);
            if (u < 0 || v < 0) continue;
            a += u; b += v; aa += u * u; bb += v * v; ab += u * v; ++n;
        }
    }
    if (n < 256) return -1;
    const double den = (aa - a * a / n) * (bb - b * b / n);
    return den > 1.0 ? (ab - a * b / n) / std::sqrt(den) : -1;
}

std::optional<Affine> matchDisk(const ArgbImage& reference, const ArgbImage& moving, const Disk& ref, const Disk& mov,
                               const StitchConfig& config, AlignStats& stats, const CancelFn& cancel) {
    const double scale = ref.radius / mov.radius;
    if (scale < 0.67 || scale > 1.5) return std::nullopt;
    const auto pose = [&](double deg) {
        return Affine::translation(-mov.center.x, -mov.center.y)
            .then(Affine::scale(scale, scale))
            .then(Affine::rotation(deg * kPi / 180.0))
            .then(Affine::translation(ref.center.x, ref.center.y));
    };
    double best = -1, angle = 0;
    for (double step : {4.0, 1.0, 0.25}) {
        const double center = angle;
        const int radius = step == 4.0 ? 8 : 4;
        for (int d = -radius; d <= radius; ++d) {
            checkCancelled(cancel);
            const double candidate = center + step * d;
            const double score = lunarCorrelation(reference, moving, ref, pose(candidate).inverse());
            if (score > best) {
                best = score;
                angle = candidate;
            }
        }
    }
    stats.ncc = best;
    if (best < 0.67) return std::nullopt;
    return refineAstroDisk(reference, moving, pose(angle), ref.center, ref.radius, config, stats, cancel);
}

struct Star {
    Pt center;
    double flux;
};

std::vector<Star> findStars(const ArgbImage& image, const CancelFn& cancel, bool local = false) {
    const auto at = [&](int x, int y) { return luma(image.argb[size_t(y) * image.width + x]); };
    std::array<int, 256> hist{};
    int sampled = 0;
    const int stride = std::max(1, std::min(image.width, image.height) / 100);
    for (int y = 0; y < image.height; y += stride) {
        checkCancelled(cancel);
        for (int x = 0; x < image.width; x += stride) {
            ++hist[int(at(x, y))];
            ++sampled;
        }
    }
    int bg = 0, high = 255, sum = 0;
    for (int i = 0; i < 256; ++i) {
        sum += hist[i];
        if (sum < sampled / 2) bg = i;
        if (sum >= sampled * 0.90) {
            high = i;
            break;
        }
    }
    const double threshold = bg + std::max(12.0, 4.0 * (high - bg));
    constexpr int zone = 128;
    const int columns = (image.width + zone - 1) / zone;
    const int rows = (image.height + zone - 1) / zone;
    std::vector<double> thresholds(local ? size_t(columns) * rows : 0);
    for (int ty = 0; local && ty < rows; ++ty) {
        checkCancelled(cancel);
        for (int tx = 0; tx < columns; ++tx) {
            std::array<int, 256> regional{};
            int n = 0;
            for (int y = ty * zone; y < std::min(image.height, (ty + 1) * zone); y += 2) {
                for (int x = tx * zone; x < std::min(image.width, (tx + 1) * zone); x += 2) {
                    ++regional[int(at(x, y))];
                    ++n;
                }
            }
            int median = 0, p90 = 0, count = 0;
            for (int i = 0; i < 256; ++i) {
                count += regional[i];
                if (count * 2 < n) median = i;
                if (count * 10 >= n * 9) { p90 = i; break; }
            }
            thresholds[size_t(ty) * columns + tx] = median + std::max(12.0, 4.0 * (p90 - median));
        }
    }
    const auto fainter = [](const Star& a, const Star& b) { return a.flux > b.flux; };
    std::priority_queue<Star, std::vector<Star>, decltype(fainter)> brightest(fainter);
    for (int y = 5; y + 5 < image.height; ++y) {
        if (y % 8 == 0) checkCancelled(cancel);
        for (int x = 5; x + 5 < image.width; ++x) {
            const double peak = at(x, y);
            const double cutoff = local ? thresholds[size_t(y / zone) * columns + x / zone] : threshold;
            if (peak < cutoff || (image.argb[size_t(y) * image.width + x] >> 24) < 200) continue;
            bool maximal = true;
            for (int dy = -1; dy <= 1 && maximal; ++dy) {
                for (int dx = -1; dx <= 1; ++dx) {
                    if ((dx || dy) && at(x + dx, y + dy) >= peak + ((dy < 0 || (dy == 0 && dx < 0)) ? 0.0 : 1e-4)) {
                        maximal = false;
                        break;
                    }
                }
            }
            if (!maximal) continue;
            double localBg = 0;
            for (int dy = -5; dy <= 5; ++dy) {
                localBg += at(x - 5, y + dy) + at(x + 5, y + dy);
            }
            for (int dx = -4; dx <= 4; ++dx) localBg += at(x + dx, y - 5) + at(x + dx, y + 5);
            localBg /= 40;
            if (peak - localBg < 11) continue;
            double flux = 0, sx = 0, sy = 0, sxx = 0, syy = 0, sxy = 0;
            for (int dy = -3; dy <= 3; ++dy) {
                for (int dx = -3; dx <= 3; ++dx) {
                    const double signal = std::max(0.0, at(x + dx, y + dy) - localBg - 2.0);
                    flux += signal; sx += signal * dx; sy += signal * dy;
                    sxx += signal * dx * dx; syy += signal * dy * dy; sxy += signal * dx * dy;
                }
            }
            if (flux < 35) continue;
            sx /= flux; sy /= flux;
            const double xx = sxx / flux - sx * sx, yy = syy / flux - sy * sy, xy = sxy / flux - sx * sy;
            const double major = 0.5 * (xx + yy + std::hypot(xx - yy, 2 * xy));
            const double minor = xx + yy - major;
            if (minor < 0.12 || major > 4 * minor || std::hypot(sx, sy) > 1.8) continue;
            if (brightest.size() < 96 || flux > brightest.top().flux) {
                brightest.push({{x + sx + 0.5, y + sy + 0.5}, flux});
                if (brightest.size() > 96) brightest.pop();
            }
        }
    }
    std::vector<Star> out;
    while (!brightest.empty()) {
        out.push_back(brightest.top());
        brightest.pop();
    }
    std::reverse(out.begin(), out.end());
    return out;
}

double squaredDistance(Pt a, Pt b) {
    const double x = a.x - b.x, y = a.y - b.y;
    return x * x + y * y;
}

struct Triangle {
    std::array<Pt, 3> points;
    double small, mid;
};

std::vector<Triangle> asterisms(const std::vector<Star>& stars) {
    std::vector<Triangle> out;
    const size_t n = std::min(size_t{20}, stars.size());
    for (size_t i = 0; i < n; ++i) {
        for (size_t j = i + 1; j < n; ++j) {
            for (size_t k = j + 1; k < n; ++k) {
                const Pt a = stars[i].center, b = stars[j].center, c = stars[k].center;
                std::array<std::pair<double, Pt>, 3> sides{{
                    {squaredDistance(b, c), a}, {squaredDistance(a, c), b}, {squaredDistance(a, b), c}
                }};
                std::sort(sides.begin(), sides.end(), [](const auto& x, const auto& y) { return x.first < y.first; });
                const double area2 = std::abs((b.x-a.x)*(c.y-a.y) - (b.y-a.y)*(c.x-a.x));
                if (sides[0].first < 16 || area2 < 0.12 * sides[2].first) continue;
                out.push_back({{sides[0].second, sides[1].second, sides[2].second},
                               sides[0].first / sides[2].first, sides[1].first / sides[2].first});
            }
        }
    }
    std::sort(out.begin(), out.end(), [](const Triangle& a, const Triangle& b) { return a.small < b.small; });
    return out;
}

using StarPairs = std::vector<std::pair<Pt, Pt>>;

std::optional<Affine> starSimilarity(const StarPairs& pairs) {
    Pt a{}, b{};
    for (const auto& pair : pairs) {
        a.x += pair.first.x; a.y += pair.first.y;
        b.x += pair.second.x; b.y += pair.second.y;
    }
    a.x /= pairs.size(); a.y /= pairs.size(); b.x /= pairs.size(); b.y /= pairs.size();
    double xx = 0, dot = 0, cross = 0;
    for (const auto& pair : pairs) {
        const double u = pair.first.x - a.x, v = pair.first.y - a.y;
        const double x = pair.second.x - b.x, y = pair.second.y - b.y;
        xx += u*u + v*v;
        dot += u*x + v*y;
        cross += u*y - v*x;
    }
    if (xx < 1) return std::nullopt;
    const double p = dot / xx, q = cross / xx, scale2 = p*p + q*q;
    if (scale2 < 0.49 || scale2 > 2.04) return std::nullopt;
    return Affine{p, -q, b.x - p*a.x + q*a.y, q, p, b.y - q*a.x - p*a.y};
}

StarPairs pairStars(const std::vector<Star>& reference, const std::vector<Star>& moving,
                    const Affine& transform, double radius, size_t limit) {
    StarPairs pairs;
    bool used[96] = {};
    for (size_t i = 0; i < std::min(limit, moving.size()); ++i) {
        Pt q;
        transform.map(moving[i].center.x, moving[i].center.y, &q.x, &q.y);
        double best = radius * radius;
        size_t index = reference.size();
        for (size_t j = 0; j < reference.size(); ++j) {
            if (used[j]) continue;
            const double distance = squaredDistance(q, reference[j].center);
            if (distance < best) {
                index = j;
                best = distance;
            }
        }
        if (index < reference.size()) {
            used[index] = true;
            pairs.emplace_back(moving[i].center, reference[index].center);
        }
    }
    return pairs;
}

StarPairs starTranslationSeed(const std::vector<Star>& reference, const std::vector<Star>& moving) {
    std::vector<std::pair<std::pair<int, int>, int>> votes;
    for (size_t i = 0; i < std::min(size_t{48}, moving.size()); ++i) {
        for (size_t j = 0; j < std::min(size_t{48}, reference.size()); ++j) {
            const auto dx = reference[j].center.x - moving[i].center.x;
            const auto dy = reference[j].center.y - moving[i].center.y;
            if (std::abs(dx) > 96 || std::abs(dy) > 96) continue;
            const auto cell = std::make_pair(int(std::lround(dx)), int(std::lround(dy)));
            const auto existing = std::find_if(votes.begin(), votes.end(), [&](const auto& vote) { return vote.first == cell; });
            if (existing == votes.end()) votes.push_back({cell, 1}); else ++existing->second;
        }
    }
    std::sort(votes.begin(), votes.end(), [](const auto& a, const auto& b) { return a.second > b.second; });
    StarPairs best;
    for (size_t i = 0; i < std::min(size_t{8}, votes.size()); ++i) {
        const auto [dx, dy] = votes[i].first;
        auto pairs = pairStars(reference, moving, Affine::translation(dx, dy), 1.25, moving.size());
        if (pairs.size() > best.size()) best = std::move(pairs);
    }
    return best;
}

std::optional<Affine> verifiedStarFit(const std::vector<Star>& reference, const std::vector<Star>& moving,
                                     const StarPairs& candidates, AlignStats& stats, bool spatial) {
    stats.matches = int(candidates.size());
    if (candidates.size() < 8) return std::nullopt;
    auto coarse = starSimilarity(candidates);
    if (spatial) {
        size_t strongest = 0;
        double lowestError = std::numeric_limits<double>::infinity();
        const size_t step = std::max(size_t{1}, candidates.size() / 24);
        for (size_t i = 0; i < candidates.size(); i += step) {
            for (size_t j = i + step; j < candidates.size(); j += step) {
                if (squaredDistance(candidates[i].first, candidates[j].first) < 64) continue;
                const auto model = starSimilarity({candidates[i], candidates[j]});
                if (!model) continue;
                size_t support = 0;
                double error = 0;
                for (const auto& pair : candidates) {
                    Pt mapped;
                    model->map(pair.first.x, pair.first.y, &mapped.x, &mapped.y);
                    const double distance = squaredDistance(mapped, pair.second);
                    if (distance > 0.25) continue;
                    ++support;
                    error += distance;
                }
                if (support > strongest || (support == strongest && error < lowestError)) {
                    strongest = support;
                    lowestError = error;
                    coarse = model;
                }
            }
        }
    }
    if (!coarse) return std::nullopt;
    const auto inliers = pairStars(reference, moving, *coarse, 0.5, moving.size());
    const auto fit = starSimilarity(inliers);
    stats.inliers = int(inliers.size());
    stats.inlierRatio = double(inliers.size()) / std::min(reference.size(), moving.size());
    if (!fit || inliers.size() < 8 || stats.inlierRatio < 0.5) return std::nullopt;
    double sum = 0;
    for (const auto& pair : inliers) {
        Pt mapped;
        fit->map(pair.first.x, pair.first.y, &mapped.x, &mapped.y);
        sum += squaredDistance(mapped, pair.second);
    }
    if (spatial) {
        Pt center{};
        for (const auto& star : reference) {
            center.x += star.center.x / reference.size();
            center.y += star.center.y / reference.size();
        }
        std::array<int, 4> sectors{};
        for (const auto& pair : inliers) {
            ++sectors[(pair.second.x >= center.x) + 2 * (pair.second.y >= center.y)];
        }
        if (std::count_if(sectors.begin(), sectors.end(), [](int n) { return n >= 2; }) < 3)
            return std::nullopt;
    }
    stats.refinementRms = std::sqrt(sum / inliers.size());
    stats.trusted = stats.refinementRms <= 0.3;
    return stats.trusted ? fit : std::nullopt;
}

std::optional<Affine> driftFit(std::vector<Star> ref, std::vector<Star> mov, AlignStats& stats) {
    auto stationary = [](const Star& s, const std::vector<Star>& other) {
        return std::any_of(other.begin(), other.end(), [&](const auto& t) {
            return squaredDistance(s.center, t.center) < 2.25;
        });
    };
    const auto original = ref;
    ref.erase(std::remove_if(ref.begin(), ref.end(), [&](auto s){return stationary(s,mov);}), ref.end());
    mov.erase(std::remove_if(mov.begin(), mov.end(), [&](auto s){return stationary(s,original);}), mov.end());
    if (std::min(ref.size(), mov.size()) < 10) return {};
    std::map<std::pair<int,int>,int> cells;
    for (auto& r : ref) for (auto& m : mov) {
        double dx = r.center.x - m.center.x, dy = r.center.y - m.center.y;
        if (std::hypot(dx,dy) > 12) ++cells[{int(std::round(dx/12)),int(std::round(dy/12))}];
    }
    StarPairs best;
    for (auto& [cell,votes] : cells) {
        if (votes < 4) continue;
        auto model = Affine::translation(cell.first*12,cell.second*12);
        StarPairs pairs;
        for (double radius : {13., 6., 4., 3.5}) {
            pairs = pairStars(ref,mov,model,radius,mov.size());
            if (pairs.size() < 9) break;
            auto fit = starSimilarity(pairs);
            if (!fit) { pairs.clear(); break; }
            model = *fit;
        }
        if (pairs.size() > best.size()) best = std::move(pairs);
    }
    if (best.size() < 10 || best.size()*8 < std::min(ref.size(),mov.size())) return {};
    auto fit = starSimilarity(best);
    if (!fit || std::abs(std::hypot(fit->a,fit->c)-1) > .01 || std::abs(fit->c) > .04) return {};
    double sum=0, span=0;
    for (const auto& p : best) {
        Pt mapped;
        fit->map(p.first.x,p.first.y,&mapped.x,&mapped.y);
        sum += squaredDistance(mapped,p.second);
        span = std::max(span,squaredDistance(best.front().first,p.first));
    }
    if (span < 400*400 || sum > 4*best.size()) return {};
    stats.matches = int(std::min(ref.size(),mov.size()));
    stats.inliers = int(best.size());
    stats.inlierRatio = double(stats.inliers)/stats.matches;
    stats.refinementRms = std::sqrt(sum/best.size());
    stats.trusted = true;
    return fit;
}

std::optional<Affine> matchStars(const std::vector<Star>& reference, const std::vector<Star>& moving,
                                const std::vector<Triangle>& refTri, AlignStats& stats, const CancelFn& cancel) {
    stats.featuresRef = int(reference.size()); stats.featuresMov = int(moving.size());
    if (reference.size() < 8 || moving.size() < 8) return std::nullopt;
    StarPairs best;
    for (const auto& t : asterisms(moving)) {
        checkCancelled(cancel);
        auto it = std::lower_bound(refTri.begin(), refTri.end(), t.small - 0.009,
                                   [](const Triangle& tr, double value) { return tr.small < value; });
        for (; it != refTri.end() && it->small <= t.small + 0.009; ++it) {
            if (std::abs(it->mid - t.mid) > 0.012) continue;
            const auto model = starSimilarity({{t.points[0], it->points[0]}, {t.points[1], it->points[1]}});
            if (!model) continue;
            Pt third;
            model->map(t.points[2].x, t.points[2].y, &third.x, &third.y);
            if (squaredDistance(third, it->points[2]) > 5.0) continue;
            if (pairStars(reference, moving, *model, 2.0, 18).size() < 6) continue;
            auto pairs = pairStars(reference, moving, *model, 2.0, moving.size());
            if (pairs.size() > best.size()) best = std::move(pairs);
            if (best.size() >= std::min(moving.size(), reference.size()) * 0.85) break;
        }
        if (best.size() >= std::min(moving.size(), reference.size()) * 0.85) break;
    }
    auto fit = verifiedStarFit(reference, moving, best, stats, false);
    if (fit) return fit;
    if (cancel && cancel()) throw std::runtime_error(kErrCancelled);
    fit = verifiedStarFit(reference, moving, best, stats, true);
    if (fit) return fit;
    auto translated = starTranslationSeed(reference, moving);
    AlignStats translation = stats;
    translation.refinementRms = -1;
    translation.inliers = 0;
    translation.inlierRatio = 0;
    fit = verifiedStarFit(reference, moving, translated, translation, true);
    if (fit || translation.inliers > stats.inliers) stats = translation;
    return fit;
}

}

StitchPlan planAstro(const FrameSource& frames, const StitchConfig& config,
                    const ProgressFn& progress, const CancelFn& cancel) {
    StitchPlan plan;
    const bool lunar = config.mode == StitchMode::LunarStack;
    const char* error = lunar ? kErrNoMoon : kErrNoStars;
    std::vector<std::optional<Disk>> disks(frames.count());
    std::vector<std::vector<Star>> stars(frames.count());
    int ref = -1;
    for (int i = 0; i < int(frames.count()); ++i) {
        checkCancelled(cancel);
        const auto frame = frames.full(i);
        if (lunar) {
            disks[i] = findDisk(*frame, config.workingLongEdge, cancel);
            if (disks[i] && (ref < 0 || disks[i]->sharpness > disks[ref]->sharpness)) ref = i;
        } else {
            stars[i] = findStars(*frame, cancel);
            if (stars[i].size() < 12) {
                auto regional = findStars(*frame, cancel, true);
                if (regional.size() > stars[i].size()) stars[i] = std::move(regional);
            }
            if (stars[i].size() >= 8 && (ref < 0 || stars[i].size() > stars[ref].size())) ref = i;
        }
        if (progress) progress("detect", 0.35 * (i + 1) / frames.count());
    }
    if (ref < 0) {
        plan.code = error;
        plan.message = lunar ? "no usable lunar disk" : "no frame with eight usable star centroids";
        return plan;
    }
    const auto size = frames.dimensions(ref);
    const auto reference = lunar ? frames.full(ref) : nullptr;
    if (int64_t(size.width) * size.height > config.maxOutputPixels) {
        plan.code = kErrBudgetExceeded;
        plan.message = "astronomy reference crop exceeds output budget";
        return plan;
    }
    plan.canvas = {size.width, size.height, 0, 0, true, ref};
    plan.workingWidth = size.width;
    plan.workingHeight = size.height;
    plan.transforms.resize(frames.count());
    const auto triangles = lunar ? std::vector<Triangle>{} : asterisms(stars[ref]);
    int accepted = 1;
    for (int i = 0; i < int(frames.count()); ++i) {
        if (i == ref) continue;
        checkCancelled(cancel);
        AlignStats stats;
        std::optional<Affine> fit;
        if (lunar) {
            if (disks[i] && disks[i]->sharpness >= disks[ref]->sharpness * 0.23) {
                fit = matchDisk(*reference, *frames.full(i), *disks[ref], *disks[i], config, stats, cancel);
            }
        } else {
            fit = matchStars(stars[ref], stars[i], triangles, stats, cancel);
            if (!fit) fit = driftFit(stars[ref], stars[i], stats);
        }
        if (fit) {
            plan.transforms[i] = *fit;
            ++accepted;
        } else {
            plan.canvas.rejectedMask |= uint64_t{1} << i;
        }
        plan.pairs.push_back(stats);
        if (progress) progress("align", 0.35 + 0.65 * plan.pairs.size() / (frames.count() - 1));
    }
    if (accepted < 2) {
        plan.code = error;
        plan.message = "fewer than two registered astronomy frames";
    }
    return plan;
}

}
