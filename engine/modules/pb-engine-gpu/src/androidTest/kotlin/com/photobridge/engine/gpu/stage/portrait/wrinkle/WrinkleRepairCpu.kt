package com.photobridge.engine.gpu.stage.portrait.wrinkle

import com.photobridge.engine.gpu.nativebridge.NativeGpu

internal object WrinkleRepairCpu {
    data class Request(val region: Int, val amount: Double)

    fun repair(
        pixels: IntArray,
        roiWidth: Int,
        roiHeight: Int,
        roiX: Int,
        roiY: Int,
        imageWidth: Int,
        imageHeight: Int,
        skin: FloatArray,
        protect: FloatArray,
        xyz: FloatArray,
        requests: List<Request>,
        faceAmount: Double,
        isCurrent: () -> Boolean,
    ): IntArray {
        if (faceAmount <= 0.0 || requests.isEmpty()) return pixels
        NativeGpu.repairWrinkle(
            pixels, roiWidth, roiHeight, roiX, roiY, imageWidth, imageHeight, skin, protect, xyz,
            requests.map { it.region }.toIntArray(), requests.map { it.amount }.toDoubleArray(), faceAmount,
        ) { isCurrent() && !Thread.currentThread().isInterrupted }

        return pixels
    }
}
