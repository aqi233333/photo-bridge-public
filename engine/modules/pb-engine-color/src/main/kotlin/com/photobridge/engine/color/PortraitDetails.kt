package com.photobridge.engine.color

import android.graphics.Bitmap
import android.os.Looper
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.model.FaceMesh
import java.util.concurrent.CancellationException
import kotlin.math.roundToInt

object PortraitDetails {
    private fun detailFactor(
        width: Int,
        height: Int,
        alphaFactor: FloatArray?,
    ): FloatArray? {
        if (alphaFactor == null)return null
        val scale = minOf(1.0, 2048.0 / maxOf(width, height))
        val mw = maxOf(32, (width * scale).roundToInt())
        val mh = maxOf(32, (height * scale).roundToInt())
        require(alphaFactor.size == mw * mh) { "Local protect factor size mismatch" }
        return FloatArray(width * height) { i -> alphaFactor[(i / width) * mh / height * mw + (i % width) * mw / width] }
    }

    fun workingBytes(
        width: Int,
        height: Int,
    ): Long {
        val scale = minOf(1.0, 2048.0 / maxOf(width, height))
        val mw = maxOf(32, (width * scale).roundToInt())
        val mh = maxOf(32, (height * scale).roundToInt())
        return PortraitDetailsKernel.workingBytes(width, height) + width.toLong() * height * 16 + mw.toLong() * mh * 44
    }

    fun applyEyeClarityToPrivate(
        bitmap: Bitmap,
        face: FaceMesh,
        amount: Double,
        faceAmount: Double,
        maxWorkingBytes: Long,
        alphaFactor: FloatArray? = null,
        isCurrent: () -> Boolean,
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
            throw PortraitSkinLimit("MEMORY_BUDGET_EXCEEDED", "Detail scratch exceeds request budget")
        }
        try {
            val w = bitmap.width
            val h = bitmap.height
            val xyz = face.copyCoordinates()
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val out =
                PortraitDetailsKernel.repairEyeClarity(
                    pixels,
                    w,
                    h,
                    xyz,
                    amount,
                    faceAmount,
                    detailFactor(w, h, alphaFactor),
                    isCurrent,
                )
            current()
            bitmap.setPixels(out, 0, w, 0, 0, w, h)
        } catch (e: OutOfMemoryError) {
            throw PortraitSkinLimit("MEMORY_BUDGET_EXCEEDED", "Detail allocation failed", e)
        }
    }

    fun applyScleraToPrivate(
        bitmap: Bitmap,
        face: FaceMesh,
        amount: Double,
        faceAmount: Double,
        maxWorkingBytes: Long,
        alphaFactor: FloatArray? = null,
        isCurrent: () -> Boolean,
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
            throw PortraitSkinLimit("MEMORY_BUDGET_EXCEEDED", "Detail scratch exceeds request budget")
        }
        try {
            val w = bitmap.width
            val h = bitmap.height
            val xyz = face.copyCoordinates()
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val out = PortraitDetailsKernel.repairSclera(pixels, w, h, xyz, amount, faceAmount, detailFactor(w, h, alphaFactor), isCurrent)
            current()
            bitmap.setPixels(out, 0, w, 0, 0, w, h)
        } catch (e: OutOfMemoryError) {
            throw PortraitSkinLimit("MEMORY_BUDGET_EXCEEDED", "Detail allocation failed", e)
        }
    }

    fun applyTeethToPrivate(
        bitmap: Bitmap,
        face: FaceMesh,
        amount: Double,
        faceAmount: Double,
        maxWorkingBytes: Long,
        alphaFactor: FloatArray? = null,
        isCurrent: () -> Boolean,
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
            throw PortraitSkinLimit("MEMORY_BUDGET_EXCEEDED", "Detail scratch exceeds request budget")
        }
        try {
            val w = bitmap.width
            val h = bitmap.height
            val xyz = face.copyCoordinates()
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val out = PortraitDetailsKernel.repairTeeth(pixels, w, h, xyz, amount, faceAmount, detailFactor(w, h, alphaFactor), isCurrent)
            current()
            bitmap.setPixels(out, 0, w, 0, 0, w, h)
        } catch (e: OutOfMemoryError) {
            throw PortraitSkinLimit("MEMORY_BUDGET_EXCEEDED", "Detail allocation failed", e)
        }
    }

    fun applyDarkCircleToPrivate(
        bitmap: Bitmap,
        face: FaceMesh,
        segmentation: ColorMatchSegmentation,
        amount: Double,
        faceAmount: Double,
        maxWorkingBytes: Long,
        alphaFactor: FloatArray? = null,
        isCurrent: () -> Boolean,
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
            throw PortraitSkinLimit("MEMORY_BUDGET_EXCEEDED", "Detail scratch exceeds request budget")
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
                PortraitDetailsKernel.repairDarkCircle(
                    pixels,
                    w,
                    h,
                    skin,
                    protect,
                    xyz,
                    amount,
                    faceAmount,
                    detailFactor(w, h, alphaFactor),
                    isCurrent,
                )
            current()
            bitmap.setPixels(out, 0, w, 0, 0, w, h)
        } catch (e: OutOfMemoryError) {
            throw PortraitSkinLimit("MEMORY_BUDGET_EXCEEDED", "Detail allocation failed", e)
        }
    }
}
