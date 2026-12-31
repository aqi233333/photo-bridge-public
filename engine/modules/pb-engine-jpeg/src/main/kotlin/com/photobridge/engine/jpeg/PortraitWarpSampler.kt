package com.photobridge.engine.jpeg

import android.graphics.Bitmap
import android.graphics.ColorSpace
import com.photobridge.core.model.DisplacementGrid
import com.photobridge.core.model.GeometryFrame
import com.photobridge.core.model.GeometryIdentity
import com.photobridge.core.model.GeometrySpace
import com.photobridge.core.model.OrderedWarpField
import com.photobridge.core.model.PipelineLimits
import com.photobridge.core.model.RasterWarpField
import com.photobridge.core.render.RenderLimit
import com.photobridge.engine.color.NativeColorFailure
import com.photobridge.engine.color.NativePortraitWarp
import java.util.concurrent.CancellationException

object PortraitWarpSampler {
    const val VERSION = "srgb8-warp-bilinear-premultiplied-clamp-v1"
    const val ORDERED_VERSION = "srgb8-ordered-warp-once-bilinear-premultiplied-clamp-v2"

    @JvmStatic fun workingBytes(
        width: Int,
        height: Int,
        grid: RasterWarpField,
    ): Long {
        require(grid is DisplacementGrid || grid is OrderedWarpField)
        require(width in 1..PipelineLimits.MAX_DIMENSION && height in 1..PipelineLimits.MAX_DIMENSION)
        return width.toLong() * height * 12 + width * 16L + 3 * grid.storageBytes + 65536
    }

    @JvmStatic fun render(
        source: Bitmap,
        base: GeometryFrame,
        grid: RasterWarpField,
        identity: GeometryIdentity,
        budgetBytes: Long,
        isCurrent: () -> Boolean = { true },
    ): Bitmap {
        fun current() {
            if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
        }
        current()
        if (grid !is DisplacementGrid &&
            grid !is OrderedWarpField
        ) {
            throw RenderLimit("WARP_GEOMETRY_MISMATCH", "Uncertified raster geometry")
        }
        if (source.isRecycled ||
            source.config != Bitmap.Config.ARGB_8888 ||
            source.colorSpace != ColorSpace.get(ColorSpace.Named.SRGB) ||
            (source.hasAlpha() && !source.isPremultiplied)
        ) {
            throw RenderLimit("WARP_INPUT_UNSUPPORTED", "Warp requires a live premultiplied sRGB8 bitmap")
        }
        if (base.space != GeometrySpace.BASE ||
            grid.from != base ||
            grid.to !=
            base.copy(
                space = GeometrySpace.EDIT,
            ) ||
            grid.identity != identity
        ) {
            throw RenderLimit("WARP_GEOMETRY_MISMATCH", "Fixed warp identity or Base frame does not match")
        }
        val width = source.width
        val height = source.height
        if (width > base.width || height > base.height) {
            throw RenderLimit("WARP_GEOMETRY_MISMATCH", "Preview cannot exceed its fixed Base dimensions")
        }
        if (width.toLong() * height > PipelineLimits.MAX_PIXELS || workingBytes(width, height, grid) > budgetBytes) {
            throw RenderLimit("MEMORY_BUDGET_EXCEEDED", "Warp scratch exceeds the explicit request budget")
        }
        var target: Bitmap? = null
        try {
            val input = IntArray(width * height)
            current()
            source.getPixels(input, 0, width, 0, 0, width, height)
            val output = NativePortraitWarp.render(input, width, height, grid, isCurrent)
            current()
            target = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, true, ColorSpace.get(ColorSpace.Named.SRGB))
            target.setPixels(output, 0, width, 0, 0, width, height)
            current()
            return target.also { target = null }
        } catch (e: NativeColorFailure) {
            throw RenderLimit(e.code, e.message ?: "Native warp sampling failed", e)
        } catch (e: OutOfMemoryError) {
            throw RenderLimit("MEMORY_BUDGET_EXCEEDED", "Unable to allocate warp scratch")
        } finally {
            target?.recycle()
        }
    }
}
