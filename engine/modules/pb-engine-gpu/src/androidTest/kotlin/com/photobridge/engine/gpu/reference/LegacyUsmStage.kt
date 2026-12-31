package com.photobridge.engine.gpu.reference

import com.photobridge.engine.gpu.GpuFailure
import com.photobridge.engine.gpu.resource.Bindings
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TextureFormat
import com.photobridge.engine.gpu.resource.UniformBlock
import com.photobridge.engine.gpu.session.GpuSession
import kotlin.math.exp
import kotlin.math.roundToInt

internal object LegacyUsmStage {
    private const val MAX_RADIUS = 6
    private const val TAPS = MAX_RADIUS * 2 + 1

    fun apply(
        session: GpuSession,
        programs: ProgramCache,
        version: String,
        source: GlTexture,
        sharpen: Double,
    ): GlTexture {
        val amount = sharpen / 100.0
        val sigma = 1.0 + amount
        val radius = maxOf(1, (sigma * 3).roundToInt())
        if (radius > MAX_RADIUS) throw GpuFailure(GpuFailure.Code.UNSUPPORTED, "USM sigma $sigma exceeds 13-tap kernel")
        val kernel = kernel(sigma, radius)
        val temps = ArrayList<GlTexture>()
        var result: GlTexture? = null
        try {
            val y = session.acquire(source.width, source.height, TextureFormat.R16F, "usm_y")
            temps.add(y)
            session.pass(programs.get("usm_luma", version), y, Bindings().texture("source", source))

            val blurH = session.acquire(source.width, source.height, TextureFormat.R16F, "usm_blur_h")
            temps.add(blurH)
            session.pass(
                programs.get("usm_blur", version),
                blurH,
                Bindings().texture("source", y),
                UniformBlock().int("uDir", 0).int("uRadius", radius).array1f("uKernel[0]", kernel),
            )

            val blurV = session.acquire(source.width, source.height, TextureFormat.R16F, "usm_blur_v")
            temps.add(blurV)
            session.pass(
                programs.get("usm_blur", version),
                blurV,
                Bindings().texture("source", blurH),
                UniformBlock().int("uDir", 1).int("uRadius", radius).array1f("uKernel[0]", kernel),
            )

            val out = session.acquire(source.width, source.height, TextureFormat.RGBA8, "usm_out")
            temps.add(out)
            session.pass(
                programs.get("usm_composite", version),
                out,
                Bindings().texture("source", source).texture("uY", y).texture("uB", blurV),
                UniformBlock().float("uAmount", amount.toFloat()),
            )
            result = out
            return out
        } finally {
            temps.forEach { if (it !== result) session.release(it) }
        }
    }

    private fun kernel(
        sigma: Double,
        radius: Int,
    ): FloatArray {
        val raw = DoubleArray(TAPS)
        val s2 = 2 * sigma * sigma
        var sum = 0.0
        for (i in -radius..radius) {
            val v = exp(-(i.toDouble() * i) / s2)
            raw[i + radius] = v
            sum += v
        }
        return FloatArray(TAPS) { (raw[it] / sum).toFloat() }
    }
}
