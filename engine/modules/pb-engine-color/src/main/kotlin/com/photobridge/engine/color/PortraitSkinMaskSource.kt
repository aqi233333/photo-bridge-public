package com.photobridge.engine.color

import android.graphics.Bitmap
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.model.FaceMesh
import com.photobridge.core.model.PipelineLimits
import java.util.concurrent.CancellationException
import kotlin.math.roundToInt

object PortraitSkinMaskSource {
    const val ALGORITHM = "photobridge-portrait-skin-mask-edge2048-srgb8-raw-v2"

    fun requiredBytes(
        width: Int,
        height: Int,
    ): Long {
        require(width in 32..PipelineLimits.MAX_DIMENSION && height in 32..PipelineLimits.MAX_DIMENSION)
        val scale = minOf(1.0, 2048.0 / maxOf(width, height))
        val mw = maxOf(32, (width * scale).roundToInt())
        val mh = maxOf(32, (height * scale).roundToInt())
        return mw.toLong() * mh * 48 + 2L * 1024 * 1024
    }

    fun build(
        bitmap: Bitmap,
        face: FaceMesh,
        segmentation: ColorMatchSegmentation,
        maxWorkingBytes: Long,
        isCurrent: () -> Boolean,
    ): PortraitSkinMaskWeights {
        require(!bitmap.isRecycled && bitmap.config == Bitmap.Config.ARGB_8888 && bitmap.colorSpace?.isSrgb == true) {
            "SKIN_MASK_PIXELS_UNSUPPORTED"
        }
        require(
            bitmap.width in 32..PipelineLimits.MAX_DIMENSION &&
                bitmap.height in 32..PipelineLimits.MAX_DIMENSION &&
                bitmap.width.toLong() * bitmap.height <= PipelineLimits.MAX_PIXELS,
        ) {
            "SKIN_MASK_PIXELS_UNSUPPORTED"
        }
        if (maxWorkingBytes <= 0 || requiredBytes(bitmap.width, bitmap.height) > maxWorkingBytes) {
            throw PortraitSkinRangeLimit("PORTRAIT_SKIN_MASK_BUDGET", "Skin mask exceeds the working budget")
        }
        if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
        return try {
            val mask = PortraitSkinMask(isCurrent).build(bitmap, face, segmentation)
            if (!isCurrent()) throw CancellationException()
            PortraitSkinMaskWeights(mask.width, mask.height, mask.weights)
        } catch (_: OutOfMemoryError) {
            throw PortraitSkinRangeLimit("PORTRAIT_SKIN_MASK_BUDGET", "Skin mask allocation failed")
        }
    }
}
