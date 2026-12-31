package com.photobridge.core.model.dcp

class DcpKernel(
    profile: DcpProfile,
    matrixMix: Float = DcpDualIlluminant.defaultMix(profile).toFloat(),
) {
    private val mix = DcpDualIlluminant.effectiveMix(profile, matrixMix)

    private val pre = FloatArray(9)
    private val post = FloatArray(9)

    private val hasHsd = profile.hasHueSatMap
    private val hasLook = profile.hasLookTable
    private val beScale: Float
    private val curveLut: FloatArray?

    private val hsdDim = profile.hueSatMapDim
    private val hsdTab =
        if (profile.hueSatMap1 != null &&
            profile.hueSatMap2 != null
        ) {
            FloatArray(profile.hueSatMap1.size) { profile.hueSatMap1[it] * (1 - mix) + profile.hueSatMap2[it] * mix }
        } else {
            profile.hueSatMap1
        }
    private val hsdGamma = profile.hueSatMapEncoding
    private val lookDim = profile.lookTableDim
    private val lookTab = profile.lookTable
    private val lookGamma = profile.lookTableEncoding

    private val straight: FloatArray?

    private var o0 = 0f
    private var o1 = 0f
    private var o2 = 0f

    init {
        DcpValidation.validate(profile)
        require(matrixMix.isFinite() && matrixMix in 0f..1f)
        val camToXyz =
            forwardMatrix(profile, mix)
                ?: invert3(mixMatrix(profile.colorMatrix1, profile.colorMatrix2, mix))

        multiply(XYZ_D50_TO_LINEAR_PROPHOTO, camToXyz, pre)
        multiply(XYZ_D50_TO_LINEAR_SRGB, LINEAR_PROPHOTO_TO_XYZ_D50, post)

        val be = profile.baselineExposureOffset ?: profile.baselineExposure
        beScale = if (be != null) Math.pow(2.0, be.toDouble()).toFloat() else 1f

        curveLut =
            if (profile.hasToneCurve) {
                val curve = profile.toneCurve!!
                FloatArray(CURVE_N) { i -> evalCurve(curve, i / (CURVE_N - 1f)) }
            } else {
                null
            }

        straight =
            if (!hasHsd && !hasLook && curveLut == null && beScale == 1f) {
                val m = FloatArray(9)
                multiply(post, pre, m)
                m
            } else {
                null
            }
    }

    data class State(
        val pre: FloatArray,
        val post: FloatArray,
        val be: Float,
        val hsMeta: FloatArray?,
        val hsTab: FloatArray?,
        val lkMeta: FloatArray?,
        val lkTab: FloatArray?,
        val curveLut: FloatArray?,
    )

    fun exportState(): State {
        fun meta(
            dim: IntArray?,
            gamma: Boolean,
        ): FloatArray? =
            if (dim == null) {
                null
            } else {
                floatArrayOf(
                    dim.getOrElse(0) { 0 }.toFloat(),
                    dim.getOrElse(1) { 0 }.toFloat(),
                    dim.getOrElse(2) { 0 }.toFloat(),
                    if (gamma) 1f else 0f,
                )
            }
        return State(
            pre = pre,
            post = post,
            be = beScale,
            hsMeta = if (hasHsd) meta(hsdDim, hsdGamma) else null,
            hsTab = if (hasHsd) hsdTab else null,
            lkMeta = if (hasLook) meta(lookDim, lookGamma) else null,
            lkTab = if (hasLook) lookTab else null,
            curveLut = curveLut,
        )
    }

    fun apply(
        r: Float,
        g: Float,
        b: Float,
        out: FloatArray,
    ) {
        val s = straight
        if (s != null) {
            out[0] = enc(s[0] * r + s[1] * g + s[2] * b)
            out[1] = enc(s[3] * r + s[4] * g + s[5] * b)
            out[2] = enc(s[6] * r + s[7] * g + s[8] * b)
            return
        }
        var p0 = pre[0] * r + pre[1] * g + pre[2] * b
        var p1 = pre[3] * r + pre[4] * g + pre[5] * b
        var p2 = pre[6] * r + pre[7] * g + pre[8] * b

        if (hasHsd) {
            setHsvFromRgb(p0, p1, p2)
            hsd(hsdDim!!, hsdTab!!, hsdGamma)
            p0 = o0
            p1 = o1
            p2 = o2
        }
        if (beScale != 1f) {
            p0 *= beScale
            p1 *= beScale
            p2 *= beScale
        }
        if (hasLook) {
            setHsvFromRgb(p0, p1, p2)
            hsd(lookDim!!, lookTab!!, lookGamma)
            p0 = o0
            p1 = o1
            p2 = o2
        }
        val cl = curveLut
        if (cl != null) {
            p0 = cl[(p0.coerceIn(0f, 1f) * (CURVE_N - 1)).toInt()]
            p1 = cl[(p1.coerceIn(0f, 1f) * (CURVE_N - 1)).toInt()]
            p2 = cl[(p2.coerceIn(0f, 1f) * (CURVE_N - 1)).toInt()]
        }
        out[0] = enc(post[0] * p0 + post[1] * p1 + post[2] * p2)
        out[1] = enc(post[3] * p0 + post[4] * p1 + post[5] * p2)
        out[2] = enc(post[6] * p0 + post[7] * p1 + post[8] * p2)
    }


    private fun enc(v: Float): Float {
        val c =
            if (v < 0f) {
                0f
            } else if (v > 1f) {
                1f
            } else {
                v
            }
        return ENCODE[(c * (ENCODE_N - 1)).toInt()]
    }

    private fun dec(v: Float): Float {
        val c =
            if (v < 0f) {
                0f
            } else if (v > 1f) {
                1f
            } else {
                v
            }
        return DECODE[(c * (ENCODE_N - 1)).toInt()]
    }

    private fun hsd(
        dims: IntArray,
        table: FloatArray,
        gamma: Boolean,
    ) {
        val hIn = rgbToHsvH()
        val sIn = rgbToHsvS()
        val vIn = rgbToHsvV()
        val hueDiv = dims.getOrElse(0) { 0 }
        val satDiv = dims.getOrElse(1) { 0 }
        val valDiv = dims.getOrElse(2) { 0 }
        if (hueDiv < 2 || satDiv < 2 || valDiv < 1 || table.size < hueDiv * satDiv * valDiv * 3) {
            o0 = hIn
            o1 = sIn
            o2 = vIn
            return
        }
        val hScale = hueDiv / 6f
        val sScale = (satDiv - 1).toFloat()
        val vScale = (valDiv - 1).toFloat()
        val maxHue = hueDiv - 1
        val maxSat = satDiv - 2
        val maxVal = (valDiv - 2).coerceAtLeast(0)
        val hueStep = satDiv
        val valStep = hueDiv * satDiv

        var v = vIn
        var vEncoded = v
        if (gamma) vEncoded = enc(vIn)

        val hScaled = hIn * hScale
        val sScaled = sIn.coerceIn(0f, 1f) * sScale
        var h0 = hScaled.toInt().coerceAtLeast(0)
        val s0 = sScaled.toInt().coerceIn(0, maxSat)
        var h1 = h0 + 1
        if (h0 >= maxHue) {
            h0 = maxHue
            h1 = 0
        }
        val hf1 = hScaled - h0
        val sf1 = sScaled - s0
        val hf0 = 1f - hf1
        val sf0 = 1f - sf1

        var hueShift: Float
        var satScaleF: Float
        var valScaleF: Float

        if (valDiv < 2) {
            val e00 = h0 * hueStep + s0
            val e01 = e00 + (h1 - h0) * hueStep
            val hs0 = hf0 * table[e00 * 3] + hf1 * table[e01 * 3]
            val ss0 = hf0 * table[e00 * 3 + 1] + hf1 * table[e01 * 3 + 1]
            val vs0 = hf0 * table[e00 * 3 + 2] + hf1 * table[e01 * 3 + 2]
            val hs1 = hf0 * table[(e00 + 1) * 3] + hf1 * table[(e01 + 1) * 3]
            val ss1 = hf0 * table[(e00 + 1) * 3 + 1] + hf1 * table[(e01 + 1) * 3 + 1]
            val vs1 = hf0 * table[(e00 + 1) * 3 + 2] + hf1 * table[(e01 + 1) * 3 + 2]
            hueShift = sf0 * hs0 + sf1 * hs1
            satScaleF = sf0 * ss0 + sf1 * ss1
            valScaleF = sf0 * vs0 + sf1 * vs1
        } else {
            val vScaled = vEncoded.coerceIn(0f, 1f) * vScale
            val v0 = vScaled.toInt().coerceIn(0, maxVal)
            val v1 = (v0 + 1).coerceAtMost(valDiv - 1)
            val vf1 = vScaled - v0
            val vf0 = 1f - vf1
            val e00 = v0 * valStep + h0 * hueStep + s0
            val e01 = e00 + (h1 - h0) * hueStep
            val e10 = e00 + (v1 - v0) * valStep
            val e11 = e01 + (v1 - v0) * valStep

            fun interp(ch: Int): Float {
                val c00 = hf0 * table[e00 * 3 + ch] + hf1 * table[e01 * 3 + ch]
                val c10 = hf0 * table[e10 * 3 + ch] + hf1 * table[e11 * 3 + ch]
                val c01 = hf0 * table[(e00 + 1) * 3 + ch] + hf1 * table[(e01 + 1) * 3 + ch]
                val c11 = hf0 * table[(e10 + 1) * 3 + ch] + hf1 * table[(e11 + 1) * 3 + ch]
                val c0 = vf0 * c00 + vf1 * c10
                val c1 = vf0 * c01 + vf1 * c11
                return sf0 * c0 + sf1 * c1
            }
            hueShift = interp(0)
            satScaleF = interp(1)
            valScaleF = interp(2)
        }

        hueShift *= 6f / 360f
        var h = hIn + hueShift
        h = ((h % 6f) + 6f) % 6f
        val s = (sIn * satScaleF).coerceAtLeast(0f)
        v = if (gamma) dec(vEncoded * valScaleF) else v * valScaleF
        hsvToRgb(h, s, v)
    }

    private var hsvH = 0f
    private var hsvS = 0f
    private var hsvV = 0f

    private fun rgbToHsvH() = hsvH

    private fun rgbToHsvS() = hsvS

    private fun rgbToHsvV() = hsvV

    private fun setHsvFromRgb(
        r: Float,
        g: Float,
        b: Float,
    ) {
        val mn =
            if (r < g) {
                if (r < b) r else b
            } else {
                if (g < b) g else b
            }
        val mx =
            if (r > g) {
                if (r > b) r else b
            } else {
                if (g > b) g else b
            }
        val d = mx - mn
        hsvV = mx
        if (d < 1e-5f || mx <= 0f) {
            hsvH = 0f
            hsvS = 0f
            return
        }
        hsvS = d / mx
        var h =
            when (mx) {
                r -> (g - b) / d
                g -> 2f + (b - r) / d
                else -> 4f + (r - g) / d
            }
        if (h < 0f) {
            h += 6f
        } else if (h >= 6f) {
            h -= 6f
        }
        hsvH = h
    }

    private fun hsvToRgb(
        hIn: Float,
        sIn: Float,
        vIn: Float,
    ) {
        var h = hIn
        h = ((h % 6f) + 6f) % 6f
        val s = sIn.coerceIn(0f, 1f)
        val v = vIn
        val sector = h.toInt()
        val f = h - sector
        val p = v * (1f - s)
        val q = v * (1f - f * s)
        val t = v * (1f - (1f - f) * s)
        when (sector) {
            1 -> {
                o0 = q
                o1 = v
                o2 = p
            }
            2 -> {
                o0 = p
                o1 = v
                o2 = t
            }
            3 -> {
                o0 = p
                o1 = q
                o2 = v
            }
            4 -> {
                o0 = t
                o1 = p
                o2 = v
            }
            5 -> {
                o0 = v
                o1 = p
                o2 = q
            }
            else -> {
                o0 = v
                o1 = t
                o2 = p
            }
        }
    }

    private fun evalCurve(
        curve: FloatArray,
        xIn: Float,
    ): Float {
        val x = xIn.coerceIn(0f, 1f)
        var i = 0
        while (i + 3 < curve.size) {
            val x0 = curve[i]
            val y0 = curve[i + 1]
            val x1 = curve[i + 2]
            val y1 = curve[i + 3]
            if (x <= x1 || i + 5 >= curve.size) {
                if (x1 <= x0) return y0
                val t = ((x - x0) / (x1 - x0)).coerceIn(0f, 1f)
                return y0 + (y1 - y0) * t
            }
            i += 2
        }
        return x
    }

    private fun forwardMatrix(
        p: DcpProfile,
        mix: Float,
    ): FloatArray? {
        val f1 = p.forwardMatrix1
        val f2 = p.forwardMatrix2
        if (f1 == null && f2 == null) return null
        if (f1 == null) return f2!!.copyOf()
        if (f2 == null) return f1.copyOf()
        val t = mix.coerceIn(0f, 1f)
        return FloatArray(9) { i -> f1[i] * (1f - t) + f2[i] * t }
    }

    private fun mixMatrix(
        m1: FloatArray,
        m2: FloatArray?,
        mix: Float,
    ): FloatArray {
        if (m2 == null) return m1.copyOf()
        val t = mix.coerceIn(0f, 1f)
        return FloatArray(9) { i -> m1[i] * (1f - t) + m2[i] * t }
    }

    private fun multiply(
        a: FloatArray,
        b: FloatArray,
        out: FloatArray,
    ) {
        for (i in 0..2) {
            for (j in 0..2) {
                var s = 0f
                for (k in 0..2) s += a[i * 3 + k] * b[k * 3 + j]
                out[i * 3 + j] = s
            }
        }
    }

    private fun invert3(m: FloatArray): FloatArray {
        val a = m[0]
        val b = m[1]
        val c = m[2]
        val d = m[3]
        val e = m[4]
        val f = m[5]
        val g = m[6]
        val h = m[7]
        val i = m[8]
        val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
        require(kotlin.math.abs(det) >= 1e-10f) { "Singular DCP matrix" }
        val inv = 1f / det
        return floatArrayOf(
            (e * i - f * h) * inv,
            (c * h - b * i) * inv,
            (b * f - c * e) * inv,
            (f * g - d * i) * inv,
            (a * i - c * g) * inv,
            (c * d - a * f) * inv,
            (d * h - e * g) * inv,
            (b * g - a * h) * inv,
            (a * e - b * d) * inv,
        )
    }

    companion object {
        private const val ENCODE_N = 4096
        private const val CURVE_N = 4096

        private val ENCODE =
            FloatArray(ENCODE_N) { i ->
                val c = i / (ENCODE_N - 1f)
                if (c <= 0.0031308f) {
                    12.92f * c
                } else {
                    1.055f * Math.pow(c.toDouble(), 1.0 / 2.4).toFloat() - 0.055f
                }
            }

        private val DECODE =
            FloatArray(ENCODE_N) { i ->
                val c = i / (ENCODE_N - 1f)
                if (c <= 0.04045f) {
                    c / 12.92f
                } else {
                    Math.pow((c + 0.055) / 1.055, 2.4).toFloat()
                }
            }

        private val XYZ_D50_TO_LINEAR_SRGB =
            floatArrayOf(
                3.1338561f,
                -1.6168667f,
                -0.4906146f,
                -0.9787684f,
                1.9161415f,
                0.0334540f,
                0.0719453f,
                -0.2289914f,
                1.4052427f,
            )
        private val XYZ_D50_TO_LINEAR_PROPHOTO =
            floatArrayOf(
                1.3459433f,
                -0.2556075f,
                -0.0511118f,
                -0.5445989f,
                1.5081673f,
                0.0205351f,
                0.0000000f,
                0.0000000f,
                1.2118128f,
            )
        private val LINEAR_PROPHOTO_TO_XYZ_D50 =
            floatArrayOf(
                0.7976749f,
                0.1351917f,
                0.0313534f,
                0.2880402f,
                0.7118741f,
                0.0000857f,
                0.0000000f,
                0.0000000f,
                0.8252100f,
            )
    }
}
