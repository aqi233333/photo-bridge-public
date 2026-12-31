package com.photobridge.app.prototype.domain

import com.photobridge.core.model.ToneCurve
import com.photobridge.core.model.ToneCurvePoint
import kotlin.math.abs
import kotlin.math.max

data class ColorCast(
    val r: Float,
    val g: Float,
    val b: Float,
    val samples: Int,
) {
    val mean: Float get() = (r + g + b) / 3f
    val deltaR: Float get() = r - mean
    val deltaG: Float get() = g - mean
    val deltaB: Float get() = b - mean
    val maxDelta: Float get() = max(abs(deltaR), max(abs(deltaG), abs(deltaB)))
    val neutral: Boolean get() = maxDelta < NEUTRAL_THRESHOLD

    fun correction(channel: Int): Float {
        if (neutral) return 0f
        val delta = when (channel) {
            0 -> deltaR
            1 -> deltaG
            else -> deltaB
        }
        return (-delta * CORRECTION_GAIN).coerceIn(-MAX_CORRECTION, MAX_CORRECTION)
    }

    companion object {
        const val MIN_SAMPLES = 24
        const val NEUTRAL_THRESHOLD = 0.006f
        const val CORRECTION_GAIN = 0.95f
        const val MAX_CORRECTION = 0.14f

        fun from(sums: DoubleArray, count: Int): ColorCast? {
            if (count < MIN_SAMPLES || sums.size < 3) return null
            val inv = 1.0 / count
            return ColorCast(
                r = (sums[0] * inv).toFloat().coerceIn(0f, 1f),
                g = (sums[1] * inv).toFloat().coerceIn(0f, 1f),
                b = (sums[2] * inv).toFloat().coerceIn(0f, 1f),
                samples = count,
            )
        }
    }
}

data class DeGreyAnalysis(
    val blackPoint: Float,
    val whitePoint: Float,
    val shadow: ColorCast? = null,
    val highlight: ColorCast? = null,
) {
    val usable: Boolean get() = whitePoint - blackPoint >= 0.02f
    val toneStretch: Boolean get() = blackPoint > 0.004f || whitePoint < 0.996f
    val hasCast: Boolean get() = shadow?.neutral == false || highlight?.neutral == false
}

object DeGrey {
    const val CLIP_FRACTION = 0.0035f
    const val SHADOW_LIMIT = 0.30f
    const val HIGHLIGHT_LIMIT = 0.70f
    private const val CLIP_FLOOR = 0.015f
    private const val CLIP_CEIL = 0.985f
    private const val CURVE_SAMPLES = 16

    fun isShadowSample(luma: Float): Boolean = luma in CLIP_FLOOR..SHADOW_LIMIT
    fun isHighlightSample(luma: Float): Boolean = luma in HIGHLIGHT_LIMIT..CLIP_CEIL

    fun toneLimits(luma: IntArray, total: Int): Pair<Float, Float> {
        if (luma.size != 64 || total <= 0) return 0f to 1f
        val target = max(1, (total * CLIP_FRACTION).toInt())
        var cumulative = 0
        var lowBucket = 0
        for (i in 0 until 64) {
            cumulative += luma[i]
            if (cumulative >= target) {
                lowBucket = i
                break
            }
        }
        cumulative = 0
        var highBucket = 63
        for (i in 63 downTo 0) {
            cumulative += luma[i]
            if (cumulative >= target) {
                highBucket = i
                break
            }
        }
        val black = (lowBucket / 63f).coerceIn(0f, 0.45f)
        val white = (highBucket / 63f).coerceIn(0.55f, 1f)
        if (white - black < 0.05f) return 0f to 1f
        return black to white
    }

    fun applyTone(recipe: Recipe, analysis: DeGreyAnalysis): Recipe {
        if (!analysis.usable || !analysis.toneStretch) return recipe
        val oldRange = recipe.whitePoint - recipe.blackPoint
        val nextBlack = (recipe.blackPoint + analysis.blackPoint * oldRange).coerceIn(0f, 0.49f)
        val nextWhite = (recipe.blackPoint + analysis.whitePoint * oldRange).coerceIn(0.51f, 1f)
        if (nextBlack == recipe.blackPoint && nextWhite == recipe.whitePoint) return recipe
        return recipe.copy(blackPoint = nextBlack, whitePoint = nextWhite)
    }

    fun applyCast(recipe: Recipe, analysis: DeGreyAnalysis): Recipe {
        if (!analysis.usable || !analysis.hasCast) return recipe
        var next = recipe
        for (channel in 0 until 3) {
            val shadow = analysis.shadow?.correction(channel) ?: 0f
            val highlight = analysis.highlight?.correction(channel) ?: 0f
            if (abs(shadow) < 1e-5f && abs(highlight) < 1e-5f) continue
            val previous = recipe.channelCurve(channel)
            val points = List(CURVE_SAMPLES) { index ->
                val x = index.toDouble() / (CURVE_SAMPLES - 1)
                val current = ToneCurve.evaluate(previous, x).toFloat()
                val output = (current + shadow * shadowWeight(current) + highlight * highlightWeight(current))
                    .coerceIn(0f, 1f)
                ToneCurvePoint(x, output.toDouble())
            }
            val curve = if (points.all { abs(it.y - it.x) < 5e-4 }) {
                ToneCurve.IDENTITY
            } else {
                ToneCurve.validate(points)
            }
            next = next.withChannelCurve(channel, curve)
        }
        return next
    }

    private fun shadowWeight(u: Float): Float =
        smoothstep(0f, 0.03f, u) * (1f - smoothstep(0.18f, 0.45f, u))

    private fun highlightWeight(u: Float): Float =
        smoothstep(0.55f, 0.78f, u) * (1f - smoothstep(0.94f, 1f, u))

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
