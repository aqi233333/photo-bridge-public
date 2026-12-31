package com.photobridge.engine.gpu.reference

import com.photobridge.engine.color.PortraitBlemishKernel
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal object LegacyBlemishRepair {
    fun repair(
        pixels: IntArray,
        roiWidth: Int,
        roiHeight: Int,
        roiX: Int,
        roiY: Int,
        imageWidth: Int,
        imageHeight: Int,
        skin: FloatArray,
        protectLow: BooleanArray,
        candidates: List<PortraitBlemishKernel.Point>,
        strength: Double,
        faceWidth: Double,
        corrected: Boolean,
        isCurrent: () -> Boolean,
    ): IntArray {
        val output = pixels.copyOf()
        fun current() {
            if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
        }
        if (strength <= 0.0) return output
        val rb = scaled(faceWidth, 5)
        val rin = max(1, rb - 1)
        val blocked = BooleanArray(roiWidth * roiHeight)
        for (candidate in candidates) {
            current()
            val cx = candidate.x
            val cy = candidate.y
            if (cx < rb || cy < rb || cx + rb >= imageWidth || cy + rb >= imageHeight) continue
            val lcx = cx - roiX
            val lcy = cy - roiY
            if (lcx < rb || lcy < rb || lcx + rb >= roiWidth || lcy + rb >= roiHeight) continue
            if (blocked[lcy * roiWidth + lcx]) continue
            val side = rb * 2 + 1
            val side3 = side * 3
            val f = FloatArray(side * side * 3)
            val fixed = BooleanArray(side * side)
            var ringR = 0.0
            var ringG = 0.0
            var ringB = 0.0
            var ringCount = 0
            for (dy in -rb..rb) {
                for (dx in -rb..rb) {
                    val si = (lcy + dy) * roiWidth + lcx + dx
                    val li = (dy + rb) * side + (dx + rb)
                    val c = pixels[si]
                    val fi = li * 3
                    f[fi] = ((c shr 16) and 255).toFloat()
                    f[fi + 1] = ((c shr 8) and 255).toFloat()
                    f[fi + 2] = (c and 255).toFloat()
                    val border = abs(dx) == rb || abs(dy) == rb
                    if (border && skin[si] > .4f && protectLow[si]) {
                        fixed[li] = true
                        ringR += (c shr 16) and 255
                        ringG += (c shr 8) and 255
                        ringB += c and 255
                        ringCount++
                    }
                }
            }
            if (ringCount < 12) continue
            val meanR = (ringR / ringCount).toFloat()
            val meanG = (ringG / ringCount).toFloat()
            val meanB = (ringB / ringCount).toFloat()
            for (li in 0 until side * side) {
                if (!fixed[li]) {
                    val fi = li * 3
                    f[fi] = meanR
                    f[fi + 1] = meanG
                    f[fi + 2] = meanB
                }
            }
            for (iteration in 0 until 80) {
                for (gy in 1 until side - 1) {
                    for (gx in 1 until side - 1) {
                        val gi = gy * side + gx
                        if (fixed[gi]) continue
                        val b = gi * 3
                        f[b] = .25f * (f[b - 3] + f[b + 3] + f[b - side3] + f[b + side3])
                        f[b + 1] = .25f * (f[b - 2] + f[b + 4] + f[b - side3 + 1] + f[b + side3 + 1])
                        f[b + 2] = .25f * (f[b - 1] + f[b + 5] + f[b - side3 + 2] + f[b + side3 + 2])
                    }
                }
            }
            for (dy in -rin..rin) {
                for (dx in -rin..rin) {
                    if (dx * dx + dy * dy > rin * rin) continue
                    val si = (lcy + dy) * roiWidth + lcx + dx
                    if (!protectLow[si] || skin[si] <= .01f || (corrected && (pixels[si] ushr 24) != 255)) continue
                    val li = ((dy + rb) * side + (dx + rb)) * 3
                    val feather = 1.0 - smoothstep(.55, 1.0, sqrt((dx * dx + dy * dy).toDouble()) / rin)
                    val opacity = skin[si] * feather * strength
                    val c = output[si]
                    val cr = (c shr 16) and 255
                    val cg = (c shr 8) and 255
                    val cb = c and 255
                    output[si] =
                        argb(
                            cr + (f[li] - cr) * opacity,
                            cg + (f[li + 1] - cg) * opacity,
                            cb + (f[li + 2] - cb) * opacity,
                        )
                }
            }
            for (dy in -rb..rb) {
                for (dx in -rb..rb) {
                    blocked[(lcy + dy) * roiWidth + lcx + dx] = true
                }
            }
        }
        current()
        return output
    }

    private fun argb(
        r: Double,
        g: Double,
        b: Double,
    ) = (0xff shl 24) or
        (r.roundToInt().coerceIn(0, 255) shl 16) or (g.roundToInt().coerceIn(0, 255) shl 8) or b.roundToInt().coerceIn(0, 255)

    private fun scaled(
        faceWidth: Double,
        base: Int,
    ) = max(1, (base * faceWidth / 400.0).roundToInt())

    private fun smoothstep(
        a: Double,
        b: Double,
        v: Double,
    ): Double {
        val t = ((v - a) / (b - a)).coerceIn(0.0, 1.0)
        return t * t * (3 - 2 * t)
    }
}
