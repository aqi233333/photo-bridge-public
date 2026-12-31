package com.photobridge.engine.jpeg

import android.graphics.Bitmap
import com.photobridge.core.model.RasterWarpField
import com.photobridge.core.render.PreparedGeometryEffect
import com.photobridge.core.render.RenderLimit

class FixedPortraitGeometry(
    override val grid: RasterWarpField,
    private val budgetBytes: Long,
) : PreparedGeometryEffect {
    init {
        require(grid is com.photobridge.core.model.DisplacementGrid || grid is com.photobridge.core.model.OrderedWarpField)
    }

    override val workingBytes = grid.storageBytes + 65536

    override fun scratchBytes(
        width: Int,
        height: Int,
    ) = PortraitWarpSampler.workingBytes(width, height, grid)

    override fun plannedBytes(
        width: Int,
        height: Int,
    ) = scratchBytes(width, height)

    override fun validateBase(
        width: Int,
        height: Int,
    ) {
        if (width != grid.from.width || height != grid.from.height) throw RenderLimit("WARP_GEOMETRY_MISMATCH", "Fixed Base changed")
    }

    override fun warp(
        bitmap: Bitmap,
        isCurrent: () -> Boolean,
    ) = PortraitWarpSampler.render(bitmap, grid.from, grid, grid.identity, budgetBytes, isCurrent)
}
