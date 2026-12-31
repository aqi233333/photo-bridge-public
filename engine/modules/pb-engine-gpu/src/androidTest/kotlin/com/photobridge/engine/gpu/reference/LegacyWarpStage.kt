package com.photobridge.engine.gpu.reference

import com.photobridge.engine.gpu.stage.warp.WarpAtlasCache
import com.photobridge.core.model.GeometrySpace
import com.photobridge.core.model.OrderedWarpField
import com.photobridge.core.plan.WarpPlan
import com.photobridge.engine.gpu.GpuFailure
import com.photobridge.engine.gpu.resource.Bindings
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TextureFormat
import com.photobridge.engine.gpu.resource.UniformBlock
import com.photobridge.engine.gpu.session.GpuSession
import java.util.concurrent.CancellationException

internal class LegacyWarpStage(
    private val programs: ProgramCache,
    private val version: String,
    private val atlases: WarpAtlasCache,
) {
    fun apply(
        session: GpuSession,
        source: GlTexture,
        warp: WarpPlan,
        isCurrent: () -> Boolean,
    ): GlTexture {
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
            if (grid.from != warp.from || grid.to != warp.to) {
                throw GpuFailure(GpuFailure.Code.UNSUPPORTED, "Warp grid frames differ from the plan")
            }
        }
        val handle = atlases.obtain(warp.grid, isCurrent)
        val rect = FloatArray(OrderedWarpField.MAX_PEOPLE * 4)
        val dims = FloatArray(OrderedWarpField.MAX_PEOPLE * 4)
        grids.forEachIndexed { k, grid ->
            rect[k * 4] = grid.left.toFloat()
            rect[k * 4 + 1] = grid.top.toFloat()
            rect[k * 4 + 2] = grid.width.toFloat()
            rect[k * 4 + 3] = grid.height.toFloat()
            dims[k * 4] = grid.columns.toFloat()
            dims[k * 4 + 1] = grid.rows.toFloat()
            dims[k * 4 + 2] = (grid.width / (grid.columns - 1)).toFloat()
            dims[k * 4 + 3] = (grid.height / (grid.rows - 1)).toFloat()
        }
        val scaleX = warp.from.width.toDouble() / source.width
        val scaleY = warp.from.height.toDouble() / source.height
        val out = session.acquire(source.width, source.height, TextureFormat.RGBA8, "warp_apply")
        var keep = false
        try {
            session.pass(
                programs.get("warp_apply", version),
                out,
                Bindings()
                    .texture("source", source)
                    .rawTexture("uAtlas", handle, GlTexture.TARGET_2D),
                UniformBlock()
                    .int("uPeople", grids.size)
                    .array4f("uRect[0]", rect)
                    .array4f("uDims[0]", dims)
                    .vec2("uScale", scaleX.toFloat(), scaleY.toFloat()),
            )
            keep = true
            return out
        } finally {
            if (!keep) session.release(out)
        }
    }
}
