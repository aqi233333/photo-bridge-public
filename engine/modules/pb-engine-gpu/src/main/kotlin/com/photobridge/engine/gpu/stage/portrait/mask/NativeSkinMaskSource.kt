package com.photobridge.engine.gpu.stage.portrait.mask

import android.graphics.Bitmap
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.model.FaceMesh
import com.photobridge.core.model.PipelineLimits
import com.photobridge.engine.color.PortraitSkinMaskWeights
import com.photobridge.engine.color.PortraitSkinRangeLimit
import com.photobridge.engine.gpu.GpuFailure
import com.photobridge.engine.gpu.nativebridge.NativeGpu

internal object NativeSkinMaskSource {
    fun build(bitmap: Bitmap, face: FaceMesh, segmentation: ColorMatchSegmentation,
              budget: Long, isCurrent: () -> Boolean): PortraitSkinMaskWeights {
        require(!bitmap.isRecycled && bitmap.config == Bitmap.Config.ARGB_8888 && bitmap.colorSpace?.isSrgb == true &&
            bitmap.width in 32..PipelineLimits.MAX_DIMENSION && bitmap.height in 32..PipelineLimits.MAX_DIMENSION &&
            bitmap.width.toLong() * bitmap.height <= PipelineLimits.MAX_PIXELS) { "SKIN_MASK_PIXELS_UNSUPPORTED" }
        return try {
            NativeGpu.buildSkinMask(bitmap, face.copyCoordinates(), segmentation.copyClasses(),
                segmentation.width, segmentation.height, budget) { isCurrent() && !Thread.currentThread().isInterrupted }
        } catch (error: GpuFailure) {
            if (error.code == GpuFailure.Code.RESOURCE_BUDGET) {
                throw PortraitSkinRangeLimit("PORTRAIT_SKIN_MASK_BUDGET", error.message.orEmpty())
            }
            throw error
        } catch (_: OutOfMemoryError) {
            throw PortraitSkinRangeLimit("PORTRAIT_SKIN_MASK_BUDGET", "Skin mask allocation failed")
        }
    }
}
