package com.photobridge.stitch

import com.photobridge.stitch.nativebridge.NativeCallbacks
import com.photobridge.stitch.nativebridge.NativeResult

internal object NativeBridge {
    fun alignInts(config: AlignConfig): IntArray = intArrayOf(
        config.maxFeatures,
        config.pyramidLevels,
        config.fastThreshold,
        config.descriptorBytes,
        config.ransacIterations,
        config.minInliers,
        config.seed.toInt(),
        (config.seed ushr 32).toInt(),
    )

    fun alignDoubles(config: AlignConfig): DoubleArray = doubleArrayOf(
        config.matchRatio.toDouble(),
        config.ransacThresholdPx,
        config.minInlierRatio,
        config.minNcc,
    )

    fun callbacks(
        progress: ((String, Double) -> Unit)?,
        isCancelled: (() -> Boolean)?,
    ): NativeCallbacks? {
        if (progress == null && isCancelled == null) return null
        return object : NativeCallbacks {
            override fun onProgress(stage: String, fraction: Double) {
                progress?.invoke(stage, fraction)
            }

            override fun isCancelled(): Boolean = isCancelled?.invoke() ?: false
        }
    }

    fun throwIfError(result: NativeResult) {
        val code = result.code ?: return
        throw StitchException(code, result.message.orEmpty())
    }

    fun transforms(values: DoubleArray?): List<AffineTransform> {
        if (values == null) return emptyList()
        require(values.size % 6 == 0) { "transform array length must be a multiple of 6" }
        return List(values.size / 6) { i ->
            val o = i * 6
            AffineTransform(
                a = values[o],
                b = values[o + 1],
                tx = values[o + 2],
                c = values[o + 3],
                d = values[o + 4],
                ty = values[o + 5],
            )
        }
    }

    fun stats(pairs: DoubleArray?): List<AlignStats> {
        if (pairs == null) return emptyList()
        require(pairs.size % 8 == 0) { "pair stats length must be a multiple of 8" }
        return List(pairs.size / 8) { i ->
            val o = i * 8
            AlignStats(
                featuresRef = pairs[o].toInt(),
                featuresMov = pairs[o + 1].toInt(),
                matches = pairs[o + 2].toInt(),
                inliers = pairs[o + 3].toInt(),
                inlierRatio = pairs[o + 4],
                ncc = pairs[o + 5],
                trusted = pairs[o + 6] != 0.0,
                refinementRms = pairs[o + 7].takeIf { it >= 0.0 },
            )
        }
    }

    fun canvas(result: NativeResult): CanvasPlan = CanvasPlan(
        width = result.canvasWidth,
        height = result.canvasHeight,
        offsetX = result.offsetX,
        offsetY = result.offsetY,
        referenceIndex = result.referenceIndex.takeIf { it >= 0 },
        rejectedMask = result.rejectedMask,
    )

    fun stitch(result: NativeResult): StitchResult {
        val diagnostics = diagnostics(result)
        return StitchResult(image(result), diagnostics)
    }

    fun diagnostics(result: NativeResult): StitchDiagnostics {
        throwIfError(result)
        return StitchDiagnostics(
            transforms = transforms(result.transforms),
            pairs = stats(result.pairs),
            canvas = canvas(result),
            workingWidth = result.workingWidth,
            workingHeight = result.workingHeight,
            totalMs = result.totalMs,
            backend = result.backend,
            fallbackReason = result.fallbackReason,
        )
    }

    fun image(result: NativeResult): StitchFrame {
        val argb = result.argb
            ?: throw StitchException("STITCH_INTERNAL_ERROR", "native result has no image")
        return StitchFrame(result.width, result.height, argb)
    }
}
