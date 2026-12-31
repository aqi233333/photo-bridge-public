package com.photobridge.engine.gpu.reference.tone

import com.photobridge.core.model.ToneParameters
import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.core.model.ToneParameters.NativeLayout
import com.photobridge.engine.gpu.resource.Bindings
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TextureFormat
import com.photobridge.engine.gpu.resource.UniformBlock
import com.photobridge.engine.gpu.session.GpuSession

internal object ColorStage {
    fun apply(
        session: GpuSession,
        programs: ProgramCache,
        version: String,
        source: GlTexture,
        tone: ToneParameters,
        gain: GlTexture?,
        lift: GlTexture?,
    ): GlTexture {
        val values = tone.toNative()
        val hsl = NativeGpu.createHslTable(values)
        val hslTexture = hsl[0]
        try {
            val out = session.acquire(source.width, source.height, TextureFormat.RGBA8, "tone_color")
            var keep = false
            try {
                val bindings =
                    Bindings()
                        .texture("source", source)
                        .texture("uGain", gain ?: source)
                        .texture("uLift", lift ?: source)
                        .rawTexture("uHsl", hslTexture)
                val uniform =
                    UniformBlock()
                        .int("uHasLocal", if (gain == null) 0 else 1)
                        .int("uHasLift", if (lift == null) 0 else 1)
                        .int("uMonochrome", if (values[NativeLayout.MONOCHROME] != 0.0) 1 else 0)
                        .float("uSaturation", values[NativeLayout.SATURATION].toFloat())
                        .float("uVibrance", values[NativeLayout.VIBRANCE].toFloat())
                        .int("uHslActive", hsl[1])
                        .float("uVignette", values[NativeLayout.VIGNETTE].toFloat())
                session.pass(programs.get("tone_color", version), out, bindings, uniform)
                keep = true
                return out
            } finally {
                if (!keep) session.release(out)
            }
        } finally {
            DataTexture.delete(hslTexture)
        }
    }
}
