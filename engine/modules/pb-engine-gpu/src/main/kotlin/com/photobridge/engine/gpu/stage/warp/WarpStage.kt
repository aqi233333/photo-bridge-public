package com.photobridge.engine.gpu.stage.warp

import com.photobridge.core.model.GeometrySpace
import com.photobridge.core.model.OrderedWarpField
import com.photobridge.core.plan.WarpPlan
import com.photobridge.engine.gpu.GpuFailure
import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.session.GpuSession
import java.util.concurrent.CancellationException

internal class WarpStage(private val programs: ProgramCache, private val version: String, private val atlases: WarpAtlasCache) {
    fun apply(session: GpuSession, source: GlTexture, warp: WarpPlan, isCurrent: () -> Boolean): GlTexture {
        if (!isCurrent()) throw CancellationException()
        if (warp.from.space != GeometrySpace.BASE || warp.to != warp.from.copy(space = GeometrySpace.EDIT)) {
            throw GpuFailure(GpuFailure.Code.UNSUPPORTED, "Warp plan does not map BASE to EDIT")
        }
        if (source.width > warp.from.width || source.height > warp.from.height) {
            throw GpuFailure(GpuFailure.Code.UNSUPPORTED, "Warp preview exceeds its fixed Base dimensions")
        }
        val grids = WarpAtlasCache.gridsOf(warp.grid)
        if (grids.isEmpty() || grids.size > OrderedWarpField.MAX_PEOPLE) {
            throw GpuFailure(GpuFailure.Code.UNSUPPORTED, "Warp plan has an unsupported people count")
        }
        grids.forEach { grid ->
            if (grid.from != warp.from || grid.to != warp.to) throw GpuFailure(GpuFailure.Code.UNSUPPORTED, "Warp grid frames differ from the plan")
        }
        check(source.poolHandle == session.pool.nativeHandle()) { "Warp input belongs to a different pool" }
        val atlas = atlases.obtain(warp.grid, isCurrent)
        val metadata = DoubleArray(grids.size * 6)
        grids.forEachIndexed { k, grid ->
            metadata[k * 6] = grid.left; metadata[k * 6 + 1] = grid.top
            metadata[k * 6 + 2] = grid.width; metadata[k * 6 + 3] = grid.height
            metadata[k * 6 + 4] = grid.columns.toDouble(); metadata[k * 6 + 5] = grid.rows.toDouble()
        }
        return session.pool.adoptNative(NativeGpu.executeWarp(session.pool.nativeHandle(), programs.nativeHandle(), source.resourceId,
            atlas, warp.from.width, warp.from.height, metadata, version) { isCurrent() && !Thread.currentThread().isInterrupted }, "warp_apply")
    }
}