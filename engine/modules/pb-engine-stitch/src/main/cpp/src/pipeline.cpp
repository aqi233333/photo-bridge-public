#include "pb_align.h"
#include "pb_astro.h"
#include "pb_composite.h"
#include "pb_global.h"
#include "pb_stack.h"

#include <chrono>
#include <cmath>
#include <string_view>

namespace pbstitch {

ArgbImage compositeCpu(
    const std::vector<ArgbImage>& frames,
    const std::vector<Affine>& transforms,
    const CanvasPlan& canvas,
    const StitchConfig& config,
    ProgressFn progress,
    CancelFn cancel) {
    if (frames.empty() || frames.size() != transforms.size()) {
        throw std::runtime_error(kErrFrameInvalid);
    }
    if (detail::isAstro(config.mode)) {
        return detail::compositeAstroCpu(detail::MemoryFrameSource(frames), transforms, canvas, config, progress, cancel);
    }
    std::vector<detail::FramePlacement> placements;
    placements.reserve(frames.size());
    for (size_t i = 0; i < frames.size(); ++i) {
        const ArgbImage& frame = frames[i];
        if (frame.width <= 0 || frame.height <= 0 ||
            frame.argb.size() != static_cast<size_t>(frame.width) * frame.height) {
            throw std::runtime_error(kErrFrameInvalid);
        }
        const Affine frameToCanvas = transforms[i].then(Affine::translation(canvas.offsetX, canvas.offsetY));
        if (!frameToCanvas.invertible()) throw std::runtime_error(kErrGeometryInvalid);
        detail::FramePlacement placement;
        placement.image = &frame;
        placement.canvasToFrame = frameToCanvas.inverse();
        placements.push_back(placement);
    }
    if (config.mode != StitchMode::Panorama) {
        const auto fusion = detail::prepareStackFusion(frames, transforms, canvas, config, cancel);
        for (size_t i = 0; i < placements.size(); ++i) placements[i].gain = fusion.gains[i];
    }
    return detail::compositeTiles(placements, canvas, config, std::move(progress), std::move(cancel));
}

StitchPlan planStitch(
    const std::vector<ArgbImage>& frames,
    const StitchConfig& config,
    ProgressFn progress,
    CancelFn cancel) {
    for (const auto& frame : frames) {
        if (frame.width <= 0 || frame.height <= 0 ||
            frame.argb.size() != size_t(frame.width) * frame.height) {
            StitchPlan invalid;
            invalid.code = kErrFrameInvalid;
            invalid.message = "frame buffer does not match its size";
            return invalid;
        }
    }
    return detail::planRegions(detail::MemoryFrameSource(frames), config, progress, cancel);
}

StitchPlan detail::planRegions(const FrameSource& frames, const StitchConfig& config,
                               const ProgressFn& progress, const CancelFn& cancel) {
    StitchPlan plan;
    if (static_cast<int>(frames.count()) < 2) {
        plan.code = kErrTooFewFrames;
        plan.message = "need at least 2 frames";
        return plan;
    }
    if (static_cast<int>(frames.count()) > config.maxFrames) {
        plan.code = kErrTooManyFrames;
        plan.message = "more than " + std::to_string(config.maxFrames) + " frames";
        return plan;
    }
    if (config.workingLongEdge < 64) {
        plan.code = kErrFrameInvalid;
        plan.message = "workingLongEdge is too small";
        return plan;
    }

    int maxLongEdge = 0;
    std::vector<std::pair<int, int>> sizes;
    sizes.reserve(frames.count());
    for (size_t i = 0; i < frames.count(); ++i) {
        const auto frame = frames.dimensions(i);
        sizes.emplace_back(frame.width, frame.height);
        maxLongEdge = std::max({maxLongEdge, frame.width, frame.height});
    }

    if (cancel && cancel()) {
        plan.code = kErrCancelled;
        plan.message = "cancelled";
        return plan;
    }

    if (detail::isAstro(config.mode)) {
        if (frames.count() > detail::kMaxAstroBatch) {
            plan.code = kErrTooManyFrames;
            plan.message = "astronomy batch limit exceeded";
            return plan;
        }
        try {
            return detail::planAstro(frames, config, progress, cancel);
        } catch (const std::runtime_error& e) {
            if (std::string_view(e.what()) != kErrCancelled) throw;
            plan.code = kErrCancelled;
            plan.message = "cancelled";
            return plan;
        }
    }

    const double factor = std::min(1.0, static_cast<double>(config.workingLongEdge) / std::max(1, maxLongEdge));
    std::vector<ArgbImage> working;
    working.reserve(frames.count());
    try {
        for (size_t i = 0; i < frames.count(); ++i) {
            if (cancel && cancel()) throw std::runtime_error(kErrCancelled);
            const auto dimensions = frames.dimensions(i);
            const int w = std::max(1, static_cast<int>(std::lround(dimensions.width * factor)));
            const int h = std::max(1, static_cast<int>(std::lround(dimensions.height * factor)));
            working.push_back(resizeArgb(*frames.full(i), w, h));
        }
    } catch (const std::exception& e) {
        plan.code = e.what();
        plan.message = "frame normalization failed";
        return plan;
    }

    if (config.mode != StitchMode::Panorama) {
        try {
            return detail::planStack(frames, working, factor, config, progress, cancel);
        } catch (const std::runtime_error& e) {
            if (std::string_view(e.what()) != kErrCancelled) throw;
            plan.code = kErrCancelled;
            plan.message = "cancelled";
            return plan;
        }
    }

    const int frameCount = static_cast<int>(working.size());
    plan.workingWidth = working.front().width;
    plan.workingHeight = working.front().height;
    plan.transforms.assign(static_cast<size_t>(frameCount), Affine::identity());
    plan.pairs.reserve(static_cast<size_t>(frameCount - 1));
    std::vector<detail::Link> links;
    links.reserve(static_cast<size_t>(frameCount - 1));

    for (int i = 1; i < frameCount; ++i) {
        if (cancel && cancel()) {
            plan.code = kErrCancelled;
            plan.message = "cancelled";
            return plan;
        }
        detail::Link link;
        link.referenceIndex = i - 1;
        link.movingIndex = i;
        const AlignResult pair = detail::estimateAffineWithInliers(
            working[static_cast<size_t>(i - 1)],
            working[static_cast<size_t>(i)],
            config.align,
            &link);
        plan.pairs.push_back(pair.stats);
        if (!pair.ok()) {
            plan.code = pair.code;
            plan.message = "pair " + std::to_string(i) + "->" + std::to_string(i - 1) + ": " + pair.message;
            return plan;
        }
        plan.transforms[static_cast<size_t>(i)] =
            pair.transform.then(plan.transforms[static_cast<size_t>(i - 1)]);
        links.push_back(std::move(link));
        if (progress) {
            progress("align", static_cast<double>(i) / static_cast<double>(frameCount - 1));
        }
    }

    detail::refineTransforms(plan.transforms, links);

    if (factor < 1.0) {
        const double inv = 1.0 / factor;
        for (Affine& transform : plan.transforms) {
            transform.tx *= inv;
            transform.ty *= inv;
        }
    }

    try {
        plan.canvas = planCanvas(plan.transforms, sizes, config);
    } catch (const std::exception& e) {
        plan.code = e.what();
        plan.message = "cannot plan the output canvas";
        return plan;
    }
    return plan;
}

StitchResult detail::stitchWithCompositor(
    const std::vector<ArgbImage>& frames,
    const StitchConfig& config,
    const ProgressFn& progress,
    const CancelFn& cancel,
    const detail::CompositeFn& composite) {
    StitchResult result;
    const auto started = std::chrono::steady_clock::now();

    ProgressFn planProgress;
    if (progress) {
        planProgress = [&progress](const char* stage, double fraction) {
            progress(stage, 0.65 * detail::clampd(fraction, 0.0, 1.0));
        };
    }

    StitchPlan plan = planStitch(frames, config, planProgress, cancel);
    if (!plan.ok()) {
        result.code = plan.code;
        result.message = plan.message;
        return result;
    }

    ProgressFn compositeProgress;
    if (progress) {
        compositeProgress = [&progress](const char* stage, double fraction) {
            progress(stage, 0.65 + 0.35 * detail::clampd(fraction, 0.0, 1.0));
        };
    }

    try {
        result.image = composite(frames, plan.transforms, plan.canvas, config, compositeProgress, cancel);
        if (cancel && cancel()) throw std::runtime_error(kErrCancelled);
    } catch (const std::bad_alloc&) {
        result.code = kErrBudgetExceeded;
        result.message = "insufficient native working memory";
        return result;
    } catch (const std::exception& e) {
        result.code = e.what();
        result.message = "composite failed";
        return result;
    }

    result.diagnostics.transforms = std::move(plan.transforms);
    result.diagnostics.pairs = std::move(plan.pairs);
    result.diagnostics.canvas = plan.canvas;
    result.diagnostics.workingWidth = plan.workingWidth;
    result.diagnostics.workingHeight = plan.workingHeight;
    const auto finished = std::chrono::steady_clock::now();
    result.diagnostics.totalMs = std::chrono::duration<double, std::milli>(finished - started).count();
    return result;
}

StitchResult stitchCpu(
    const std::vector<ArgbImage>& frames,
    const StitchConfig& config,
    ProgressFn progress,
    CancelFn cancel) {
    return detail::stitchWithCompositor(frames, config, progress, cancel, compositeCpu);
}

}
