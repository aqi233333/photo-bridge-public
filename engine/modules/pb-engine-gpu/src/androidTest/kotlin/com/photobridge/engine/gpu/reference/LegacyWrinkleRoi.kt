package com.photobridge.engine.gpu.reference

import com.photobridge.engine.gpu.stage.portrait.wrinkle.WrinkleRepairCpu
import com.photobridge.engine.color.PortraitForeheadKernel
import kotlin.math.*

internal object LegacyWrinkleRoi {
    fun compute(
        xyz: FloatArray,
        width: Int,
        height: Int,
        requests: List<WrinkleRepairCpu.Request>,
        wrinkleVersion: Int,
        isCurrent: () -> Boolean,
    ): IntArray? {
        fun x(index: Int) = xyz[index * 3] * width - .5

        fun y(index: Int) = xyz[index * 3 + 1] * height - .5
        val fw = max(8.0, OVAL.maxOf(::x) - OVAL.minOf(::x))
        val top = y(10)
        val brows = (y(105) + y(334)) * .5
        val fh = kotlin.math.abs(top - y(152))
        val pad = max(1, (fw * 25 / 400).roundToInt()) + 8

        var left = Int.MAX_VALUE
        var topY = Int.MAX_VALUE
        var right = -1
        var bottom = -1

        fun add(
            x0: Double,
            y0: Double,
            x1: Double,
            y1: Double,
        ) {
            if (x1 < x0 || y1 < y0) return
            left = min(left, floor(x0).toInt() - pad)
            topY = min(topY, floor(y0).toInt() - pad)
            right = max(right, ceil(x1).toInt() + pad)
            bottom = max(bottom, ceil(y1).toInt() + pad)
        }

        for (request in requests) {
            when (request.region) {
                0 -> {
                    if (brows - top <= fh * .04) continue
                    val cx = (x(105) + x(334)) * .5
                    val cy = (top + brows) * .5
                    val rx = fw * .4
                    val ry = (brows - top) * .42
                    if (ry <= 0.0) continue
                    add(cx - rx, cy - ry, cx + rx, cy + ry)
                }
                1, 4, 5 -> {
                    if (!PortraitForeheadKernel.hasRegion(xyz, width, height, request.region)) continue
                    val b = rectangle(xyz, width, height, request.region)
                    if (b[1] <= b[0] || b[3] <= b[2]) continue
                    add(b[0].toDouble(), b[2].toDouble(), (b[1] - 1).toDouble(), (b[3] - 1).toDouble())
                }
                2, 3 -> {
                    if (wrinkleVersion < 2) continue
                    if (!PortraitForeheadKernel.hasRegionCancellable(xyz, width, height, request.region, isCurrent)) continue
                    val p = band(xyz, width, height, request.region)
                    var minX = Double.MAX_VALUE
                    var minY = Double.MAX_VALUE
                    var maxX = -Double.MAX_VALUE
                    var maxY = -Double.MAX_VALUE
                    for (k in 0 until 4) {
                        minX = min(minX, p[k * 2])
                        minY = min(minY, p[k * 2 + 1])
                        maxX = max(maxX, p[k * 2])
                        maxY = max(maxY, p[k * 2 + 1])
                    }
                    add(minX, minY, maxX, maxY)
                }
            }
        }
        if (right < left || bottom < topY) return null
        val x0 = left.coerceIn(0, width - 1)
        val y0 = topY.coerceIn(0, height - 1)
        val x1 = right.coerceIn(0, width - 1)
        val y1 = bottom.coerceIn(0, height - 1)
        if (x1 < x0 || y1 < y0) return null
        return intArrayOf(x0, y0, x1 - x0 + 1, y1 - y0 + 1)
    }

    private fun rectangle(
        xyz: FloatArray,
        w: Int,
        h: Int,
        region: Int,
    ): IntArray {
        fun x(i: Int) = xyz[i * 3] * w - .5

        fun y(i: Int) = xyz[i * 3 + 1] * h - .5
        val fw = max(8.0, OVAL.maxOf(::x) - OVAL.minOf(::x))
        val fh = kotlin.math.abs(y(10) - y(152))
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
        val half = max(8.0, OVAL.maxOf(::x) - OVAL.minOf(::x)) * .035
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

        val OVAL =
            intArrayOf(
                10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288,
                397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136,
                172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109,
            )
}
