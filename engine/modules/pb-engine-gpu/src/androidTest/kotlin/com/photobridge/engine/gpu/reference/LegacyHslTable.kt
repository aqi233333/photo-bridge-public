package com.photobridge.engine.gpu.reference

import com.photobridge.core.model.ToneParameters
import com.photobridge.core.model.ToneParameters.NativeLayout
import kotlin.math.abs

internal class LegacyHslTable private constructor(
    val active: Boolean,
    private val dh: FloatArray,
    private val ks: FloatArray,
    private val kl: FloatArray,
) {
    fun dhAt(i: Int): Float = dh[i]

    fun ksAt(i: Int): Float = ks[i]

    fun klAt(i: Int): Float = kl[i]

    fun floatRgba(): FloatArray {
        val out = FloatArray(SIZE * 4)
        var o = 0
        for (i in 0 until SIZE) {
            out[o++] = dh[i]
            out[o++] = ks[i]
            out[o++] = kl[i]
            out[o++] = 1f
        }
        return out
    }

    companion object {
        const val SIZE = 361
        private val CENTERS = floatArrayOf(0f, 30f, 60f, 120f, 180f, 240f, 270f, 300f)
        private const val SUPPORT = 60f

        fun build(parameters: ToneParameters): LegacyHslTable {
            val values = parameters.toNative()
            val hsl = FloatArray(24) { values[NativeLayout.HSL_START + it].toFloat() }
            var active = false
            for (v in hsl) if (abs(v) > 0.01f) active = true
            val dh = FloatArray(SIZE)
            val ks = FloatArray(SIZE)
            val kl = FloatArray(SIZE)
            if (active) {
                val w = FloatArray(8)
                for (i in 0 until SIZE) {
                    weights((i % 360).toFloat(), w)
                    var a = 0f
                    var b = 0f
                    var c = 0f
                    for (band in 0 until 8) {
                        a += w[band] * hsl[band * 3]
                        b += w[band] * hsl[band * 3 + 1]
                        c += w[band] * hsl[band * 3 + 2]
                    }
                    dh[i] = a * 0.30f
                    ks[i] = (1f + b * 0.008f).coerceIn(0f, 2.0f)
                    kl[i] = (1f + c * 0.008f).coerceIn(0.35f, 2.2f)
                }
            } else {
                dh.fill(0f)
                ks.fill(1f)
                kl.fill(1f)
            }
            return LegacyHslTable(active, dh, ks, kl)
        }

        fun weights(
            hue: Float,
            out: FloatArray,
        ) {
            var sum = 0f
            for (i in 0 until 8) {
                var d = hue - CENTERS[i]
                if (d < 0f) d = -d
                if (d > 180f) d = 360f - d
                val k = 1f - d / SUPPORT
                if (k <= 0f) {
                    out[i] = 0f
                    continue
                }
                val w = k * k * (3f - 2f * k)
                out[i] = w
                sum += w
            }
            if (sum > 1e-6f) {
                for (i in 0 until 8) out[i] /= sum
            }
        }
    }
}
