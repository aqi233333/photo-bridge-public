package com.photobridge.core.model

import kotlin.math.sign

data class KelvinTintWhitePoint(
    val kelvin: Double,
    val tint: Double,
) {
    init {
        require(kelvin.isFinite() && kelvin >= MIN_KELVIN && kelvin <= MAX_KELVIN) { "KELVIN_RANGE_INVALID" }
        require(tint.isFinite() && tint >= -MAX_TINT && tint <= MAX_TINT) { "KELVIN_TINT_INVALID" }
    }

    companion object {
        const val MIN_KELVIN = 2000.0
        const val MAX_KELVIN = 12000.0

        const val MAX_TINT = 0.02
        const val TINT_UI_SCALE = 0.0002
        const val ALGORITHM = "cie1931-2deg-planckian-daylight-normal-duv-v1"
    }
}

data class ChromaticityWhitePoint(
    val x: Double,
    val y: Double,
    val u: Double,
    val v: Double,
)

data class LinearWhiteGain(
    val r: Double,
    val g: Double,
    val b: Double,
)

object KelvinWhiteBalance {
    private fun locusXy(kelvin: Double): Pair<Double, Double> {
        require(kelvin.isFinite() && kelvin > 0.0)
        val t = kelvin
        return if (t <= 4000.0) {
            val x = -0.2661239e9 / (t * t * t) - 0.2343589e6 / (t * t) + 0.8776956e3 / t + 0.179910
            val y = -0.9549476 * x * x * x - 1.37418593 * x * x + 2.09137015 * x - 0.16748867
            x to y
        } else {
            val x = -3.0258469e9 / (t * t * t) + 2.1070379e6 / (t * t) + 0.2226347e3 / t + 0.240390
            val y = 3.0817580 * x * x * x - 5.87338670 * x * x + 3.75112997 * x - 0.37001483
            x to y
        }
    }

    private fun xyToUv(
        x: Double,
        y: Double,
    ): Pair<Double, Double> {
        val d = -2.0 * x + 12.0 * y + 3.0
        return 4.0 * x / d to 6.0 * y / d
    }

    private fun uvToXy(
        u: Double,
        v: Double,
    ): Pair<Double, Double> {
        val d = 2.0 * u - 8.0 * v + 4.0
        return 3.0 * u / d to 2.0 * v / d
    }

    fun whitePoint(spec: KelvinTintWhitePoint): ChromaticityWhitePoint {
        val (x0, y0) = locusXy(spec.kelvin)
        val (u0, v0) = xyToUv(x0, y0)
        val step = 1.0
        val (xa, ya) = locusXy((spec.kelvin - step).coerceAtLeast(KelvinTintWhitePoint.MIN_KELVIN))
        val (xb, yb) = locusXy((spec.kelvin + step).coerceAtMost(KelvinTintWhitePoint.MAX_KELVIN))
        val (ua, va) = xyToUv(xa, ya)
        val (ub, vb) = xyToUv(xb, yb)
        val du = ub - ua
        val dv = vb - va
        val length = kotlin.math.hypot(du, dv)
        require(length > 1e-12) { "KELVIN_LOCUS_DEGENERATE" }
        val nu = -dv / length
        val nv = du / length
        val sign = if (nv < 0) -1.0 else 1.0
        val u = u0 + nu * sign * spec.tint
        val v = v0 + nv * sign * spec.tint
        val (x, y) = uvToXy(u, v)
        return ChromaticityWhitePoint(x, y, u, v)
    }

    fun inverseTemperatureWeight(
        kelvin: Double,
        t1: Double,
        t2: Double,
    ): Double {
        require(kelvin.isFinite() && kelvin in KelvinTintWhitePoint.MIN_KELVIN..KelvinTintWhitePoint.MAX_KELVIN) { "KELVIN_RANGE_INVALID" }
        require(t1.isFinite() && t2.isFinite() && t1 != t2) { "KELVIN_CALIBRATION_ENDPOINTS_INVALID" }
        require(
            t1 in KelvinTintWhitePoint.MIN_KELVIN..KelvinTintWhitePoint.MAX_KELVIN &&
                t2 in KelvinTintWhitePoint.MIN_KELVIN..KelvinTintWhitePoint.MAX_KELVIN,
        ) { "KELVIN_CALIBRATION_ENDPOINTS_INVALID" }
        return ((1.0 / kelvin - 1.0 / t1) / (1.0 / t2 - 1.0 / t1)).coerceIn(0.0, 1.0)
    }

    fun estimateCct(
        x: Double,
        y: Double,
    ): Double? {
        if (!x.isFinite() || !y.isFinite() || x <= 0.0 || y <= 0.0 || x + y >= 1.0) return null
        val n = (x - 0.3320) / (y - 0.1858)
        val cct = -449.0 * n * n * n + 3525.0 * n * n - 6823.3 * n + 5520.33
        return cct.takeIf { it.isFinite() && it in KelvinTintWhitePoint.MIN_KELVIN..KelvinTintWhitePoint.MAX_KELVIN }
    }

    fun estimateCctFromXyz(
        bigX: Double,
        bigY: Double,
        bigZ: Double,
    ): Double? {
        if (!bigX.isFinite() || !bigY.isFinite() || !bigZ.isFinite() || bigY <= 0.0) return null
        val sum = bigX + bigY + bigZ
        if (sum <= 0.0) return null
        return estimateCct(bigX / sum, bigY / sum)
    }

    fun autoKelvinFromXyz(
        bigX: Double,
        bigY: Double,
        bigZ: Double,
    ): KelvinTintWhitePoint? {
        val cct = estimateCctFromXyz(bigX, bigY, bigZ) ?: return null
        val rounded = kotlin.math.round(cct * 10.0) / 10.0
        return runCatching { KelvinTintWhitePoint(rounded, 0.0) }.getOrNull()
    }

    fun linearGains(spec: KelvinTintWhitePoint): LinearWhiteGain {
        val white = whitePoint(spec)
        val bigX = white.x / white.y
        val bigZ = (1.0 - white.x - white.y) / white.y
        val r = 3.2404542 * bigX - 1.5371385 - 0.4985314 * bigZ
        val g = -0.9692660 * bigX + 1.8760108 + 0.0415560 * bigZ
        val b = 0.0556434 * bigX - 0.2040259 + 1.0572252 * bigZ
        require(r > 1e-9 && g > 1e-9 && b > 1e-9) { "KELVIN_WHITE_UNREPRESENTABLE" }

        fun clamp(value: Double) = value.coerceIn(0.2, 40.0)
        return LinearWhiteGain(clamp(g / r), 1.0, clamp(g / b))
    }
}

data class AutoWhiteBalanceSelection(
    val kelvin: KelvinTintWhitePoint,
    val method: String,
    val reason: String,
) {
    init {
        require(method == METHOD) { "AUTO_WB_METHOD_UNSUPPORTED" }
        require(reason == REASON) { "AUTO_WB_REASON_UNSUPPORTED" }
    }

    companion object {
        const val METHOD = "MCCAMY_1992_XYZ_V1"
        const val REASON = "NEUTRAL_XYZ_ESTIMATE"

        fun fromXyz(
            bigX: Double,
            bigY: Double,
            bigZ: Double,
        ): AutoWhiteBalanceSelection? {
            val candidate = KelvinWhiteBalance.autoKelvinFromXyz(bigX, bigY, bigZ) ?: return null
            return AutoWhiteBalanceSelection(candidate, METHOD, REASON)
        }
    }
}
