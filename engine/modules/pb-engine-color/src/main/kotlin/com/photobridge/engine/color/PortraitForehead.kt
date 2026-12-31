package com.photobridge.engine.color

import android.graphics.Bitmap
import android.os.Looper
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.model.FaceMesh
import java.util.concurrent.CancellationException
import kotlin.math.roundToInt

object PortraitForehead {
    fun workingBytes(
        width: Int,
        height: Int,
    ): Long {
        val scale = minOf(1.0, 2048.0 / maxOf(width, height))
        val mw = maxOf(32, (width * scale).roundToInt())
        val mh = maxOf(32, (height * scale).roundToInt())
        return PortraitForeheadKernel.workingBytes(width, height) + width.toLong() * height * 16 + mw.toLong() * mh * 44
    }

    fun applyToPrivate(
        bitmap: Bitmap,
        face: FaceMesh,
        segmentation: ColorMatchSegmentation,
        amount: Double,
        faceAmount: Double,
        maxWorkingBytes: Long,
        alphaFactor: FloatArray? = null,
        isCurrent: () -> Boolean,
    ) = applyRegion(bitmap, face, segmentation, amount, faceAmount, maxWorkingBytes, alphaFactor, isCurrent, 0)

    fun applyGlabellaToPrivate(
        bitmap: Bitmap,
        face: FaceMesh,
        segmentation: ColorMatchSegmentation,
        amount: Double,
        faceAmount: Double,
        maxWorkingBytes: Long,
        alphaFactor: FloatArray? = null,
        isCurrent: () -> Boolean,
    ) = applyRegion(bitmap, face, segmentation, amount, faceAmount, maxWorkingBytes, alphaFactor, isCurrent, 1)

    fun applyNasolabialToPrivate(
        bitmap: Bitmap,
        face: FaceMesh,
        segmentation: ColorMatchSegmentation,
        amount: Double,
        faceAmount: Double,
        maxWorkingBytes: Long,
        alphaFactor: FloatArray? = null,
        isCurrent: () -> Boolean,
    ) = applyRegion(bitmap, face, segmentation, amount, faceAmount, maxWorkingBytes, alphaFactor, isCurrent, 2)

    fun applyEyeWrinklesToPrivate(
        bitmap: Bitmap,
        face: FaceMesh,
        segmentation: ColorMatchSegmentation,
        amount: Double,
        faceAmount: Double,
        maxWorkingBytes: Long,
        alphaFactor: FloatArray? = null,
        isCurrent: () -> Boolean,
    ) = applyRegion(bitmap, face, segmentation, amount, faceAmount, maxWorkingBytes, alphaFactor, isCurrent, 4)

    private fun applyRegion(
        bitmap: Bitmap,
        face: FaceMesh,
        segmentation: ColorMatchSegmentation,
        amount: Double,
        faceAmount: Double,
        maxWorkingBytes: Long,
        alphaFactor: FloatArray?,
        isCurrent: () -> Boolean,
        region: Int,
    ) {
        check(Looper.myLooper() != Looper.getMainLooper())
        require(bitmap.isMutable && !bitmap.isRecycled && bitmap.config == Bitmap.Config.ARGB_8888 && bitmap.colorSpace?.isSrgb == true)

        fun current() {
            if (!isCurrent() || Thread.currentThread().isInterrupted)throw CancellationException()
        }
        current()
        if (workingBytes(bitmap.width, bitmap.height) >
            maxWorkingBytes
        ) {
            throw PortraitSkinLimit("MEMORY_BUDGET_EXCEEDED", "Forehead scratch exceeds request budget")
        }
        try {
            val mask = PortraitSkinMask(isCurrent).build(bitmap, face, segmentation)
            current()
            val w = bitmap.width
            val h = bitmap.height
            val xyz = face.copyCoordinates()
            val protect = NativePortraitSkin.skinProtection(xyz, w, h)
            val skin = FloatArray(w * h)
            require(alphaFactor == null || alphaFactor.size == mask.width * mask.height) { "Local protect factor size mismatch" }
            for (y in 0 until h) {
                current()
                for (x in 0 until w) {
                    val mx = minOf(mask.width - 1, x * mask.width / w)
                    val my = minOf(mask.height - 1, y * mask.height / h)
                    val base =
                        mask.weights[
                            my *
                                mask.width +
                                mx,
                        ]
                    ;skin[y * w + x] = if (alphaFactor == null) base else base * alphaFactor[my * mask.width + mx]
                }
            }
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val out =
                if (region == 0) {
                    PortraitForeheadKernel.repair(pixels, w, h, skin, protect, xyz, amount, faceAmount, isCurrent)
                } else if (region == 1) {
                    PortraitForeheadKernel.repairGlabella(pixels, w, h, skin, protect, xyz, amount, faceAmount, isCurrent)
                } else if (region == 2) {
                    PortraitForeheadKernel.repairNasolabial(pixels, w, h, skin, protect, xyz, amount, faceAmount, isCurrent)
                } else {
                    PortraitForeheadKernel.repairEyeWrinkles(pixels, w, h, skin, protect, xyz, amount, faceAmount, isCurrent)
                }
            current()
            bitmap.setPixels(out, 0, w, 0, 0, w, h)
        } catch (e: OutOfMemoryError) {
            throw PortraitSkinLimit("MEMORY_BUDGET_EXCEEDED", "Forehead allocation failed", e)
        }
    }
}
