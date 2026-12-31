package com.photobridge.engine.gpu.reference.tone

import com.photobridge.core.model.ToneParameters.NativeLayout
import com.photobridge.engine.gpu.resource.Bindings
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TextureFormat
import com.photobridge.engine.gpu.resource.UniformBlock
import com.photobridge.engine.gpu.session.GpuSession
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal object LocalToneStage {
    fun hasLocal(values: DoubleArray): Boolean =
        abs(values[NativeLayout.SHADOWS]) > 0.01 ||
            abs(values[NativeLayout.HIGHLIGHTS]) > 0.01 ||
            abs(values[NativeLayout.CLARITY]) > 0.01

    fun lumaQuarter(
        session: GpuSession,
        programs: ProgramCache,
        version: String,
        source: GlTexture,
    ): GlTexture {
        val gw = max(1, source.width / 4)
        val gh = max(1, source.height / 4)
        val out = session.acquire(gw, gh, TextureFormat.R16F, "tone_luma_quarter")
        try {
            session.pass(
                programs.get("tone_luma_quarter", version),
                out,
                Bindings().texture("source", source),
                UniformBlock().ivec2("uSmallSize", gw, gh),
            )
            return out
        } catch (t: Throwable) {
            session.release(out)
            throw t
        }
    }

    fun localGain(
        session: GpuSession,
        programs: ProgramCache,
        version: String,
        luma: GlTexture,
        shadows: Double,
        highlights: Double,
        clarity: Double,
    ): GlTexture {
        val radius = max(2, (min(luma.width, luma.height) / 24.0).roundToInt())
        return guidedGain(
            session,
            programs,
            version,
            luma,
            radius,
            0.010f,
            "tone_local_gain",
            UniformBlock()
                .float("uShadows", (shadows / 100.0).toFloat())
                .float("uHighlights", (highlights / 100.0).toFloat())
                .float("uClarity", clarity.toFloat()),
        )
    }

    fun liftGain(
        session: GpuSession,
        programs: ProgramCache,
        version: String,
        luma: GlTexture,
        amount: Double,
    ): GlTexture {
        val radius = max(4, (min(luma.width, luma.height) / 6.0).roundToInt())
        return guidedGain(
            session,
            programs,
            version,
            luma,
            radius,
            2.0e-3f,
            "tone_lift_gain",
            UniformBlock().float("uAmount", (amount / 100.0).toFloat()),
        )
    }

    private fun guidedGain(
        session: GpuSession,
        programs: ProgramCache,
        version: String,
        luma: GlTexture,
        radius: Int,
        eps: Float,
        gainShader: String,
        gainUniforms: UniformBlock,
    ): GlTexture {
        val w = luma.width
        val h = luma.height
        val input = session.acquire(w, h, TextureFormat.RG16F, "tone_gf_input")
        val horizontal = session.acquire(w, h, TextureFormat.RG16F, "tone_gf_h")
        val vertical = session.acquire(w, h, TextureFormat.RG16F, "tone_gf_v")
        val ab = session.acquire(w, h, TextureFormat.RG16F, "tone_gf_ab")
        val abH = session.acquire(w, h, TextureFormat.RG16F, "tone_gf_abh")
        val abV = session.acquire(w, h, TextureFormat.RG16F, "tone_gf_abv")
        try {
            session.pass(programs.get("tone_gf_input", version), input, Bindings().texture("uY", luma))
            session.pass(
                programs.get("tone_box2", version),
                horizontal,
                Bindings().texture("source", input),
                UniformBlock().int("uDir", 0).int("uRadius", radius),
            )
            session.pass(
                programs.get("tone_box2", version),
                vertical,
                Bindings().texture("source", horizontal),
                UniformBlock().int("uDir", 1).int("uRadius", radius),
            )
            session.pass(
                programs.get("tone_gf_ab", version),
                ab,
                Bindings().texture("uMeans", vertical),
                UniformBlock().float("uEps", eps),
            )
            session.pass(
                programs.get("tone_box2", version),
                abH,
                Bindings().texture("source", ab),
                UniformBlock().int("uDir", 0).int("uRadius", radius),
            )
            session.pass(
                programs.get("tone_box2", version),
                abV,
                Bindings().texture("source", abH),
                UniformBlock().int("uDir", 1).int("uRadius", radius),
            )
            val gain = session.acquire(w, h, TextureFormat.R16F, "tone_gain")
            var keep = false
            try {
                session.pass(
                    programs.get(gainShader, version),
                    gain,
                    Bindings().texture("uAB", abV).texture("uY", luma),
                    gainUniforms,
                )
                keep = true
                return gain
            } finally {
                if (!keep) session.release(gain)
            }
        } finally {
            session.release(input)
            session.release(horizontal)
            session.release(vertical)
            session.release(ab)
            session.release(abH)
            session.release(abV)
        }
    }
}
