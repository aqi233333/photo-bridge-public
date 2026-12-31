package com.photobridge.engine.gpu.reference

import com.photobridge.core.model.ToneParameters
import com.photobridge.core.model.ToneParameters.NativeLayout
import kotlin.math.max
import kotlin.math.pow

internal class LegacyToneLut private constructor(
    private val table: FloatArray,
) {
    fun value(channel: Int, index: Int): Float = table[channel * SIZE + index]

    fun map(channel: Int, x: Float): Float {
        val clamped = x.coerceIn(0f, 1f)
        val f = clamped * (SIZE - 1)
        var i = f.toInt()
        if (i > SIZE - 2) i = SIZE - 2
        val row = channel * SIZE
        return table[row + i] + (table[row + i + 1] - table[row + i]) * (f - i)
    }

    fun floatRgba(): FloatArray {
        val out = FloatArray(SIZE * 3 * 4)
        var o = 0
        for (row in 0 until 3) {
            for (i in 0 until SIZE) {
                out[o++] = table[row * SIZE + i]
                out[o++] = 0f
                out[o++] = 0f
                out[o++] = 1f
            }
        }
        return out
    }

    companion object {
        const val SIZE = 2048

        fun build(parameters: ToneParameters): LegacyToneLut {
            val values = parameters.toNative()
            val exposure = values[NativeLayout.EXPOSURE]
            val temperature = values[NativeLayout.TEMPERATURE]
            val tint = values[NativeLayout.TINT]
            val blackPoint = values[NativeLayout.BLACK_POINT]
            val whitePoint = values[NativeLayout.WHITE_POINT]
            val gamma = values[NativeLayout.GAMMA]
            val contrast = values[NativeLayout.CONTRAST]
            val fade = values[NativeLayout.FADE]
            val curve = values.copyOfRange(NativeLayout.CURVE_START, NativeLayout.CHANNEL_CURVE_START)
            val channelCurves =
                Array(NativeLayout.CHANNEL_COUNT) { channel ->
                    val start = NativeLayout.CHANNEL_CURVE_START + channel * NativeLayout.CHANNEL_CURVE_COUNT
                    values.copyOfRange(start, start + NativeLayout.CHANNEL_CURVE_COUNT)
                }
            val table = FloatArray(SIZE * 3)
            for (channel in 0 until 3) {
                for (i in 0 until SIZE) {
                    var value =
                        channelValue(
                            i.toFloat() / (SIZE - 1),
                            channel,
                            exposure,
                            temperature,
                            tint,
                            blackPoint,
                            whitePoint,
                            gamma,
                            contrast,
                            fade,
                        ).toDouble()
                    value = sampleCurve(curve, value)
                    value = sampleCurve(channelCurves[channel], value)
                    table[channel * SIZE + i] = value.coerceIn(0.0, 1.0).toFloat()
                }
            }
            return LegacyToneLut(table)
        }

        private fun sampleCurve(curve: DoubleArray, x: Double): Double {
            if (curve.size < 2) return x
            val f = x.coerceIn(0.0, 1.0) * (curve.size - 1)
            var i = f.toInt()
            if (i > curve.size - 2) i = curve.size - 2
            return curve[i] + (curve[i + 1] - curve[i]) * (f - i)
        }

        private fun channelValue(
            v: Float,
            channel: Int,
            exposure: Double,
            temperature: Double,
            tint: Double,
            blackPoint: Double,
            whitePoint: Double,
            gamma: Double,
            contrast: Double,
            fade: Double,
        ): Float {
            val offset =
                when (channel) {
                    0 -> 0.22 * temperature / 100.0
                    1 -> -0.12 * tint / 100.0
                    else -> -0.22 * temperature / 100.0
                }
            val gain = 2.0.pow(exposure + offset).toFloat()
            var o = linearToSrgb(srgbToLinear(v) * gain)
            if (blackPoint != 0.0 || whitePoint != 1.0 || gamma != 1.0) {
                val range = whitePoint - blackPoint
                if (range > 1e-6) {
                    val invGamma = 1.0 / max(gamma, 1e-4)
                    o = ((o.toDouble() - blackPoint) / range).coerceIn(0.0, 1.0).pow(invGamma).toFloat()
                }
            }
            if (contrast != 0.0) {
                val a = 2.0.pow(contrast / 100.0)
                o = sCurve(o, a).toFloat()
            }
            if (fade > 0.0) {
                o = (fade + (1.0 - fade) * o.toDouble()).toFloat()
            }
            return o
        }

        private fun srgbToLinear(c: Float): Float =
            if (c <= 0.04045f) {
                c / 12.92f
            } else {
                ((c + 0.055f) / 1.055f).pow(2.4f)
            }

        private fun linearToSrgb(c: Float): Float =
            if (c <= 0.0031308f) {
                c * 12.92f
            } else {
                1.055f * c.pow(1.0f / 2.4f) - 0.055f
            }

        private fun sCurve(x: Float, a: Double): Double {
            val xx = x.toDouble().coerceIn(0.0, 1.0)
            val p = xx.pow(a)
            val q = (1.0 - xx).pow(a)
            return p / (p + q + 1e-12)
        }
    }
}
