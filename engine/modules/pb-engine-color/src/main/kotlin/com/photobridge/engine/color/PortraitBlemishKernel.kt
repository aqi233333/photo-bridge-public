package com.photobridge.engine.color

import com.photobridge.core.model.PipelineLimits
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

object PortraitBlemishKernel {
    const val ALGORITHM = "photobridge-auto-blemish-detect-v1"
    const val MAX_CANDIDATES = 260

    data class Point(
        val x: Int,
        val y: Int,
        val score: Double,
    )

    fun workingBytes(
        width: Int,
        height: Int,
    ): Long {
        require(width in 1..PipelineLimits.MAX_DIMENSION && height in 1..PipelineLimits.MAX_DIMENSION)
        return width.toLong() * height * 64 + 1024L * 1024
    }

    private fun scaledRadius(
        faceWidth: Double,
        base: Int,
    ) = max(1, (base * faceWidth / 400.0).roundToInt())

    fun detect(
        pixels: IntArray,
        width: Int,
        height: Int,
        skin: FloatArray,
        protect: FloatArray,
        strength: Double,
        faceWidth: Double,
        isCurrent: () -> Boolean = { true },
    ): List<Point> {
        require(width in 1..PipelineLimits.MAX_DIMENSION && height in 1..PipelineLimits.MAX_DIMENSION && pixels.size >= width * height)
        require(skin.size >= width * height && protect.size >= width * height)
        require(strength.isFinite() && strength in 0.0..1.0)
        require(faceWidth.isFinite() && faceWidth >= 8)

        fun current() {
            if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
        }
        if (strength <= 0.0) return emptyList()
        val n = width * height
        val blurRadius = scaledRadius(faceWidth, 6)
        var srcR = FloatArray(n)
        var srcG = FloatArray(n)
        var srcB = FloatArray(n)
        for (i in 0 until n) {
            val c = pixels[i]
            srcR[i] = ((c shr 16) and 255) / 255f
            srcG[i] = ((c shr 8) and 255) / 255f
            srcB[i] = (c and 255) / 255f
        }

        fun box(input: FloatArray): FloatArray {
            val horizontal = FloatArray(n)
            val output = FloatArray(n)
            for (y in 0 until height) {
                current()
                var sum = 0f
                for (x in -blurRadius..blurRadius) if (x in 0 until width) sum += input[y * width + x]
                for (x in 0 until width) {
                    horizontal[y * width + x] = sum / (2 * blurRadius + 1)
                    val add = x + blurRadius + 1
                    val remove = x - blurRadius
                    if (add < width) sum += input[y * width + add]
                    if (remove >= 0) sum -= input[y * width + remove]
                }
            }
            for (x in 0 until width) {
                current()
                var sum = 0f
                for (y in -blurRadius..blurRadius) if (y in 0 until height) sum += horizontal[y * width + x]
                for (y in 0 until height) {
                    output[y * width + x] = sum / (2 * blurRadius + 1)
                    val add = y + blurRadius + 1
                    val remove = y - blurRadius
                    if (add < height) sum += horizontal[add * width + x]
                    if (remove >= 0) sum -= horizontal[remove * width + x]
                }
            }
            return output
        }
        srcR = box(srcR)
        srcG = box(srcG)
        srcB = box(srcB)
        val blur = FloatArray(n * 3)
        for (i in 0 until n) {
            blur[i * 3] = srcR[i]
            blur[i * 3 + 1] = srcG[i]
            blur[i * 3 + 2] = srcB[i]
        }
        val edge = FloatArray(n)
        val score = FloatArray(n)
        for (y in 1 until height - 1) {
            for (x in 1 until width - 1) {
                current()
                val i = y * width + x

                fun chan(
                    c: Int,
                    shift: Int,
                ) = ((c shr shift) and 255) / 255.0
                val cr = pixels[i]
                val cl = pixels[i - 1]
                val crr = pixels[i + 1]
                val cu = pixels[i - width]
                val cd = pixels[i + width]
                val gx = (abs(chan(crr, 16) - chan(cl, 16)) + abs(chan(crr, 8) - chan(cl, 8)) + abs(chan(crr, 0) - chan(cl, 0)))
                val gy = (abs(chan(cd, 16) - chan(cu, 16)) + abs(chan(cd, 8) - chan(cu, 8)) + abs(chan(cd, 0) - chan(cu, 0)))
                edge[i] = ((gx + gy) * (faceWidth / 400.0)).toFloat()
                if (skin[i] <= 0.8f || protect[i] > 0.01f || edge[i] > 0.12f) continue
                val rr = chan(cr, 16)
                val gg = chan(cr, 8)
                val bb = chan(cr, 0)
                val lum = .299 * rr + .587 * gg + .114 * bb
                if (lum < .08) continue
                val low = .299 * blur[i * 3] + .587 * blur[i * 3 + 1] + .114 * blur[i * 3 + 2]
                val dark = max(0.0, low - lum)
                val redness = max(0.0, rr - (gg + bb) * .5 - .015)
                score[i] = (dark * 3.0 + redness * 1.2).toFloat()
            }
        }
        val peak = score.copyOf()
        val pr = scaledRadius(faceWidth, 2)
        for (y in pr until height - pr) {
            for (x in pr until width - pr) {
                current()
                val i = y * width + x
                if (score[i] <= 0.0f) continue
                var isPeak = true
                outer@ for (dy in -pr..pr) {
                    for (dx in -pr..pr) {
                        if (dx == 0 && dy == 0) continue
                        if (score[(y + dy) * width + x + dx] > score[i]) {
                            isPeak = false
                            break@outer
                        }
                    }
                }
                if (!isPeak) peak[i] = 0.0f
            }
        }
        val thresh = .045
        val order = compareByDescending<Point> { it.score }.thenBy { it.y }.thenBy { it.x }
        val result = java.util.PriorityQueue<Point>(MAX_CANDIDATES, order.reversed())
        for (i in 0 until n) {
            if ((i and 0x3ff) == 0) current()
            if (peak[i] > thresh) {
                val point = Point(i % width, i / width, peak[i].toDouble())
                if (result.size < MAX_CANDIDATES) {
                    result.add(point)
                } else if (order.compare(point, result.peek()) < 0) {
                    result.poll()
                    result.add(point)
                }
            }
        }
        current()
        return result.toList().sortedWith(order)
    }
}
