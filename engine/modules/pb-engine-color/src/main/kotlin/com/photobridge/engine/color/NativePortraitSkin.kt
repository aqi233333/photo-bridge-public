package com.photobridge.engine.color

import android.graphics.Bitmap
import android.os.Looper
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.model.FaceMesh
import com.photobridge.core.model.PipelineLimits
import com.photobridge.core.model.PortraitSkinParameters
import java.util.concurrent.CancellationException
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class PortraitSkinLimit(
    val code: String,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

object NativePortraitSkin {
    const val ALGORITHM = "photobridge-skin-guided-srgb8-mask-edge2048-base-centers-v1"

    init {
        System.loadLibrary("photobridge_color")
    }

    fun workingBytes(
        width: Int,
        height: Int,
    ): Long {
        require(width in 32..PipelineLimits.MAX_DIMENSION && height in 32..PipelineLimits.MAX_DIMENSION)
        val scale = minOf(1.0, 2048.0 / maxOf(width, height))
        val mw = maxOf(32, (width * scale).roundToInt())
        val mh = maxOf(32, (height * scale).roundToInt())
        return width.toLong() * height * 204 + mw.toLong() * mh * 64 + 2L * 1024 * 1024
    }

    fun workingBytes(
        width: Int,
        height: Int,
        face: FaceMesh,
        segmentation: ColorMatchSegmentation,
    ): Long {
        require(width in 32..PipelineLimits.MAX_DIMENSION && height in 32..PipelineLimits.MAX_DIMENSION)
        val scale = minOf(1.0, 2048.0 / maxOf(width, height))
        val mw = maxOf(32, (width * scale).roundToInt())
        val mh = maxOf(32, (height * scale).roundToInt())
        val xyz = face.copyCoordinates()
        var left = width.toFloat()
        var top = height.toFloat()
        var right = 0f
        var bottom = 0f
        for (i in oval) {
            left = min(left, xyz[i * 3] * width)
            right = max(right, xyz[i * 3] * width)
            top = min(top, xyz[i * 3 + 1] * height)
            bottom = max(bottom, xyz[i * 3 + 1] * height)
        }
        val faceWidth = max(8f, right - left)
        val classes = segmentation.copyClasses()
        for (y in 0 until segmentation.height) {
            for (x in 0 until segmentation.width) {
                val category = classes[y * segmentation.width + x].toInt()
                if (category == 2 || category == 3) {
                    left = min(left, x.toFloat() * width / segmentation.width)
                    right = max(right, (x + 1f) * width / segmentation.width)
                    top = min(top, y.toFloat() * height / segmentation.height)
                    bottom = max(bottom, (y + 1f) * height / segmentation.height)
                }
            }
        }
        val pad = faceWidth * .4f
        val x0 = floor(left - pad).toInt().coerceIn(0, width)
        val y0 = floor(top - pad).toInt().coerceIn(0, height)
        val x1 = ceil(right + pad).toInt().coerceIn(x0, width)
        val y1 = ceil(bottom + pad).toInt().coerceIn(y0, height)
        return width.toLong() * height * 12 +
            mw.toLong() * mh * 64 +
            2L * 1024 * 1024 +
            (x1 - x0).toLong() * (y1 - y0) * 192
    }

    fun applyToPrivate(
        bitmap: Bitmap,
        face: FaceMesh,
        segmentation: ColorMatchSegmentation,
        parameters: PortraitSkinParameters,
        maxWorkingBytes: Long,
        alphaFactor: FloatArray? = null,
        isCurrent: () -> Boolean,
    ) {
        check(Looper.myLooper() != Looper.getMainLooper())
        require(bitmap.isMutable && !bitmap.isRecycled && bitmap.config == Bitmap.Config.ARGB_8888 && bitmap.colorSpace?.isSrgb == true)
        require(
            bitmap.width in 32..PipelineLimits.MAX_DIMENSION &&
                bitmap.height in 32..PipelineLimits.MAX_DIMENSION &&
                bitmap.width.toLong() * bitmap.height <= PipelineLimits.MAX_PIXELS,
        )

        fun current() {
            if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
        }
        current()
        if (!parameters.active) return
        val bitmapBytes = bitmap.width.toLong() * bitmap.height * 12
        val scale = minOf(1.0, 2048.0 / maxOf(bitmap.width, bitmap.height))
        val maskBytes =
            maxOf(32, (bitmap.width * scale).roundToInt()).toLong() *
                maxOf(32, (bitmap.height * scale).roundToInt()) * 64 +
                2L * 1024 * 1024
        fun budget(bytes: Long) {
            if (bytes > maxWorkingBytes) {
                throw PortraitSkinLimit("MEMORY_BUDGET_EXCEEDED", "Skin scratch exceeds the request budget")
            }
        }
        budget(bitmapBytes + maskBytes)
        try {
            val mask = PortraitSkinMask(isCurrent).build(bitmap, face, segmentation)
            require(alphaFactor == null || alphaFactor.size == mask.width * mask.height) { "Local protect factor size mismatch" }
            val weights = if (alphaFactor == null) mask.weights else FloatArray(mask.weights.size) { mask.weights[it] * alphaFactor[it] }
            val xyz = face.copyCoordinates()
            val roi = bounds(xyz, mask, bitmap.width, bitmap.height)
            budget(bitmapBytes + maskBytes + roi[2].toLong() * roi[3] * 192)
            current()
            when (
                val result =
                    nativeSkin(
                        bitmap,
                        xyz,
                        weights,
                        mask.width,
                        mask.height,
                        parameters.toNative(),
                        roi,
                        maxWorkingBytes,
                        java.util.function.BooleanSupplier {
                            isCurrent() &&
                                !Thread.currentThread().isInterrupted
                        },
                    )
            ) {
                0 -> current()
                -2 -> throw CancellationException()
                -4 -> throw PortraitSkinLimit("MEMORY_BUDGET_EXCEEDED", "Native skin scratch exceeds the request budget")
                else -> error("Native skin processing failed ($result)")
            }
        } catch (e: OutOfMemoryError) {
            throw PortraitSkinLimit("MEMORY_BUDGET_EXCEEDED", "Skin allocation failed", e)
        }
    }

    fun render(
        source: Bitmap,
        face: FaceMesh,
        segmentation: ColorMatchSegmentation,
        parameters: PortraitSkinParameters,
        maxWorkingBytes: Long = 256L * 1024 * 1024,
        isCurrent: () -> Boolean = { true },
    ): Bitmap {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Skin processing must run on a worker" }
        require(!source.isRecycled && source.config == Bitmap.Config.ARGB_8888 && source.colorSpace?.isSrgb == true)
        require(
            source.width in 32..PipelineLimits.MAX_DIMENSION &&
                source.height in 32..PipelineLimits.MAX_DIMENSION &&
                source.width.toLong() * source.height <= PipelineLimits.MAX_PIXELS &&
                maxWorkingBytes > 0,
        )

        fun current() {
            if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
        }
        val bitmapBytes = source.width.toLong() * source.height * 12

        fun budget(bytes: Long) {
            if (bytes >
                maxWorkingBytes
            ) {
                throw PortraitSkinLimit("MEMORY_BUDGET_EXCEEDED", "Skin processing exceeds the requested budget")
            }
        }
        var working: Bitmap? = null
        try {
            current()
            budget(bitmapBytes)
            if (!parameters.active) {
                val snapshot = checkNotNull(source.copy(Bitmap.Config.ARGB_8888, false))
                try {
                    current()
                    return snapshot
                } catch (t: Throwable) {
                    snapshot.recycle()
                    throw t
                }
            }
            val scale = minOf(1.0, 2048.0 / maxOf(source.width, source.height))
            val mw = maxOf(32, (source.width * scale).roundToInt())
            val mh = maxOf(32, (source.height * scale).roundToInt())
            val maskBytes = mw.toLong() * mh * 64 + 2L * 1024 * 1024
            budget(bitmapBytes + maskBytes)
            val mask = PortraitSkinMask(isCurrent).build(source, face, segmentation)
            val xyz = face.copyCoordinates()
            val bounds = bounds(xyz, mask, source.width, source.height)
            budget(bitmapBytes + maskBytes + bounds[2].toLong() * bounds[3] * 192)
            current()
            working = checkNotNull(source.copy(Bitmap.Config.ARGB_8888, true))
            val result =
                nativeSkin(
                    working,
                    xyz,
                    mask.weights,
                    mask.width,
                    mask.height,
                    parameters.toNative(),
                    bounds,
                    maxWorkingBytes,
                    java.util.function.BooleanSupplier {
                        isCurrent() &&
                            !Thread.currentThread().isInterrupted
                    },
                )
            when (result) {
                -2 -> throw CancellationException()
                -4 -> throw PortraitSkinLimit("MEMORY_BUDGET_EXCEEDED", "Native skin buffers exceed the requested budget")
                else -> check(result == 0) { "Native skin processing failed ($result)" }
            }
            current()
            val snapshot = checkNotNull(working.copy(Bitmap.Config.ARGB_8888, false))
            try {
                current()
                return snapshot
            } catch (t: Throwable) {
                snapshot.recycle()
                throw t
            }
        } catch (
            e: OutOfMemoryError,
        ) {
            throw PortraitSkinLimit("MEMORY_BUDGET_EXCEEDED", "Skin allocation failed", e)
        } finally {
            working?.recycle()
        }
    }

    private val oval =
        intArrayOf(
            10,
            338,
            297,
            332,
            284,
            251,
            389,
            356,
            454,
            323,
            361,
            288,
            397,
            365,
            379,
            378,
            400,
            377,
            152,
            148,
            176,
            149,
            150,
            136,
            172,
            58,
            132,
            93,
            234,
            127,
            162,
            21,
            54,
            103,
            67,
            109,
        )

    private fun bounds(
        xyz: FloatArray,
        mask: PortraitSkinMask.Mask,
        w: Int,
        h: Int,
    ): IntArray {
        var left = w.toFloat()
        var top = h.toFloat()
        var right = 0f
        var bottom = 0f
        for (i in oval) {
            left = min(left, xyz[i * 3] * w)
            right = max(right, xyz[i * 3] * w)
            top = min(top, xyz[i * 3 + 1] * h)
            bottom = max(bottom, xyz[i * 3 + 1] * h)
        }
        val faceWidth = max(8f, right - left)
        for (y in 0 until mask.height) {
            for (x in 0 until mask.width) {
                if (mask.weights[y * mask.width + x] > .001f) {
                    left = min(left, x.toFloat() * w / mask.width)
                    right = max(right, (x + 1f) * w / mask.width)
                    top = min(top, y.toFloat() * h / mask.height)
                    bottom = max(bottom, (y + 1f) * h / mask.height)
                }
            }
        }
        val pad = faceWidth * .4f
        val x0 = floor(left - pad).toInt().coerceIn(0, w)
        val y0 = floor(top - pad).toInt().coerceIn(0, h)
        val x1 = ceil(right + pad).toInt().coerceIn(x0, w)
        val y1 = ceil(bottom + pad).toInt().coerceIn(y0, h)
        return intArrayOf(x0, y0, x1 - x0, y1 - y0)
    }

    fun skinProtection(
        xyz: FloatArray,
        width: Int,
        height: Int,
    ): FloatArray {
        require(
            xyz.size == 478 * 3 &&
                width in 1..PipelineLimits.MAX_DIMENSION &&
                height in 1..PipelineLimits.MAX_DIMENSION &&
                width.toLong() * height <= PipelineLimits.MAX_PIXELS,
        )
        return checkNotNull(nativeSkinProtection(xyz, width, height)) { "Native skin protection failed" }
    }

    @JvmStatic private external fun nativeSkin(
        bitmap: Bitmap,
        xyz: FloatArray,
        mask: FloatArray,
        mw: Int,
        mh: Int,
        parameters: DoubleArray,
        bounds: IntArray,
        budget: Long,
        current: java.util.function.BooleanSupplier,
    ): Int

    @JvmStatic private external fun nativeSkinProtection(
        xyz: FloatArray,
        width: Int,
        height: Int,
    ): FloatArray?
}
