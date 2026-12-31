package com.photobridge.engine.gpu.reference.tone

import com.photobridge.engine.gpu.resource.Bindings
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TextureFormat
import com.photobridge.engine.gpu.resource.UniformBlock
import com.photobridge.engine.gpu.session.GpuSession

internal object DenoiseStage {
    fun apply(
        session: GpuSession,
        programs: ProgramCache,
        version: String,
        source: GlTexture,
        amount: Double,
    ): GlTexture {
        val s = (amount / 100.0).toFloat()
        val radius = if (s > 0.55f) 2 else 1
        val sigma = 0.012f + 0.075f * s
        val invR = 1f / (2f * sigma * sigma)
        val out = session.acquire(source.width, source.height, TextureFormat.RGBA8, "tone_denoise")
        try {
            session.pass(
                programs.get("tone_denoise", version),
                out,
                Bindings().texture("source", source),
                UniformBlock()
                    .int("uRadius", radius)
                    .float("uInvR", invR)
                    .float("uMix", 0.35f + 0.5f * s),
            )
            return out
        } catch (t: Throwable) {
            session.release(out)
            throw t
        }
    }
}
