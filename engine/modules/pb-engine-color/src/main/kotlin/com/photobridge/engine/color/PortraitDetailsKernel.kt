package com.photobridge.engine.color

import com.photobridge.core.model.PipelineLimits
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object PortraitDetailsKernel {
    const val DARK_CIRCLE_ALGORITHM = "photobridge-dark-circle-ellipse-lum-gap-v1"
    const val TEETH_ALGORITHM = "photobridge-teeth-mouth-polygon-lum-sat-v1"
    const val SCLERA_ALGORITHM = "photobridge-sclera-eye-polygon-lum-sat-v1"
    const val EYE_CLARITY_ALGORITHM = "photobridge-eye-clarity-highpass-v1"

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

    private fun scaledRadius(
        faceWidth: Double,
        reference: Int,
    ) = max(1, (faceWidth * reference / 400.0).roundToInt())

    private fun smoothstep(
        e0: Double,
        e1: Double,
        x: Double,
    ): Double {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0.0, 1.0)
        return t * t * (3.0 - 2.0 * t)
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

    private fun ellipse(
        xyz: FloatArray,
        w: Int,
        h: Int,
        eye: Int,
    ): DoubleArray {
        fun x(i: Int) = xyz[i * 3] * w - .5

        fun y(i: Int) = xyz[i * 3 + 1] * h - .5
        val fw = max(8.0, oval.maxOf(::x) - oval.minOf(::x))
        return doubleArrayOf(x(eye), y(eye) + fw * .055, fw * .13, fw * .055)
    }

    private fun insideBounds(
        e: DoubleArray,
        w: Int,
        h: Int,
    ): Boolean {
        val x0 = max(0, (e[0] - e[2]).toInt())
        val x1 = min(w, (e[0] + e[2] + 1).toInt())
        val y0 = max(0, (e[1] - e[3]).toInt())
        val y1 = min(h, (e[1] + e[3] + 1).toInt())
        return x0 < x1 && y0 < y1
    }

    fun hasDarkCircleRegion(
        xyz: FloatArray,
        width: Int,
        height: Int,
    ): Boolean {
        require(xyz.size == 1434 && width > 0 && height > 0)
        require(xyz.all { it.isFinite() && abs(it) <= 16f })
        return insideBounds(ellipse(xyz, width, height, 145), width, height) ||
            insideBounds(ellipse(xyz, width, height, 374), width, height)
    }

    fun repairDarkCircle(
        pixels: IntArray,
        width: Int,
        height: Int,
        skin: FloatArray,
        protect: FloatArray,
        xyz: FloatArray,
        amount: Double,
        faceAmount: Double,
        isCurrent: () -> Boolean = { true },
    ): IntArray = repairDarkCircle(pixels, width, height, skin, protect, xyz, amount, faceAmount, null, isCurrent)

    fun repairDarkCircle(
        pixels: IntArray,
        width: Int,
        height: Int,
        skin: FloatArray,
        protect: FloatArray,
        xyz: FloatArray,
        amount: Double,
        faceAmount: Double,
        detailAlpha: FloatArray?,
        isCurrent: () -> Boolean,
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
        val out = pixels.copyOf()
        if (amount == 0.0 || faceAmount == 0.0)return out
        require(detailAlpha == null || detailAlpha.size == n)

        fun a(i: Int) = amount * faceAmount * (detailAlpha?.get(i)?.toDouble() ?: 1.0)

        fun x(i: Int) = xyz[i * 3] * width - .5

        fun y(i: Int) = xyz[i * 3 + 1] * height - .5
        val fw = max(8.0, oval.maxOf(::x) - oval.minOf(::x))
        val lum = FloatArray(n)
        for (i in 0 until n) {
            current()
            val c = pixels[i]
            require(skin[i].isFinite() && skin[i] in 0f..1f && protect[i].isFinite() && protect[i] in 0f..1f)
            lum[i] = ((.299 * ((c ushr 16) and 255) + .587 * ((c ushr 8) and 255) + .114 * (c and 255)) / 255).toFloat()
        }
        val low = blur(lum, width, height, scaledRadius(fw, 22), ::current)
        for (eye in intArrayOf(145, 374)) {
            current()
            val cx = x(eye)
            val cy = y(eye) + fw * .055
            val rx = fw * .13
            val ry = fw * .055
            val y0 = max(0, (cy - ry).toInt())
            val y1 = min(height, (cy + ry + 1).toInt())
            val x0 = max(0, (cx - rx).toInt())
            val x1 = min(width, (cx + rx + 1).toInt())
            for (row in y0 until y1) {
                current()
                for (col in x0 until x1) {
                    val i = row * width + col
                    val c = pixels[i]
                    if ((c ushr 24) != 255)continue
                    val d = hypot((col - cx) / rx, (row - cy) / ry)
                    val effective = skin[i] * (1 - protect[i])
                    val alpha = (1 - smoothstep(.2, 1.0, d)) * effective * a(i)
                    if (alpha <= .0005)continue
                    val delta = (low[i] - lum[i]).toDouble().coerceIn(0.0, .06) * alpha * .65 * 255
                    if (delta <= 0.0)continue

                    fun channel(shift: Int) = (((c ushr shift) and 255) + delta).roundToInt().coerceIn(0, 255)
                    out[i] = (c and (0xff shl 24)) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
                }
            }
        }
        current()
        return out
    }

    private val mouth = intArrayOf(78, 81, 13, 311, 308, 402, 14, 178)
    private val eyeL = intArrayOf(33, 160, 158, 133, 153, 144)
    private val eyeR = intArrayOf(362, 385, 387, 263, 373, 380)

    private fun polygonBounds(
        xyz: FloatArray,
        w: Int,
        h: Int,
        indices: IntArray,
    ): IntArray {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (i in indices) {
            val px = (xyz[i * 3] * w - .5f)
            val py = (xyz[i * 3 + 1] * h - .5f)
            minX = min(minX, px)
            minY = min(minY, py)
            maxX = max(maxX, px)
            maxY = max(maxY, py)
        }
        return intArrayOf(max(0, minX.toInt()), max(0, minY.toInt()), min(w - 1, ceil(maxX).toInt()), min(h - 1, ceil(maxY).toInt()))
    }

    private fun inside(
        xyz: FloatArray,
        w: Int,
        h: Int,
        indices: IntArray,
        x: Int,
        y: Int,
    ): Boolean {
        var result = false
        var j = indices.size - 1
        for (i in indices.indices) {
            val xi = (xyz[indices[i] * 3] * w - .5f)
            val yi = (xyz[indices[i] * 3 + 1] * h - .5f)
            val xj = (xyz[indices[j] * 3] * w - .5f)
            val yj = (xyz[indices[j] * 3 + 1] * h - .5f)
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi + 1e-9f) + xi)result = !result
            j = i
        }
        return result
    }

    fun hasTeethRegion(
        xyz: FloatArray,
        width: Int,
        height: Int,
    ): Boolean {
        require(xyz.size == 1434 && width > 0 && height > 0)
        require(xyz.all { it.isFinite() && abs(it) <= 16f })
        val b = polygonBounds(xyz, width, height, mouth)
        return b[0] <= b[2] && b[1] <= b[3]
    }

    fun repairTeeth(
        pixels: IntArray,
        width: Int,
        height: Int,
        xyz: FloatArray,
        amount: Double,
        faceAmount: Double,
        isCurrent: () -> Boolean = { true },
    ): IntArray = repairTeeth(pixels, width, height, xyz, amount, faceAmount, null, isCurrent)

    fun repairTeeth(
        pixels: IntArray,
        width: Int,
        height: Int,
        xyz: FloatArray,
        amount: Double,
        faceAmount: Double,
        detailAlpha: FloatArray?,
        isCurrent: () -> Boolean,
    ): IntArray {
        workingBytes(width, height)
        val n = width * height
        require(pixels.size == n && xyz.size == 1434)
        require(amount.isFinite() && amount in 0.0..1.0 && faceAmount.isFinite() && faceAmount in 0.0..1.0)
        require(xyz.all { it.isFinite() && abs(it) <= 16f })

        fun current() {
            if (!isCurrent() || Thread.currentThread().isInterrupted)throw CancellationException()
        }
        current()
        val out = pixels.copyOf()
        if (amount == 0.0 || faceAmount == 0.0)return out
        require(detailAlpha == null || detailAlpha.size == n)
        val b = polygonBounds(xyz, width, height, mouth)
        if (b[0] > b[2] || b[1] > b[3])return out
        brightenPolygon(pixels, out, xyz, width, height, mouth, b[0], b[1], b[2], b[3], amount * faceAmount, detailAlpha, true, ::current)
        current()
        return out
    }

    fun hasScleraRegion(
        xyz: FloatArray,
        width: Int,
        height: Int,
    ): Boolean {
        require(xyz.size == 1434 && width > 0 && height > 0)
        require(xyz.all { it.isFinite() && abs(it) <= 16f })
        return bboxIntersects(xyz, width, height, eyeL) || bboxIntersects(xyz, width, height, eyeR)
    }

    private fun bboxIntersects(
        xyz: FloatArray,
        width: Int,
        height: Int,
        indices: IntArray,
    ): Boolean {
        val b = polygonBounds(xyz, width, height, indices)
        return b[0] <= b[2] && b[1] <= b[3]
    }

    fun repairSclera(
        pixels: IntArray,
        width: Int,
        height: Int,
        xyz: FloatArray,
        amount: Double,
        faceAmount: Double,
        isCurrent: () -> Boolean = { true },
    ): IntArray = repairSclera(pixels, width, height, xyz, amount, faceAmount, null, isCurrent)

    fun repairSclera(
        pixels: IntArray,
        width: Int,
        height: Int,
        xyz: FloatArray,
        amount: Double,
        faceAmount: Double,
        detailAlpha: FloatArray?,
        isCurrent: () -> Boolean,
    ): IntArray {
        workingBytes(width, height)
        val n = width * height
        require(pixels.size == n && xyz.size == 1434)
        require(amount.isFinite() && amount in 0.0..1.0 && faceAmount.isFinite() && faceAmount in 0.0..1.0)
        require(xyz.all { it.isFinite() && abs(it) <= 16f })

        fun current() {
            if (!isCurrent() || Thread.currentThread().isInterrupted)throw CancellationException()
        }
        current()
        val out = pixels.copyOf()
        if (amount == 0.0 || faceAmount == 0.0)return out
        require(detailAlpha == null || detailAlpha.size == n)
        for (indices in listOf(eyeL, eyeR)) {
            val b = polygonBounds(xyz, width, height, indices)
            brightenPolygon(
                pixels,
                out,
                xyz,
                width,
                height,
                indices,
                b[0],
                b[1],
                b[2],
                b[3],
                amount * faceAmount,
                detailAlpha,
                false,
                ::current,
            )
        }
        current()
        return out
    }

    fun hasEyeClarityRegion(
        xyz: FloatArray,
        width: Int,
        height: Int,
    ): Boolean = hasScleraRegion(xyz, width, height)

    fun repairEyeClarity(
        pixels: IntArray,
        width: Int,
        height: Int,
        xyz: FloatArray,
        amount: Double,
        faceAmount: Double,
        isCurrent: () -> Boolean = { true },
    ): IntArray = repairEyeClarity(pixels, width, height, xyz, amount, faceAmount, null, isCurrent)

    fun repairEyeClarity(
        pixels: IntArray,
        width: Int,
        height: Int,
        xyz: FloatArray,
        amount: Double,
        faceAmount: Double,
        detailAlpha: FloatArray?,
        isCurrent: () -> Boolean,
    ): IntArray {
        workingBytes(width, height)
        val n = width * height
        require(pixels.size == n && xyz.size == 1434)
        require(amount.isFinite() && amount in 0.0..1.0 && faceAmount.isFinite() && faceAmount in 0.0..1.0)
        require(xyz.all { it.isFinite() && abs(it) <= 16f })

        fun current() {
            if (!isCurrent() || Thread.currentThread().isInterrupted)throw CancellationException()
        }
        current()
        val out = pixels.copyOf()
        if (amount == 0.0 || faceAmount == 0.0)return out
        require(detailAlpha == null || detailAlpha.size == n)

        fun a(i: Int) = amount * faceAmount * (detailAlpha?.get(i)?.toDouble() ?: 1.0)

        fun x(i: Int) = xyz[i * 3] * width - .5
        val fw = max(8.0, oval.maxOf(::x) - oval.minOf(::x))
        val lum = FloatArray(n)
        for (i in 0 until n) {
            current()
            val c = pixels[i]
            lum[i] = ((.299 * ((c ushr 16) and 255) + .587 * ((c ushr 8) and 255) + .114 * (c and 255)) / 255).toFloat()
        }
        val low = blur(lum, width, height, scaledRadius(fw, 2), ::current)
        for (indices in listOf(eyeL, eyeR)) {
            val b = polygonBounds(xyz, width, height, indices)
            if (b[0] > b[2] || b[1] > b[3])continue
            for (y in b[1]..b[3]) {
                current()
                for (x in b[0]..b[2]) {
                    if (!inside(xyz, width, height, indices, x, y))continue
                    val i = y * width + x
                    val c = pixels[i]
                    if ((c ushr 24) != 255)continue
                    val delta = ((lum[i] - low[i]) * .35 * a(i)).coerceIn(-.025, .025) * 255
                    if (abs(delta) < .002)continue

                    fun channel(shift: Int) = (((c ushr shift) and 255) + delta).roundToInt().coerceIn(0, 255)
                    out[i] = (c and (0xff shl 24)) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
                }
            }
        }
        current()
        return out
    }

    private fun brightenPolygon(
        pixels: IntArray,
        out: IntArray,
        xyz: FloatArray,
        width: Int,
        height: Int,
        indices: IntArray,
        x0: Int,
        y0: Int,
        x1: Int,
        y1: Int,
        a: Double,
        detailAlpha: FloatArray?,
        teeth: Boolean,
        current: () -> Unit,
    ) {
        if (x0 > x1 || y0 > y1)return
        val low = if (teeth) .35 else .50
        val high = if (teeth) .65 else .75
        for (y in y0..y1) {
            current()
            for (x in x0..x1) {
                if (!inside(xyz, width, height, indices, x, y))continue
                val i = y * width + x
                val c = pixels[i]
                if ((c ushr 24) != 255)continue
                val r = ((c ushr 16) and 255) / 255.0
                val g = ((c ushr 8) and 255) / 255.0
                val bl = (c and 255) / 255.0
                val lum = .299 * r + .587 * g + .114 * bl
                val maxC = max(r, max(g, bl))
                val minC = min(r, min(g, bl))
                val sat = (maxC - minC) / max(.01, maxC)
                val k =
                    a * (
                        detailAlpha
                            ?.get(
                                i,
                            )?.toDouble() ?: 1.0
                    ) * smoothstep(low, high, lum) * (1 - smoothstep(.18, .5, sat)) * (1 - smoothstep(.85, .99, lum)) *
                        .45
                if (k <= .0005)continue

                fun channel(v: Double) =
                    ((v + ((lum + (v - lum) * .7) * 1.05 + .01 - v) * k).coerceIn(0.0, 1.0) * 255).roundToInt().coerceIn(0, 255)
                out[i] = (c and (0xff shl 24)) or (channel(r) shl 16) or (channel(g) shl 8) or channel(bl)
            }
        }
    }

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
}
