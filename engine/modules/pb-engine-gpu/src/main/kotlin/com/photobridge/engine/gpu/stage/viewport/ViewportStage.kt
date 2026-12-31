package com.photobridge.engine.gpu.stage.viewport

import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.core.plan.RenderPlan
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.session.GpuSession

internal object ViewportStage {
    fun apply(session: GpuSession, programs: ProgramCache, version: String, source: GlTexture, plan: RenderPlan): GlTexture {
        check(source.poolHandle == session.pool.nativeHandle()) { "Viewport input belongs to a different pool" }
        val g = plan.geometry
        val v = plan.viewport
        return session.pool.adoptNative(NativeGpu.executeViewport(session.pool.nativeHandle(), programs.nativeHandle(), source.resourceId,
            g.sourceWidth, g.sourceHeight, g.width, g.height, v.turns, v.flipH, v.flipV,
            doubleArrayOf(v.left, v.top, v.right, v.bottom), version) { !Thread.currentThread().isInterrupted }, "viewport")
    }
}
