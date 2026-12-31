package com.photobridge.engine.gpu.stage.tone

import com.photobridge.core.model.ToneParameters
import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.session.GpuSession

internal class ToneChain(
    private val programs: ProgramCache,
    private val version: String,
    private val floatSmall: Boolean,
) {
    fun render(session: GpuSession, source: GlTexture, tone: ToneParameters, isCurrent: () -> Boolean): GlTexture {
        check(source.poolHandle == session.pool.nativeHandle()) { "Tone input belongs to a different pool" }
        val packet = NativeGpu.executeToneChain(session.pool.nativeHandle(), programs.nativeHandle(), source.resourceId,
            tone.toNative(), version, floatSmall) { isCurrent() && !Thread.currentThread().isInterrupted }
        return session.pool.adoptNative(packet, "tone_color")
    }
}