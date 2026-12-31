package com.photobridge.engine.color

import com.photobridge.core.model.PipelineLimits
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

object PortraitBlemishRepair {
    const val ALGORITHM = "photobridge-auto-blemish-repair-hard-v1"

    private fun r(c: Int) = (c shr 16) and 255

    private fun g(c: Int) = (c shr 8) and 255

    private fun b(c: Int) = c and 255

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

    private fun blurChannel(
        input: FloatArray,
        w: Int,
        h: Int,
        r: Int,
        current: () -> Unit,
    ): FloatArray {
        val tmp = FloatArray(w * h)
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            current()
            var sum = 0f
            for (x in -r..r)if (x in 0 until w)sum += input[y * w + x]
            for (x in 0 until w) {
                tmp[y * w + x] = sum / (2 * r + 1)
                val add = x + r + 1
                val rem = x - r
                if (add < w)sum += input[y * w + add]
                if (rem >= 0)sum -= input[y * w + rem]
            }
        }
        for (x in 0 until w) {
            current()
            var sum = 0f
            for (y in -r..r)if (y in 0 until h)sum += tmp[y * w + x]
            for (y in 0 until h) {
                out[y * w + x] = sum / (2 * r + 1)
                val add = y + r + 1
                val rem = y - r
                if (add < h)sum += tmp[add * w + x]
                if (rem >= 0)sum -= tmp[rem * w + x]
            }
        }
        return out
    }

    private fun softTone(
        output: IntArray,
        width: Int,
        height: Int,
        skin: FloatArray,
        protect: FloatArray,
        faceWidth: Double,
        toneStrength: Double,
        corrected: Boolean,
        isCurrent: () -> Boolean,
    ) {
        if (toneStrength <= 0.0) return

        fun current() {
            if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
        }
        current()
        val n = width * height
        val lum = FloatArray(n)
        val skinLum = FloatArray(n)
        for (i in 0 until n) {
            if ((i and 0x3ff) ==
                0
            ) {
                current()
            }
            val c = output[i]
            val y =
                (.299 * r(c) + .587 * g(c) + .114 * b(c)) / 255.0
            lum[i] = y.toFloat()
            skinLum[i] = if (skin[i] > .5f && protect[i] <= .01f) y.toFloat() else 0f
        }
        val rmax = scaled(faceWidth, 4)
        val rowMax = FloatArray(n)
        for (y in 0 until height) {
            current()
            val dq = java.util.ArrayDeque<Int>()
            var added = -1
            for (x in 0 until width) {
                while (dq.isNotEmpty() && dq.first <= x - rmax - 1)dq.removeFirst()
                val end = if (corrected) min(width - 1, x + rmax) else x
                while (added < end) {
                    added++
                    val v = skinLum[y * width + added]
                    while (dq.isNotEmpty() && skinLum[y * width + dq.last] <= v)dq.removeLast()
                    dq.addLast(added)
                }
                rowMax[y * width + x] = skinLum[y * width + dq.first]
            }
        }
        val ref = FloatArray(n)
        for (x in 0 until width) {
            current()
            val dq = java.util.ArrayDeque<Int>()
            var added = -1
            for (y in 0 until height) {
                while (dq.isNotEmpty() && dq.first <= y - rmax - 1)dq.removeFirst()
                val end = if (corrected) min(height - 1, y + rmax) else y
                while (added < end) {
                    added++
                    val v = rowMax[added * width + x]
                    while (dq.isNotEmpty() && rowMax[dq.last * width + x] <= v)dq.removeLast()
                    dq.addLast(added)
                }
                ref[y * width + x] = rowMax[dq.first * width + x]
            }
        }
        val refS = blurChannel(ref, width, height, scaled(faceWidth, 3), ::current)
        val br = blurChannel(FloatArray(n) { r(output[it]) / 255f }, width, height, scaled(faceWidth, 6), ::current)
        val bg = blurChannel(FloatArray(n) { g(output[it]) / 255f }, width, height, scaled(faceWidth, 6), ::current)
        val bb = blurChannel(FloatArray(n) { b(output[it]) / 255f }, width, height, scaled(faceWidth, 6), ::current)
        val edges = if (corrected) FloatArray(n) else null
        if (edges != null) {
            for (y in 1 until height - 1) {
                current()
                for (x in 1 until width - 1) {
                    val i = y * width + x
                    val a = output[i - 1]
                    val right = output[i + 1]
                    val c = output[i - width]
                    val d = output[i + width]
                    edges[i] =
                        (
                            (
                                abs(
                                    r(a) - r(right),
                                ) +
                                    abs(
                                        g(a) - g(right),
                                    ) + abs(b(a) - b(right)) + abs(r(c) - r(d)) + abs(g(c) - g(d)) + abs(b(c) - b(d))
                            ) / 255.0 * (faceWidth / 400.0)
                        ).toFloat()
                }
            }
        }
        for (i in 0 until n) {
            if ((i and 0x3ff) == 0) {
                if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
            }
            if (skin[i] <= .8f || protect[i] > .01f || lum[i] < .08f || refS[i] <= 0f) continue
            if (corrected) {
                if ((output[i] ushr 24) != 255) continue
                if (edges!![i] > .12f) continue
            }
            val d = refS[i] - lum[i]
            if (d <= .015f) continue
            val wgt = min(1.0, (d / .05).toDouble()) * .9
            if (wgt <= .01) continue
            val rr = r(output[i]) / 255.0
            val gg = g(output[i]) / 255.0
            val bl = b(output[i]) / 255.0
            val y = .299 * rr + .587 * gg + .114 * bl
            val cb = (bl - y) / 1.772
            val cr = (rr - y) / 1.402
            val yt = min(refS[i].toDouble(), y + .10)
            val y2 = y + (yt - y) * wgt
            val rb = br[i].toDouble()
            val gb = bg[i].toDouble()
            val bbb = bb[i].toDouble()
            val yb = .299 * rb + .587 * gb + .114 * bbb
            val cbT = (bbb - yb) / 1.772
            val crT = (rb - yb) / 1.402
            val k = min(1.0, wgt * .85)
            val cb2 = cb + (cbT - cb) * k
            val cr2 = cr + (crT - cr) * k
            val nr = y2 + 1.402 * cr2
            val ng = y2 - .344136 * cb2 - .714136 * cr2
            val nb = y2 + 1.772 * cb2
            val old = output[i]
            output[i] =
                argb(
                    r(old) + (nr * 255 - r(old)) * toneStrength,
                    g(old) + (ng * 255 - g(old)) * toneStrength,
                    b(old) + (nb * 255 - b(old)) * toneStrength,
                )
        }
    }

    fun repair(
        pixels: IntArray,
        width: Int,
        height: Int,
        skin: FloatArray,
        protect: FloatArray,
        strength: Double,
        faceWidth: Double,
        toneStrength: Double,
        isCurrent: () -> Boolean,
    ): IntArray = repair(pixels, width, height, skin, protect, strength, faceWidth, toneStrength, false, isCurrent)

    fun repair(
        pixels: IntArray,
        width: Int,
        height: Int,
        skin: FloatArray,
        protect: FloatArray,
        strength: Double,
        faceWidth: Double,
        toneStrength: Double = 0.0,
        corrected: Boolean = false,
        isCurrent: () -> Boolean = { true },
    ): IntArray {
        require(width in 1..PipelineLimits.MAX_DIMENSION && height in 1..PipelineLimits.MAX_DIMENSION && pixels.size >= width * height)
        require(skin.size >= width * height && protect.size >= width * height)
        require(strength.isFinite() && strength in 0.0..1.0)
        require(toneStrength.isFinite() && toneStrength in 0.0..1.0)
        require(faceWidth.isFinite() && faceWidth >= 8 && faceWidth <= PipelineLimits.MAX_DIMENSION)
        val output = pixels.copyOf()
        if (strength <= 0.0 && (!corrected || toneStrength <= 0.0)) return output

        fun current() {
            if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
        }
        val candidates = PortraitBlemishKernel.detect(pixels, width, height, skin, protect, strength, faceWidth, isCurrent)
        if (candidates.isEmpty() && !corrected) return output
        val rb = scaled(faceWidth, 5)
        val rin = max(1, rb - 1)
        val blocked = BooleanArray(width * height)
        for (candidate in candidates) {
            current()
            val cx = candidate.x
            val cy = candidate.y
            if (blocked[cy * width + cx]) continue
            if (cx < rb || cy < rb || cx + rb >= width || cy + rb >= height) continue
            val side = rb * 2 + 1
            val f = DoubleArray(side * side * 3)
            val fixed = BooleanArray(side * side)
            var ringR = 0.0
            var ringG = 0.0
            var ringB = 0.0
            var ringCount = 0
            for (dy in -rb..rb) {
                for (dx in -rb..rb) {
                    val sx = cx + dx
                    val sy = cy + dy
                    val si = sy * width + sx
                    val li = (dy + rb) * side + (dx + rb)
                    val c = pixels[si]
                    f[li * 3] = r(c).toDouble()
                    f[li * 3 + 1] = g(c).toDouble()
                    f[li * 3 + 2] = b(c).toDouble()
                    val border = abs(dx) == rb || abs(dy) == rb
                    if (border && skin[si] > .4f && protect[si] <= .01f) {
                        fixed[li] = true
                        ringR += r(c)
                        ringG += g(c)
                        ringB += b(c)
                        ringCount++
                    }
                }
            }
            if (ringCount < 12) continue
            val meanR = ringR / ringCount
            val meanG = ringG / ringCount
            val meanB = ringB / ringCount
            for (li in 0 until side * side) {
                if (!fixed[li]) {
                    f[li * 3] = meanR
                    f[li * 3 + 1] = meanG
                    f[li * 3 + 2] = meanB
                }
            }
            for (iteration in 0 until 80) {
                current()
                for (gy in 1 until side - 1) {
                    for (gx in 1 until side - 1) {
                        val gi = gy * side + gx
                        if (fixed[gi]) continue
                        for (ch in 0..2) {
                            f[gi * 3 + ch] =
                                .25 * (f[(gi - 1) * 3 + ch] + f[(gi + 1) * 3 + ch] + f[(gi - side) * 3 + ch] + f[(gi + side) * 3 + ch])
                        }
                    }
                }
            }
            for (dy in -rin..rin) {
                for (dx in -rin..rin) {
                    if (dx * dx + dy * dy > rin * rin) continue
                    val si = (cy + dy) * width + cx + dx
                    if (protect[si] > .01f || skin[si] <= .01f || (corrected && (pixels[si] ushr 24) != 255)) continue
                    val li = (dy + rb) * side + (dx + rb)
                    val feather = 1.0 - smoothstep(.55, 1.0, sqrt((dx * dx + dy * dy).toDouble()) / rin)
                    val opacity = skin[si] * feather * strength
                    val c = output[si]
                    output[si] =
                        argb(
                            r(c) + (f[li * 3] - r(c)) * opacity,
                            g(c) + (f[li * 3 + 1] - g(c)) * opacity,
                            b(c) + (f[li * 3 + 2] - b(c)) * opacity,
                        )
                }
            }
            for (dy in -rb..rb) for (dx in -rb..rb) blocked[(cy + dy) * width + cx + dx] = true
        }
        if (toneStrength > 0.0) {
            current()
            softTone(output, width, height, skin, protect, faceWidth, toneStrength, corrected, isCurrent)
        }
        current()
        return output
    }
}
