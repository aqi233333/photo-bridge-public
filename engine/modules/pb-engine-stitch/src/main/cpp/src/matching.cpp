#include "pb_matching.h"

#include <algorithm>
#include <limits>

namespace pbstitch {
namespace detail {

namespace {

struct Best {
    int index = -1;
    int distance = std::numeric_limits<int>::max();
    int second = std::numeric_limits<int>::max();
};

Best bestMatches(const Keypoint& query, const std::vector<Keypoint>& targets, int words) {
    Best best;
    for (int i = 0; i < static_cast<int>(targets.size()); ++i) {
        const int distance = descriptorDistance(query, targets[static_cast<size_t>(i)], words);
        if (distance < best.distance) {
            best.second = best.distance;
            best.distance = distance;
            best.index = i;
        } else if (distance < best.second) {
            best.second = distance;
        }
    }
    return best;
}

}

std::vector<Match> matchKeypoints(
    const std::vector<Keypoint>& reference,
    const std::vector<Keypoint>& moving,
    float ratio,
    int words) {
    std::vector<Match> matches;
    if (reference.empty() || moving.empty() || words <= 0) return matches;
    const int r = static_cast<int>(reference.size());
    const int m = static_cast<int>(moving.size());
    std::vector<Best> refToMov(static_cast<size_t>(r));
    for (int i = 0; i < r; ++i) refToMov[static_cast<size_t>(i)] = bestMatches(reference[static_cast<size_t>(i)], moving, words);

    const float safeRatio = clampf(ratio, 0.1f, 0.99f);
    const int maxMatches = 1500;
    for (int i = 0; i < m; ++i) {
        const Best best = bestMatches(moving[static_cast<size_t>(i)], reference, words);
        if (best.index < 0) continue;
        if (best.second != std::numeric_limits<int>::max() &&
            static_cast<float>(best.distance) >= safeRatio * static_cast<float>(best.second)) {
            continue;
        }
        const Best& back = refToMov[static_cast<size_t>(best.index)];
        if (back.index != i) continue;
        Match match;
        match.movingIndex = i;
        match.referenceIndex = best.index;
        match.distance = best.distance;
        matches.push_back(match);
    }
    std::sort(matches.begin(), matches.end(), [](const Match& a, const Match& b) {
        return a.distance < b.distance;
    });
    if (static_cast<int>(matches.size()) > maxMatches) matches.resize(maxMatches);
    return matches;
}

}
}
