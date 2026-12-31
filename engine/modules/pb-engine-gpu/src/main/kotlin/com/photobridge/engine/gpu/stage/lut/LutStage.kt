package com.photobridge.engine.gpu.stage.lut

import com.photobridge.core.model.CubeLut
import com.photobridge.core.model.LutInstance
import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.LutTextureCache
import com.photobridge.engine.gpu.session.GpuSession

internal class LutStage(private val programs: ProgramCache, private val version: String, private val textures: LutTextureCache) {
    fun apply(session: GpuSession, source: GlTexture, instance: LutInstance, lut: CubeLut): GlTexture {
        if (instance.amount <= 0.0) return source
        check(source.poolHandle == session.pool.nativeHandle()) { "LUT input belongs to a different pool" }
        val table = textures.obtain(instance.hash, lut)
        return session.pool.adoptNative(NativeGpu.executeLut(session.pool.nativeHandle(), programs.nativeHandle(), source.resourceId,
            table, lut.size, instance.amount, version) { !Thread.currentThread().isInterrupted }, "lut_apply")
    }
}