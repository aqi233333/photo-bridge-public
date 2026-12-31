package com.photobridge.stitch

import com.photobridge.stitch.nativebridge.nativeAlign
import com.photobridge.stitch.nativebridge.nativeComposite
import com.photobridge.stitch.nativebridge.nativePlan
import com.photobridge.stitch.nativebridge.nativeStitch

object StitchEngine {
    fun stitch(
        frames: List<StitchFrame>,
        config: StitchConfig = StitchConfig(),
        progress: ((String, Double) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null,
    ): StitchResult {
        val packed = packFrames(frames)
        val result = nativeStitch(
            frames = packed.pixels,
            widths = packed.widths,
            heights = packed.heights,
            workingLongEdge = config.workingLongEdge,
            maxFrames = config.maxFrames,
            featherFraction = config.featherFraction,
            featherMinPx = config.featherMinPx,
            fillArgb = config.fillArgb,
            maxOutputPixels = config.maxOutputPixels,
            mode = config.mode.nativeId,
            exposureBlend = config.exposureBlend.nativeId,
            astroBlend = config.astroBlend.nativeId,
            alignInts = NativeBridge.alignInts(config.align),
            alignDoubles = NativeBridge.alignDoubles(config.align),
            useGpu = config.useGpu,
            requireGpu = config.requireGpu,
            gpuMinOutputPixels = config.gpuMinOutputPixels,
            callbacks = NativeBridge.callbacks(progress, isCancelled),
        )
        return NativeBridge.stitch(result)
    }

    fun plan(
        frames: List<StitchFrame>,
        config: StitchConfig = StitchConfig(),
        progress: ((String, Double) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null,
    ): StitchPlan {
        val packed = packFrames(frames)
        val result = nativePlan(
            frames = packed.pixels,
            widths = packed.widths,
            heights = packed.heights,
            workingLongEdge = config.workingLongEdge,
            maxFrames = config.maxFrames,
            featherFraction = config.featherFraction,
            featherMinPx = config.featherMinPx,
            fillArgb = config.fillArgb,
            maxOutputPixels = config.maxOutputPixels,
            mode = config.mode.nativeId,
            exposureBlend = config.exposureBlend.nativeId,
            astroBlend = config.astroBlend.nativeId,
            alignInts = NativeBridge.alignInts(config.align),
            alignDoubles = NativeBridge.alignDoubles(config.align),
            callbacks = NativeBridge.callbacks(progress, isCancelled),
        )
        NativeBridge.throwIfError(result)
        return StitchPlan(
            frames = frames,
            transforms = NativeBridge.transforms(result.transforms),
            pairs = NativeBridge.stats(result.pairs),
            canvas = NativeBridge.canvas(result),
            workingWidth = result.workingWidth,
            workingHeight = result.workingHeight,
            config = config,
        )
    }

    fun compositeCpu(
        plan: StitchPlan,
        config: StitchConfig = plan.config,
        progress: ((String, Double) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null,
    ): StitchFrame {
        require(config.mode == plan.config.mode) { "Composite mode must match the plan" }
        val pixels = Array(plan.frames.size) { plan.frames[it].argb }
        val widths = IntArray(plan.frames.size) { plan.frames[it].width }
        val heights = IntArray(plan.frames.size) { plan.frames[it].height }
        val transforms = DoubleArray(plan.transforms.size * 6)
        plan.transforms.forEachIndexed { i, m ->
            val o = i * 6
            transforms[o] = m.a
            transforms[o + 1] = m.b
            transforms[o + 2] = m.tx
            transforms[o + 3] = m.c
            transforms[o + 4] = m.d
            transforms[o + 5] = m.ty
        }
        val result = nativeComposite(
            frames = pixels,
            widths = widths,
            heights = heights,
            transforms = transforms,
            canvasWidth = plan.canvas.width,
            canvasHeight = plan.canvas.height,
            offsetX = plan.canvas.offsetX,
            offsetY = plan.canvas.offsetY,
            referenceIndex = plan.canvas.referenceIndex ?: -1,
            rejectedMask = plan.canvas.rejectedMask,
            mode = config.mode.nativeId,
            exposureBlend = config.exposureBlend.nativeId,
            astroBlend = config.astroBlend.nativeId,
            featherFraction = config.featherFraction,
            featherMinPx = config.featherMinPx,
            fillArgb = config.fillArgb,
            callbacks = NativeBridge.callbacks(progress, isCancelled),
        )
        NativeBridge.throwIfError(result)
        return NativeBridge.image(result)
    }

    fun align(
        reference: StitchFrame,
        moving: StitchFrame,
        config: AlignConfig = AlignConfig(),
    ): AlignResult {
        val result = nativeAlign(
            referencePixels = reference.argb,
            referenceWidth = reference.width,
            referenceHeight = reference.height,
            movingPixels = moving.argb,
            movingWidth = moving.width,
            movingHeight = moving.height,
            alignInts = NativeBridge.alignInts(config),
            alignDoubles = NativeBridge.alignDoubles(config),
        )
        val stats = NativeBridge.stats(result.pairs).firstOrNull()
            ?: AlignStats(0, 0, 0, 0, 0.0, 0.0, false)
        val transform = NativeBridge.transforms(result.transforms).firstOrNull()
            ?: AffineTransform.identity()
        return AlignResult(transform, stats, result.code, result.message)
    }

    private class PackedFrames(
        val pixels: Array<IntArray>,
        val widths: IntArray,
        val heights: IntArray,
    )

    private fun packFrames(frames: List<StitchFrame>): PackedFrames {
        require(frames.isNotEmpty()) { "at least one frame is required" }
        return PackedFrames(
            pixels = Array(frames.size) { frames[it].argb },
            widths = IntArray(frames.size) { frames[it].width },
            heights = IntArray(frames.size) { frames[it].height },
        )
    }
}
