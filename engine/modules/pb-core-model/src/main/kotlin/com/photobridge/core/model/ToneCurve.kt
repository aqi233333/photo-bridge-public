package com.photobridge.core.model

import kotlin.math.abs

data class ToneCurvePoint(
    val x: Double,
    val y: Double,
)

object ToneCurve {
    const val MAX_POINTS = 16
    const val LUT_SIZE = 1024
    val IDENTITY: List<ToneCurvePoint> = listOf(ToneCurvePoint(0.0, 0.0), ToneCurvePoint(1.0, 1.0))

    fun validate(points: List<ToneCurvePoint>): List<ToneCurvePoint> {
        require(points.size in 2..MAX_POINTS) { "Curve must have 2..$MAX_POINTS points" }
        require(points.first().x == 0.0 && points.last().x == 1.0) { "Curve endpoints must be at x=0 and x=1" }
        points.forEachIndexed { index, point ->
            require(point.x.isFinite() && point.y.isFinite() && point.x in 0.0..1.0 && point.y in 0.0..1.0) {
                "Curve point is out of range"
            }
            if (index > 0) require(point.x > points[index - 1].x) { "Curve x must be strictly increasing" }
        }
        return points.toList()
    }

    fun isIdentity(points: List<ToneCurvePoint>): Boolean =
        points.isEmpty() || points.all { abs(it.x - it.y) <= 1e-9 }

    private class Spline(
        val xs: DoubleArray,
        val ys: DoubleArray,
        val h: DoubleArray,
        val d: DoubleArray,
    ) {
        fun evaluate(x: Double): Double {
            if (x <= xs.first()) return ys.first()
            if (x >= xs.last()) return ys.last()
            var i = 0
            while (i < xs.size - 2 && x > xs[i + 1]) i++
            val t = (x - xs[i]) / h[i]
            val t2 = t * t
            val t3 = t2 * t
            val h00 = 2.0 * t3 - 3.0 * t2 + 1.0
            val h10 = t3 - 2.0 * t2 + t
            val h01 = -2.0 * t3 + 3.0 * t2
            val h11 = t3 - t2
            return (h00 * ys[i] + h10 * h[i] * d[i] + h01 * ys[i + 1] + h11 * h[i] * d[i + 1])
                .coerceIn(0.0, 1.0)
        }
    }

    private fun spline(points: List<ToneCurvePoint>): Spline {
        val n = points.size
        val xs = DoubleArray(n) { points[it].x }
        val ys = DoubleArray(n) { points[it].y }
        val h = DoubleArray(n - 1) { xs[it + 1] - xs[it] }
        val delta = DoubleArray(n - 1) { (ys[it + 1] - ys[it]) / h[it] }
        val d = DoubleArray(n)
        if (n == 2) {
            d[0] = delta[0]
            d[1] = delta[0]
            return Spline(xs, ys, h, d)
        }
        for (i in 1 until n - 1) {
            if (delta[i - 1] * delta[i] > 0.0) {
                val w1 = 2.0 * h[i] + h[i - 1]
                val w2 = h[i] + 2.0 * h[i - 1]
                d[i] = (w1 + w2) / (w1 / delta[i - 1] + w2 / delta[i])
            }
        }
        fun edge(h0: Double, h1: Double, delta0: Double, delta1: Double): Double {
            var slope = ((2.0 * h0 + h1) * delta0 - h0 * delta1) / (h0 + h1)
            if (slope * delta0 <= 0.0) {
                slope = 0.0
            } else if (delta0 * delta1 <= 0.0 && abs(slope) > 3.0 * abs(delta0)) {
                slope = 3.0 * delta0
            }
            return slope
        }
        d[0] = edge(h[0], h[1], delta[0], delta[1])
        d[n - 1] = edge(h[n - 2], h[n - 3], delta[n - 2], delta[n - 3])
        return Spline(xs, ys, h, d)
    }

    fun evaluate(points: List<ToneCurvePoint>, x: Double): Double =
        spline(if (points.isEmpty()) IDENTITY else validate(points)).evaluate(x.coerceIn(0.0, 1.0))

    fun lut(points: List<ToneCurvePoint>, size: Int = LUT_SIZE): DoubleArray {
        val valid = if (points.isEmpty()) IDENTITY else validate(points)
        val s = spline(valid)
        if (size < 2) return DoubleArray(0)
        return DoubleArray(size) { i -> s.evaluate(i.toDouble() / (size - 1)) }
    }

    fun sample(points: List<ToneCurvePoint>, count: Int = 129): FloatArray {
        val values = lut(points, count)
        return FloatArray(values.size) { values[it].toFloat() }
    }
}
