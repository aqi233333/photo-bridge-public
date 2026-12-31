package com.photobridge.engine.gpu.reference

import com.photobridge.core.model.CubeLut
import com.photobridge.core.model.LutInstance
import com.photobridge.engine.gpu.resource.Bindings
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TextureFormat
import com.photobridge.engine.gpu.resource.UniformBlock
import com.photobridge.engine.gpu.resource.LutTextureCache
import com.photobridge.engine.gpu.session.GpuSession

internal class LegacyLutStage(
    private val programs: ProgramCache,
    private val version: String,
    private val textures: LutTextureCache,
) {
    fun apply(
        session: GpuSession,
        source: GlTexture,
        instance: LutInstance,
        lut: CubeLut,
    ): GlTexture {
        if (instance.amount <= 0.0) return source
        val handle = textures.obtain(instance.hash, lut)
        val out = session.acquire(source.width, source.height, TextureFormat.RGBA8, "lut_apply")
        var keep = false
        try {
            session.pass(
                programs.get("lut_apply", version),
                out,
                Bindings()
                    .texture("source", source)
                    .rawTexture("uLut", handle, GlTexture.TARGET_3D),
                UniformBlock()
                    .float("uAmount", instance.amount.toFloat())
                    .int("uSize", lut.size),
            )
            keep = true
            return out
        } finally {
            if (!keep) session.release(out)
        }
    }
}
