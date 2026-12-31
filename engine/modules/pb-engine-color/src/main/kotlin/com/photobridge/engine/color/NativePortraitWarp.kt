package com.photobridge.engine.color

import com.photobridge.core.model.DisplacementGrid
import com.photobridge.core.model.OrderedWarpField
import com.photobridge.core.model.RasterWarpField
import java.util.concurrent.CancellationException

internal fun interface WarpRasterProgress {
    fun current(): Boolean
}

object NativePortraitWarp {
    init {
        System.loadLibrary("photobridge_color")
    }

    fun render(
        pixels: IntArray,
        width: Int,
        height: Int,
        grid: RasterWarpField,
        isCurrent: () -> Boolean,
    ): IntArray {
        val leaves =
            when (grid) {
                is DisplacementGrid -> listOf(grid)
                is OrderedWarpField -> grid.people.map { it.grid }
                else -> throw IllegalArgumentException("Unsupported warp grid")
            }
        val metadata = DoubleArray(leaves.size * 6)
        val values =
            Array(leaves.size) { i ->
                val leaf = leaves[i]
                val o = i * 6
                metadata[o] = leaf.left
                metadata[o + 1] = leaf.top
                metadata[o + 2] = leaf.width
                metadata[o + 3] = leaf.height
                metadata[o + 4] = leaf.columns.toDouble()
                metadata[o + 5] = leaf.rows.toDouble()
                leaf.copyDisplacements()
            }
        val output = IntArray(pixels.size)
        val progress = WarpRasterProgress { isCurrent() && !Thread.currentThread().isInterrupted }
        when (val status = renderNative(pixels, output, width, height, grid.from.width, grid.from.height, metadata, values, progress)) {
            0 -> return output
            1 -> throw CancellationException()
            -4 -> throw NativeColorFailure("MEMORY_BUDGET_EXCEEDED", status, "Unable to allocate warp scratch", "Native warp")
            else -> throw NativeColorFailure("WARP_GEOMETRY_MISMATCH", status, "Native raster geometry was rejected", "Native warp")
        }
    }

    @JvmStatic private external fun renderNative(
        input: IntArray,
        output: IntArray,
        width: Int,
        height: Int,
        baseWidth: Int,
        baseHeight: Int,
        metadata: DoubleArray,
        samples: Array<DoubleArray>,
        progress: WarpRasterProgress,
    ): Int
}
