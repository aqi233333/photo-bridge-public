package com.photobridge.engine.gpu.stage.portrait.blemish

import com.photobridge.engine.color.PortraitBlemishKernel
import com.photobridge.engine.gpu.nativebridge.NativeGpu

internal object BlemishRepairCpu {
    fun repair(
        pixels: IntArray,
        roiWidth: Int,
        roiHeight: Int,
        roiX: Int,
        roiY: Int,
        imageWidth: Int,
        imageHeight: Int,
        skin: FloatArray,
        protectLow: BooleanArray,
        candidates: List<PortraitBlemishKernel.Point>,
        strength: Double,
        faceWidth: Double,
        corrected: Boolean,
        isCurrent: () -> Boolean,
    ): IntArray {
        val xy = IntArray(candidates.size * 2)
        candidates.forEachIndexed { i, candidate -> xy[i * 2] = candidate.x; xy[i * 2 + 1] = candidate.y }
        return NativeGpu.repairBlemish(
            pixels, roiWidth, roiHeight, roiX, roiY, imageWidth, imageHeight,
            skin, protectLow, xy, strength, faceWidth, corrected,
        ) { isCurrent() && !Thread.currentThread().isInterrupted }
    }
}
