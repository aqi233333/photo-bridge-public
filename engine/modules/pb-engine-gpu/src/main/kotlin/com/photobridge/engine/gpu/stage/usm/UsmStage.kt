package com.photobridge.engine.gpu.stage.usm

import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.session.GpuSession

internal object UsmStage {
    fun apply(session: GpuSession, programs: ProgramCache, version: String, source: GlTexture, sharpen: Double): GlTexture {
        check(source.poolHandle == session.pool.nativeHandle()) { "USM input belongs to a different pool" }
        val packet = NativeGpu.executeUsm(session.pool.nativeHandle(), programs.nativeHandle(), source.resourceId, sharpen, version) {
            !Thread.currentThread().isInterrupted
        }
        return session.pool.adoptNative(packet, "usm_out")
    }
}