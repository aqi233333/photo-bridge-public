package com.photobridge.app.prototype.data

import com.photobridge.core.model.CubeLut
import kotlin.math.min
import kotlin.math.roundToInt

object CubeLutSampler {

    fun applyPixels(
        pixels: IntArray,
        lut: CubeLut,
        amount: Float = 1f,
    ): IntArray {
        val mix = if (amount.isFinite()) amount.coerceIn(0f, 1f) else 1f
        if (mix <= 0f || lut.size < 2) return pixels.copyOf()
        val n = lut.size
        val maxIndex = n - 1
        val samples = lut.copySamples()
        val out = IntArray(pixels.size)
        for (i in pixels.indices) {
            val p = pixels[i]
            val or = (p shr 16) and 0xFF
            val og = (p shr 8) and 0xFF
            val ob = p and 0xFF
            val fr = or / 255f * maxIndex
            val fg = og / 255f * maxIndex
            val fb = ob / 255f * maxIndex
            val r0 = fr.toInt().coerceIn(0, maxIndex)
            val g0 = fg.toInt().coerceIn(0, maxIndex)
            val b0 = fb.toInt().coerceIn(0, maxIndex)
            val r1 = min(r0 + 1, maxIndex)
            val g1 = min(g0 + 1, maxIndex)
            val b1 = min(b0 + 1, maxIndex)
            val dr = fr - r0
            val dg = fg - g0
            val db = fb - b0
            val rowG0 = (b0 * n + g0) * n
            val rowG1 = (b0 * n + g1) * n
            val rowG0B1 = (b1 * n + g0) * n
            val rowG1B1 = (b1 * n + g1) * n
            val i000 = (rowG0 + r0) * 3
            val i100 = (rowG0 + r1) * 3
            val i010 = (rowG1 + r0) * 3
            val i110 = (rowG1 + r1) * 3
            val i001 = (rowG0B1 + r0) * 3
            val i101 = (rowG0B1 + r1) * 3
            val i011 = (rowG1B1 + r0) * 3
            val i111 = (rowG1B1 + r1) * 3
            val w000 = (1 - dr) * (1 - dg) * (1 - db)
            val w100 = dr * (1 - dg) * (1 - db)
            val w010 = (1 - dr) * dg * (1 - db)
            val w110 = dr * dg * (1 - db)
            val w001 = (1 - dr) * (1 - dg) * db
            val w101 = dr * (1 - dg) * db
            val w011 = (1 - dr) * dg * db
            val w111 = dr * dg * db
            fun channel(offset: Int, original: Int): Int {
                val v =
                    samples[i000 + offset] * w000 + samples[i100 + offset] * w100 +
                        samples[i010 + offset] * w010 + samples[i110 + offset] * w110 +
                        samples[i001 + offset] * w001 + samples[i101 + offset] * w101 +
                        samples[i011 + offset] * w011 + samples[i111 + offset] * w111
                val sampled = (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
                if (mix >= 1f) return sampled
                return (original + (sampled - original) * mix).roundToInt().coerceIn(0, 255)
            }
            out[i] = (p and -0x1000000) or
                (channel(0, or) shl 16) or (channel(1, og) shl 8) or channel(2, ob)
        }
        return out
    }
}
