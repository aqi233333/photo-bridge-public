package com.photobridge.engine.gpu.reference.tone

import com.photobridge.core.model.ToneParameters
import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.resource.Bindings
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TextureFormat
import com.photobridge.engine.gpu.resource.UniformBlock
import com.photobridge.engine.gpu.session.GpuSession

internal object ToneStage {
    fun apply(
        session: GpuSession,
        programs: ProgramCache,
        version: String,
        source: GlTexture,
        tone: ToneParameters,
        dehaze: DehazeStage.Result?,
    ): GlTexture {
        val lutTexture = NativeGpu.createToneTable(tone.toNative())
        try {
            val out = session.acquire(source.width, source.height, TextureFormat.RGBA8, "tone_out")
            var keep = false
            try {
                val bindings = Bindings().texture("source", source).rawTexture("uLut", lutTexture)
                val uniform =
                    UniformBlock()
                        .int("uDehazeOk", if (dehaze == null) 0 else 1)
                        .vec3("uA", dehaze?.plan?.aR ?: 1f, dehaze?.plan?.aG ?: 1f, dehaze?.plan?.aB ?: 1f)
                        .float("uStrength", dehaze?.plan?.strength ?: 0f)
                        .ivec2("uSmallSize", dehaze?.smallWidth ?: 1, dehaze?.smallHeight ?: 1)
                if (dehaze != null) bindings.texture("uT", dehaze.plane) else bindings.texture("uT", source)
                session.pass(programs.get("tone_apply", version), out, bindings, uniform)
                keep = true
                return out
            } finally {
                if (!keep) session.release(out)
            }
        } finally {
            DataTexture.delete(lutTexture)
        }
    }
}
