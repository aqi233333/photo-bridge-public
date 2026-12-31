package com.photobridge.engine.gpu.reference

import com.photobridge.engine.color.PortraitForeheadKernel
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal object LegacyWrinkleRepair {
    private val oval =
        intArrayOf(
            10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288,
            397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136,
            172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109,
        )

    data class Request(val region: Int, val amount: Double)

    fun repair(
        pixels: IntArray,
        roiWidth: Int,
        roiHeight: Int,
        roiX: Int,
        roiY: Int,
        imageWidth: Int,
        imageHeight: Int,
        skin: FloatArray,
        protect: FloatArray,
        xyz: FloatArray,
        requests: List<Request>,
        faceAmount: Double,
        isCurrent: () -> Boolean,
    ): IntArray {
        if (faceAmount <= 0.0 || requests.isEmpty()) return pixels
        require(pixels.size == roiWidth * roiHeight && skin.size == pixels.size && protect.size == pixels.size)
        for (request in requests) {
            if (!isCurrent()) throw CancellationException()
            repairRegion(
                pixels = pixels,
                roiWidth = roiWidth,
                roiHeight = roiHeight,
                roiX = roiX,
                roiY = roiY,
                imageWidth = imageWidth,
                imageHeight = imageHeight,
                skin = skin,
                protect = protect,
                xyz = xyz,
                amount = request.amount,
                faceAmount = faceAmount,
                region = request.region,
                isCurrent = isCurrent,
            )
        }
        return pixels
    }

    private fun repairRegion(
        pixels: IntArray,
        roiWidth: Int,
        roiHeight: Int,
        roiX: Int,
        roiY: Int,
        imageWidth: Int,
        imageHeight: Int,
        skin: FloatArray,
        protect: FloatArray,
        xyz: FloatArray,
        amount: Double,
        faceAmount: Double,
        region: Int,
        isCurrent: () -> Boolean,
    ) {
        if (amount <= 0.0) return

        fun x(index: Int) = xyz[index * 3] * imageWidth - .5

        fun y(index: Int) = xyz[index * 3 + 1] * imageHeight - .5
        val fw = max(8.0, oval.maxOf(::x) - oval.minOf(::x))
        val top = y(10)
        val brows = (y(105) + y(334)) * .5
        val fh = abs(top - y(152))
        if (region == 0 && brows - top <= fh * .04) return
        if (region == 1 && !PortraitForeheadKernel.hasRegion(xyz, imageWidth, imageHeight, 1)) return
        if (region in 2..3 &&
            !PortraitForeheadKernel.hasRegionCancellable(xyz, imageWidth, imageHeight, region, isCurrent)
        ) {
            return
        }
        if (region >= 4 && !PortraitForeheadKernel.hasRegion(xyz, imageWidth, imageHeight, region)) return

        val polygon = if (region in 2..3) band(xyz, imageWidth, imageHeight, region) else null
        val cx = (x(105) + x(334)) * .5
        val cy = (top + brows) * .5
        val rx = fw * .4
        val ry = (brows - top) * .42
        val bounds = if (region == 1 || region >= 4) rectangle(xyz, imageWidth, imageHeight, region) else IntArray(4)
        val radius = max(1, (fw * 25 / 400).roundToInt())

        var gx0: Double
        var gy0: Double
        var gx1: Double
        var gy1: Double
        when {
            region == 0 -> {
                gx0 = cx - rx
                gx1 = cx + rx
                gy0 = cy - ry
                gy1 = cy + ry
            }
            region == 1 || region >= 4 -> {
                if (bounds[1] <= bounds[0] || bounds[3] <= bounds[2]) return
                gx0 = bounds[0].toDouble()
                gx1 = (bounds[1] - 1).toDouble()
                gy0 = bounds[2].toDouble()
                gy1 = (bounds[3] - 1).toDouble()
            }
            else -> {
                gx0 = Double.MAX_VALUE
                gy0 = Double.MAX_VALUE
                gx1 = -Double.MAX_VALUE
                gy1 = -Double.MAX_VALUE
                for (k in 0 until 4) {
                    gx0 = min(gx0, polygon!![k * 2])
                    gx1 = max(gx1, polygon[k * 2])
                    gy0 = min(gy0, polygon[k * 2 + 1])
                    gy1 = max(gy1, polygon[k * 2 + 1])
                }
            }
        }
        val pad = radius + 8
        val lx0 = max(0, floor(gx0).toInt() - pad - roiX)
        val ly0 = max(0, floor(gy0).toInt() - pad - roiY)
        val lx1 = min(roiWidth - 1, ceil(gx1).toInt() + pad - roiX)
        val ly1 = min(roiHeight - 1, ceil(gy1).toInt() + pad - roiY)
        if (lx1 < lx0 || ly1 < ly0) return
        val sw = lx1 - lx0 + 1
        val sh = ly1 - ly0 + 1

        val mask = FloatArray(sw * sh)
        val lum = FloatArray(sw * sh)
        for (y in 0 until sh) {
            if (!isCurrent()) throw CancellationException()
            val row = roiY + ly0 + y
            val rowOffset = y * sw
            for (x in 0 until sw) {
                val col = roiX + lx0 + x
                val i = rowOffset + x
                if (region == 0) {
                    val dx = (col - cx) / rx
                    val dy = (row - cy) / ry
                    val nd = dx * dx + dy * dy
                    if (nd < 1) mask[i] = ((1 - nd) * (1 - nd)).toFloat()
                } else if (region == 1 || region >= 4) {
                    if (col >= bounds[0] && col < bounds[1] && row >= bounds[2] && row < bounds[3]) mask[i] = 1f
                } else if (inside(polygon!!, col.toDouble(), row.toDouble())) {
                    mask[i] = 1f
                }
                val c = pixels[(ly0 + y) * roiWidth + lx0 + x]
                lum[i] = ((.299 * ((c ushr 16) and 255) + .587 * ((c ushr 8) and 255) + .114 * (c and 255)) / 255).toFloat()
            }
        }
        val feather = blur(mask, sw, sh, radius)
        val reference = blur(maximum(lum, sw, sh, 5), sw, sh, 3)
        for (y in 0 until sh) {
            if (!isCurrent()) throw CancellationException()
            val rowOffset = y * sw
            val pixelRow = (ly0 + y) * roiWidth + lx0
            for (x in 0 until sw) {
                val i = rowOffset + x
                val c = pixels[pixelRow + x]
                val mm = feather[i] * amount * faceAmount * (1 - protect[pixelRow + x]) * skin[pixelRow + x]
                if ((c ushr 24) != 255 || mm <= .003 || lum[i] < .08f) continue
                val d = reference[i] - lum[i]
                if (d <= .008f) continue
                val delta = d * min(1.0, d / .05) * mm * .85 * 255
                val r = (((c ushr 16) and 255) + delta).roundToInt().coerceIn(0, 255)
                val g = (((c ushr 8) and 255) + delta).roundToInt().coerceIn(0, 255)
                val b = ((c and 255) + delta).roundToInt().coerceIn(0, 255)
                pixels[pixelRow + x] = (c and -0x1000000) or (r shl 16) or (g shl 8) or b
            }
        }
    }

    private fun blur(
        input: FloatArray,
        w: Int,
        h: Int,
        r: Int,
    ): FloatArray {
        val tmp = FloatArray(input.size)
        val out = FloatArray(input.size)
        for (yy in 0 until h) {
            var sum = 0.0
            var count = 0
            for (xx in 0..min(r, w - 1)) {
                sum += input[yy * w + xx]
                count++
            }
            for (xx in 0 until w) {
                tmp[yy * w + xx] = (sum / count).toFloat()
                val add = xx + r + 1
                val remove = xx - r
                if (add < w) {
                    sum += input[yy * w + add]
                    count++
                }
                if (remove >= 0) {
                    sum -= input[yy * w + remove]
                    count--
                }
            }
        }
        for (xx in 0 until w) {
            var sum = 0.0
            var count = 0
            for (yy in 0..min(r, h - 1)) {
                sum += tmp[yy * w + xx]
                count++
            }
            for (yy in 0 until h) {
                out[yy * w + xx] = (sum / count).toFloat()
                val add = yy + r + 1
                val remove = yy - r
                if (add < h) {
                    sum += tmp[add * w + xx]
                    count++
                }
                if (remove >= 0) {
                    sum -= tmp[remove * w + xx]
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
    ): FloatArray {
        val tmp = FloatArray(input.size)
        val out = FloatArray(input.size)
        val deque = IntArray(max(w, h))
        for (yy in 0 until h) {
            val offset = yy * w
            var head = 0
            var tail = 0
            for (i in 0 until w) {
                val v = input[offset + i]
                while (tail > head && input[offset + deque[tail - 1]] <= v) tail--
                deque[tail++] = i
                val p = i - r
                if (p >= 0) {
                    while (deque[head] < p - r) head++
                    tmp[offset + p] = input[offset + deque[head]]
                }
            }
            for (p in max(0, w - r) until w) {
                while (deque[head] < p - r) head++
                tmp[offset + p] = input[offset + deque[head]]
            }
        }
        for (xx in 0 until w) {
            var head = 0
            var tail = 0
            for (i in 0 until h) {
                val v = tmp[i * w + xx]
                while (tail > head && tmp[deque[tail - 1] * w + xx] <= v) tail--
                deque[tail++] = i
                val p = i - r
                if (p >= 0) {
                    while (deque[head] < p - r) head++
                    out[p * w + xx] = tmp[deque[head] * w + xx]
                }
            }
            for (p in max(0, h - r) until h) {
                while (deque[head] < p - r) head++
                out[p * w + xx] = tmp[deque[head] * w + xx]
            }
        }
        return out
    }

    private fun band(
        xyz: FloatArray,
        w: Int,
        h: Int,
        region: Int,
    ): DoubleArray {
        fun x(i: Int) = xyz[i * 3] * w - .5

        fun y(i: Int) = xyz[i * 3 + 1] * h - .5
        val wing = if (region == 2) 129 else 358
        val mouth = if (region == 2) 61 else 291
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
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi + 1e-9) + xi) result = !result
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
        val eye = if (region == 4) 159 else 386
        val cx = if (region == 1) (x(107) + x(336)) * .5 else x(eye)
        val cy = if (region == 1) (y(107) + y(336)) * .5 + fh * .02 else y(eye) + fh * .012
        val hw = fw * (if (region == 1) .05 else .085)
        val hh = fh * (if (region == 1) .05 else .045)
        return intArrayOf(
            max(0, (cx - hw).toInt()),
            min(w, (cx + hw + 1).toInt()),
            max(0, (cy - hh).toInt()),
            min(h, (cy + hh + 1).toInt()),
        )
    }
}
