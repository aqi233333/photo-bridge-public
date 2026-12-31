package com.photobridge.engine.gpu.stage.portrait.protect

import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.session.GpuSession

internal object ProtectMapStage {
    const val PROGRAM_VERSION = "protect-v2"

    fun build(session: GpuSession, programs: ProgramCache, version: String,
              roiX: Int, roiY: Int, roiWidth: Int, roiHeight: Int, imageWidth: Int, imageHeight: Int,
              coordinates: FloatArray, isCurrent: () -> Boolean): GlTexture {
        require(roiWidth > 0 && roiHeight > 0) { "Protection ROI must be non-empty" }
        val packet = NativeGpu.executeProtection(session.pool.nativeHandle(), programs.nativeHandle(), roiX, roiY,
            roiWidth, roiHeight, imageWidth, imageHeight, coordinates, version) {
            isCurrent() && !Thread.currentThread().isInterrupted
        }
        return session.pool.adoptNative(packet, "protect_out")
    }
}