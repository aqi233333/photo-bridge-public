package com.photobridge.engine.gpu.stage.warp

import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.core.model.DisplacementGrid
import com.photobridge.core.model.OrderedWarpField
import com.photobridge.core.model.RasterWarpField
import com.photobridge.engine.gpu.GpuFailure
import java.util.concurrent.CancellationException

internal class WarpAtlasCache {
    fun obtain(field: RasterWarpField, isCurrent: () -> Boolean): Int {
        NativeGpu.cachedWarpAtlas(field.contentHash).takeIf { it != 0 }?.let { return it }
        if (!isCurrent()) throw CancellationException()
        val grids = gridsOf(field)
        val values = grids.map { grid ->
            if (!isCurrent()) throw CancellationException()
            grid.copyDisplacements()
        }.toTypedArray()
        return NativeGpu.createWarpAtlas(
            field.contentHash, grids.map { it.columns }.toIntArray(),
            grids.map { it.rows }.toIntArray(), values,
        )
    }

    companion object {
        const val WIDTH = 128
        const val ATLAS_ROWS = 160

        fun gridsOf(field: RasterWarpField): List<DisplacementGrid> =
            when (field) {
                is OrderedWarpField -> field.people.map { it.grid }
                is DisplacementGrid -> listOf(field)
                else -> throw GpuFailure(GpuFailure.Code.UNSUPPORTED, "Uncertified raster geometry")
            }

        fun atlasBytes(field: RasterWarpField): Long = WIDTH.toLong() * ATLAS_ROWS * gridsOf(field).size * 8
    }
}
