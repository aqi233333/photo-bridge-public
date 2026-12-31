#include "pb_align.h"
#include "pb_matching.h"
#include "pb_ransac.h"

#include <cmath>

namespace pbstitch {

namespace {

bool plausible(const Affine& m) {
    if (!m.finite() || !m.invertible()) return false;
    const double det = m.determinant();
    if (det < 0.02 || det > 50.0) return false;
    const double maxCoefficient = std::max(std::max(std::fabs(m.a), std::fabs(m.b)),
                                           std::max(std::fabs(m.c), std::fabs(m.d)));
    return maxCoefficient <= 8.0;
}

}

namespace detail {

AlignResult estimateAffineWithInliers(
    const ArgbImage& reference,
    const ArgbImage& moving,
    const AlignConfig& config,
    InlierPoints* inliers) {
    AlignResult result;
    result.transform = Affine::identity();

    if (reference.width <= 0 || reference.height <= 0 ||
        moving.width <= 0 || moving.height <= 0 ||
        reference.argb.size() != static_cast<size_t>(reference.width) * reference.height ||
        moving.argb.size() != static_cast<size_t>(moving.width) * moving.height) {
        result.code = kErrFrameInvalid;
        result.message = "frame buffer does not match its size";
        return result;
    }

    const detail::GrayImage grayRef = detail::toGray(reference);
    const detail::GrayImage grayMov = detail::toGray(moving);
    const auto pyramidRef = detail::buildPyramid(grayRef, config.pyramidLevels);
    const auto pyramidMov = detail::buildPyramid(grayMov, config.pyramidLevels);
    const auto keypointsRef = detail::detectAndDescribe(pyramidRef, config);
    const auto keypointsMov = detail::detectAndDescribe(pyramidMov, config);

    result.stats.featuresRef = static_cast<int>(keypointsRef.size());
    result.stats.featuresMov = static_cast<int>(keypointsMov.size());

    const int minFeatures = 20;
    if (static_cast<int>(keypointsRef.size()) < minFeatures || static_cast<int>(keypointsMov.size()) < minFeatures) {
        result.code = kErrAlignInsufficientFeatures;
        result.message = "features ref=" + std::to_string(keypointsRef.size()) +
                         " mov=" + std::to_string(keypointsMov.size());
        return result;
    }

    const int words = detail::clampi(config.descriptorBytes / 8, 1, 8);
    const auto matches = detail::matchKeypoints(keypointsRef, keypointsMov, config.matchRatio, words);
    result.stats.matches = static_cast<int>(matches.size());
    if (matches.size() < 6) {
        result.code = kErrAlignFewMatches;
        result.message = "matches=" + std::to_string(matches.size());
        return result;
    }

    std::vector<detail::Pt> src;
    std::vector<detail::Pt> dst;
    src.reserve(matches.size());
    dst.reserve(matches.size());
    for (const auto& match : matches) {
        const auto& refPoint = keypointsRef[static_cast<size_t>(match.referenceIndex)];
        const auto& movPoint = keypointsMov[static_cast<size_t>(match.movingIndex)];
        src.push_back(detail::Pt{movPoint.x, movPoint.y});
        dst.push_back(detail::Pt{refPoint.x, refPoint.y});
    }

    const auto fit = detail::ransacAffine(src, dst, config, std::max(0.5, config.ransacThresholdPx));
    if (!fit || fit->inliers.size() < 3) {
        result.code = kErrAlignDegenerate;
        result.message = "RANSAC found no consistent affine model";
        return result;
    }

    result.stats.inliers = static_cast<int>(fit->inliers.size());
    result.stats.inlierRatio = static_cast<double>(fit->inliers.size()) / static_cast<double>(matches.size());
    if (result.stats.inliers < std::max(6, config.minInliers) || result.stats.inlierRatio < config.minInlierRatio) {
        result.code = kErrAlignLowInliers;
        result.message = "inliers=" + std::to_string(result.stats.inliers) +
                         " ratio=" + std::to_string(result.stats.inlierRatio);
        return result;
    }

    if (!plausible(fit->model)) {
        result.code = kErrAlignDegenerate;
        result.message = "affine model is not plausible";
        return result;
    }

    result.transform = fit->model;
    result.stats.ncc = detail::nccOverlap(grayRef, grayMov, result.transform, 2);
    if (result.stats.ncc < config.minNcc) {
        result.code = kErrAlignLowCorrelation;
        result.message = "ncc=" + std::to_string(result.stats.ncc);
        return result;
    }

    if (inliers) {
        inliers->reference.clear();
        inliers->moving.clear();
        inliers->reference.reserve(fit->inliers.size());
        inliers->moving.reserve(fit->inliers.size());
        for (int index : fit->inliers) {
            inliers->moving.push_back(src[static_cast<size_t>(index)]);
            inliers->reference.push_back(dst[static_cast<size_t>(index)]);
        }
    }

    result.stats.trusted = true;
    return result;
}

}

AlignResult estimateAffine(const ArgbImage& reference, const ArgbImage& moving, const AlignConfig& config) {
    return detail::estimateAffineWithInliers(reference, moving, config, nullptr);
}

}
