package com.photobridge.engine.color

import com.photobridge.core.model.PipelineLimits
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

object PortraitForeheadKernel {
    const val ALGORITHM = "photobridge-forehead-ellipse-darkline-effective-box-v1"
    private val oval =
        intArrayOf(
            10,
            338,
            297,
            332,
            284,
            251,
            389,
            356,
            454,
            323,
            361,
            288,
            397,
            365,
            379,
            378,
            400,
            377,
            152,
            148,
            176,
            149,
            150,
            136,
            172,
            58,
            132,
            93,
            234,
            127,
            162,
            21,
            54,
            103,
            67,
            109,
        )

    fun workingBytes(
        width: Int,
        height: Int,
    ): Long {
        require(
            width in 1..PipelineLimits.MAX_DIMENSION &&
                height in 1..PipelineLimits.MAX_DIMENSION &&
                width.toLong() * height <= PipelineLimits.MAX_PIXELS,
        )
        return width.toLong() * height * 64 + 3L * 1024 * 1024
    }

    private fun blur(
        input: FloatArray,
        w: Int,
        h: Int,
        r: Int,
        current: () -> Unit,
    ): FloatArray {
        val tmp = FloatArray(input.size)
        val out = FloatArray(input.size)
        for (y in 0 until h) {
            current()
            var sum = 0.0
            var count = 0
            for (x in 0..min(r, w - 1)) {
                sum += input[y * w + x]
                count++
            }
            for (x in 0 until w) {
                tmp[y * w + x] = (sum / count).toFloat()
                val add = x + r + 1
                val remove = x - r
                if (add < w) {
                    sum += input[y * w + add]
                    count++
                }
                if (remove >= 0) {
                    sum -= input[y * w + remove]
                    count--
                }
            }
        }
        for (x in 0 until w) {
            current()
            var sum = 0.0
            var count = 0
            for (y in 0..min(r, h - 1)) {
                sum += tmp[y * w + x]
                count++
            }
            for (y in 0 until h) {
                out[y * w + x] = (sum / count).toFloat()
                val add = y + r + 1
                val remove = y - r
                if (add < h) {
                    sum += tmp[add * w + x]
                    count++
                }
                if (remove >= 0) {
                    sum -= tmp[remove * w + x]
                    count--
                }
            }
        }
        return out
    }

    private fun maximum(
        input: FloatArray,
        w: Int,
        h: Int,
        r: Int,
        current: () -> Unit,
    ): FloatArray {
        val tmp = FloatArray(input.size)
        val out = FloatArray(input.size)

        fun row(
            length: Int,
            read: (Int) -> Float,
            write: (Int, Float) -> Unit,
        ) {
            val deque = java.util.ArrayDeque<Int>()
            var added = -1
            for (i in 0 until length) {
                while (deque.isNotEmpty() && deque.first < i - r)deque.removeFirst()
                while (added < min(length - 1, i + r)) {
                    added++
                    while (deque.isNotEmpty() && read(deque.last) <= read(added))deque.removeLast()
                    deque.addLast(added)
                }
                write(i, read(deque.first))
            }
        }
        for (y in 0 until h) {
            current()
            row(w, { input[y * w + it] }, { x, v -> tmp[y * w + x] = v })
        }
        for (x in 0 until w) {
            current()
            row(h, { tmp[it * w + x] }, { y, v -> out[y * w + x] = v })
        }
        return out
    }

    const val GLABELLA_ALGORITHM = "photobridge-glabella-rectangle-darkline-effective-box-v1"

    private fun band(
        xyz: FloatArray,
        w: Int,
        h: Int,
        region: Int,
    ): DoubleArray {
        fun x(i: Int) = xyz[i * 3] * w - .5

        fun y(i: Int) = xyz[i * 3 + 1] * h - .5
        val wing = if (region == 2)129 else 358
        val mouth = if (region == 2)61 else 291
        val dx = x(mouth) - x(wing)
        val dy = y(mouth) - y(wing)
        val length = hypot(dx, dy) + .001
        val half = max(8.0, oval.maxOf(::x) - oval.minOf(::x)) * .035
        val nx = -dy / length * half
        val ny = dx / length * half
        return doubleArrayOf(
            x(wing) + nx,
            y(wing) + ny,
            x(mouth) + nx,
            y(mouth) + ny,
            x(mouth) - nx,
            y(mouth) - ny,
            x(wing) - nx,
            y(wing) - ny,
        )
    }

    private fun inside(
        p: DoubleArray,
        x: Double,
        y: Double,
    ): Boolean {
        var result = false
        var j = 3
        for (i in 0..3) {
            val xi = p[i * 2]
            val yi = p[i * 2 + 1]
            val xj = p[j * 2]
            val yj = p[j * 2 + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi + 1e-9) + xi)result = !result
            j = i
        }
        return result
    }

    private fun rectangle(
        xyz: FloatArray,
        w: Int,
        h: Int,
        region: Int,
    ): IntArray {
        fun x(i: Int) = xyz[i * 3] * w - .5

        fun y(i: Int) = xyz[i * 3 + 1] * h - .5
        val fw = max(8.0, oval.maxOf(::x) - oval.minOf(::x))
        val fh = abs(y(10) - y(152))
        val eye = if (region == 4)159 else 386
        val cx = if (region == 1)(x(107) + x(336)) * .5 else x(eye)
        val cy = if (region == 1)(y(107) + y(336)) * .5 + fh * .02 else y(eye) + fh * .012
        val hw = fw * (if (region == 1).05 else .085)
        val hh = fh * (if (region == 1).05 else .045)
        return intArrayOf(
            max(0, (cx - hw).toInt()),
            min(w, (cx + hw + 1).toInt()),
            max(0, (cy - hh).toInt()),
            min(h, (cy + hh + 1).toInt()),
        )
    }

    fun hasRegion(
        xyz: FloatArray,
        width: Int,
        height: Int,
        region: Int,
    ): Boolean = hasRegionCancellable(xyz, width, height, region) { true }

    fun hasRegionCancellable(
        xyz: FloatArray,
        width: Int,
        height: Int,
        region: Int,
        isCurrent: () -> Boolean,
    ): Boolean {
        require(xyz.size == 1434 && region in 0..5 && width > 0 && height > 0)
        require(xyz.all { it.isFinite() && abs(it) <= 16f })
        if (region in 2..3) {
            val p = band(xyz, width, height, region)
            val minY = (0..3).minOf { p[it * 2 + 1] }
            val maxY = (0..3).maxOf { p[it * 2 + 1] }
            for (row in max(0, minY.toInt() - 2) until min(height, maxY.toInt() + 3)) {
                if (!isCurrent() || Thread.currentThread().isInterrupted)throw CancellationException()
                val intersections = DoubleArray(4)
                var count = 0
                var j = 3
                for (i in 0..3) {
                    val yi = p[i * 2 + 1]
                    val yj = p[j * 2 + 1]
                    if ((yi > row) != (yj > row))intersections[count++] = (p[j * 2] - p[i * 2]) * (row - yi) / (yj - yi + 1e-9) + p[i * 2]
                    j = i
                }
                java.util.Arrays.sort(intersections, 0, count)
                for (k in 0 until count step 2) {
                    val start = max(0, floor(intersections[k]).toInt())
                    for (col in start..min(width - 1, start + 1))if (inside(p, col.toDouble(), row.toDouble()))return true
                }
            }
            return false
        }

        fun x(index: Int) = xyz[index * 3] * width - .5

        fun y(index: Int) = xyz[index * 3 + 1] * height - .5
        val fw = max(8.0, oval.maxOf(::x) - oval.minOf(::x))
        val fh = abs(y(10) - y(152))
        if (region == 0) {
            val top = y(10)
            val brows = (y(105) + y(334)) * .5
            if (brows - top <= fh * .04)return false
            val cx = (x(105) + x(334)) * .5
            val cy = (top + brows) * .5
            val nx = (cx.coerceIn(0.0, width - 1.0) - cx) / (fw * .4)
            val ny = (cy.coerceIn(0.0, height - 1.0) - cy) / ((brows - top) * .42)
            return nx * nx + ny * ny < 1
        }
        if (fh <= 0)return false
        val bounds = rectangle(xyz, width, height, region)
        return bounds[0] < bounds[1] && bounds[2] < bounds[3]
    }

    fun repair(
        pixels: IntArray,
        width: Int,
        height: Int,
        skin: FloatArray,
        protect: FloatArray,
        xyz: FloatArray,
        amount: Double,
        faceAmount: Double,
        isCurrent: () -> Boolean = { true },
    ): IntArray = repairRegion(pixels, width, height, skin, protect, xyz, amount, faceAmount, isCurrent, 0)

    fun repairGlabella(
        pixels: IntArray,
        width: Int,
        height: Int,
        skin: FloatArray,
        protect: FloatArray,
        xyz: FloatArray,
        amount: Double,
        faceAmount: Double,
        isCurrent: () -> Boolean = { true },
    ): IntArray = repairRegion(pixels, width, height, skin, protect, xyz, amount, faceAmount, isCurrent, 1)

    fun repairNasolabial(
        pixels: IntArray,
        width: Int,
        height: Int,
        skin: FloatArray,
        protect: FloatArray,
        xyz: FloatArray,
        amount: Double,
        faceAmount: Double,
        isCurrent: () -> Boolean = { true },
    ): IntArray {
        val left = repairRegion(pixels, width, height, skin, protect, xyz, amount, faceAmount, isCurrent, 2)
        return repairRegion(left, width, height, skin, protect, xyz, amount, faceAmount, isCurrent, 3)
    }

    fun repairEyeWrinkles(
        pixels: IntArray,
        width: Int,
        height: Int,
        skin: FloatArray,
        protect: FloatArray,
        xyz: FloatArray,
        amount: Double,
        faceAmount: Double,
        isCurrent: () -> Boolean = { true },
    ): IntArray {
        val left = repairRegion(pixels, width, height, skin, protect, xyz, amount, faceAmount, isCurrent, 4)
        return repairRegion(left, width, height, skin, protect, xyz, amount, faceAmount, isCurrent, 5)
    }

    private fun repairRegion(
        pixels: IntArray,
        width: Int,
        height: Int,
        skin: FloatArray,
        protect: FloatArray,
        xyz: FloatArray,
        amount: Double,
        faceAmount: Double,
        isCurrent: () -> Boolean,
        region: Int,
    ): IntArray {
        workingBytes(width, height)
        val n = width * height
        require(pixels.size == n && skin.size == n && protect.size == n && xyz.size == 1434)
        require(amount.isFinite() && amount in 0.0..1.0 && faceAmount.isFinite() && faceAmount in 0.0..1.0)
        require(xyz.all { it.isFinite() && abs(it) <= 16f })

        fun current() {
            if (!isCurrent() || Thread.currentThread().isInterrupted)throw CancellationException()
        }
        current()
        val output = pixels.copyOf()
        if (amount == 0.0 || faceAmount == 0.0)return output

        fun x(index: Int) = xyz[index * 3] * width - .5

        fun y(index: Int) = xyz[index * 3 + 1] * height - .5
        val fw = max(8.0, oval.maxOf(::x) - oval.minOf(::x))
        val top = y(10)
        val brows = (y(105) + y(334)) * .5
        val fh = abs(top - y(152))
        if (region == 0 && brows - top <= fh * .04)return output
        if (region == 1 && !hasRegion(xyz, width, height, 1))return output
        if (region in 2..3 && !hasRegionCancellable(xyz, width, height, region, isCurrent))return output
        if (region >= 4 && !hasRegion(xyz, width, height, region))return output
        val polygon = if (region in 2..3)band(xyz, width, height, region) else null
        val cx = (x(105) + x(334)) * .5
        val cy = (top + brows) * .5
        val rx = fw * .4
        val ry = (brows - top) * .42
        val bounds = if (region == 1 || region >= 4)rectangle(xyz, width, height, region) else IntArray(4)

        fun radius(base: Int) = max(1, (fw * base / 400).roundToInt())
        val mask = FloatArray(n)
        val lum = FloatArray(n)
        for (row in 0 until height) {
            current()
            for (col in 0 until width) {
                val i = row * width + col
                require(skin[i].isFinite() && skin[i] in 0f..1f && protect[i].isFinite() && protect[i] in 0f..1f)
                if (region == 0) {
                    val nd = ((col - cx) / rx).pow(2) + ((row - cy) / ry).pow(2)
                    if (nd < 1)mask[i] = ((1 - nd) * (1 - nd)).toFloat()
                } else if (region == 1 || region >= 4) {
                    if (col >= bounds[0] && col < bounds[1] && row >= bounds[2] && row < bounds[3])mask[i] = 1f
                } else if (inside(polygon!!, col.toDouble(), row.toDouble())) {
                    mask[i] = 1f
                }
                val c = pixels[i]
                lum[i] = ((.299 * ((c ushr 16) and 255) + .587 * ((c ushr 8) and 255) + .114 * (c and 255)) / 255).toFloat()
            }
        }
        val feather = blur(mask, width, height, radius(25), ::current)
        val reference = blur(maximum(lum, width, height, radius(5), ::current), width, height, radius(3), ::current)
        for (row in 0 until height) {
            current()
            for (col in 0 until width) {
                val i = row * width + col
                val c = pixels[i]
                val mm = feather[i] * amount * faceAmount * (1 - protect[i]) * skin[i]
                if ((c ushr 24) != 255 || mm <= .003 || lum[i] < .08f)continue
                val d = reference[i] - lum[i]
                if (d <= .008f)continue
                val delta = d * min(1.0, d / .05) * mm * .85 * 255

                fun channel(shift: Int) = (((c ushr shift) and 255) + delta).roundToInt().coerceIn(0, 255)
                output[i] = (c and (0xff shl 24)) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
            }
        }
        current()
        return output
    }
}
