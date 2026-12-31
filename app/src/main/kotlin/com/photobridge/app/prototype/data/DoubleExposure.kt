package com.photobridge.app.prototype.data

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import com.photobridge.stitch.ExposureBlend
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class SourceCrop(val x: Int, val y: Int, val width: Int, val height: Int)

internal fun applyDoubleExposureBlend(
    base: IntArray,
    overlay: IntArray,
    count: Int,
    blend: ExposureBlend,
    opacity: Float = 1f,
) {
    val mixAmount = if (opacity.isFinite()) opacity.coerceIn(0f, 1f) else 1f
    for (i in 0 until count) {
        val a = base[i]
        val b = overlay[i]
        val baseR = (a ushr 16) and 0xFF
        val baseG = (a ushr 8) and 0xFF
        val baseB = a and 0xFF
        val overR = (b ushr 16) and 0xFF
        val overG = (b ushr 8) and 0xFF
        val overB = b and 0xFF
        val r = blendChannel(baseR, overR, blend, mixAmount)
        val g = blendChannel(baseG, overG, blend, mixAmount)
        val bl = blendChannel(baseB, overB, blend, mixAmount)
        base[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
    }
}

private fun blendChannel(base: Int, overlay: Int, blend: ExposureBlend, opacity: Float): Int {
    val blended = when (blend) {
        ExposureBlend.AVERAGE -> (base + overlay + 1) / 2
        ExposureBlend.LIGHTEN -> max(base, overlay)
        ExposureBlend.SCREEN -> 255 - ((255 - base) * (255 - overlay) + 127) / 255
        ExposureBlend.WEIGHTED_65_35 -> (65 * base + 35 * overlay + 50) / 100
        ExposureBlend.MULTIPLY -> (base * overlay + 127) / 255
    }
    if (opacity >= 1f) return blended
    return (base + (blended - base) * opacity).roundToInt().coerceIn(0, 255)
}

internal fun centerCoverCrop(srcWidth: Int, srcHeight: Int, dstWidth: Int, dstHeight: Int): SourceCrop {
    require(srcWidth > 0 && srcHeight > 0 && dstWidth > 0 && dstHeight > 0)
    val scale = max(dstWidth.toDouble() / srcWidth, dstHeight.toDouble() / srcHeight)
    val width = (dstWidth / scale).roundToInt().coerceIn(1, srcWidth)
    val height = (dstHeight / scale).roundToInt().coerceIn(1, srcHeight)
    return SourceCrop((srcWidth - width) / 2, (srcHeight - height) / 2, width, height)
}

internal fun preferRotatedExposureGhost(ghostAspect: Float, liveAspect: Float): Boolean {
    if (!ghostAspect.isFinite() || !liveAspect.isFinite()) return false
    if (ghostAspect <= 0f || liveAspect <= 0f) return false
    return abs(1f / ghostAspect - liveAspect) < abs(ghostAspect - liveAspect)
}

internal fun doubleExposureAwaitPrompt(frameIndex: Int, hasGhost: Boolean): String = when (frameIndex) {
    0 -> "请拍第 1 张：按快门拍摄主图"
    1 -> if (hasGhost) {
        "已收到第 1 张并作为取景水印叠在画面上，请重新构图后按快门拍第 2 张"
    } else {
        "已收到第 1 张，请构图后按快门拍第 2 张"
    }
    else -> error("双重曝光只拍 ${MultiframeMode.DOUBLE_EXPOSURE.maxFrames} 张")
}

internal fun doubleExposureMaxPixels(context: Context): Long {
    val runtime = Runtime.getRuntime()
    val heapAvailable = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
    val memory = ActivityManager.MemoryInfo()
    context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
    val nativeAvailable = (memory.availMem - memory.threshold).coerceAtLeast(0L)
    return minOf(heapAvailable / 8, nativeAvailable / 16, 16_000_000L).coerceAtLeast(1_000_000L)
}

private data class OrientedSize(val width: Int, val height: Int)

private fun probeOrientedSize(file: File): OrientedSize {
    var size: OrientedSize? = null
    val probe = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
        size = OrientedSize(info.size.width, info.size.height)
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetSize(1, 1)
    }
    probe.recycle()
    return requireNotNull(size?.takeIf { it.width > 0 && it.height > 0 }) { "无法读取图片尺寸" }
}

private fun decodeExposureBitmap(file: File, width: Int, height: Int, mutable: Boolean): Bitmap {
    fun decode(needMutable: Boolean): Bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, _, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        decoder.isMutableRequired = needMutable
        decoder.setTargetSize(width, height)
    }
    if (!mutable) return decode(false)
    return try {
        val bitmap = decode(true)
        if (bitmap.isMutable) {
            bitmap
        } else {
            val copy = bitmap.copy(Bitmap.Config.ARGB_8888, true)
            bitmap.recycle()
            copy ?: error("无法解码图片")
        }
    } catch (_: Exception) {
        val immutable = decode(false)
        val copy = immutable.copy(Bitmap.Config.ARGB_8888, true)
        immutable.recycle()
        copy ?: error("无法解码图片")
    }
}

private fun overlayExposureBitmap(file: File, outW: Int, outH: Int, budget: Long): Bitmap {
    val size = probeOrientedSize(file)
    val cover = max(outW.toDouble() / size.width, outH.toDouble() / size.height)
    var targetW = (size.width * cover).roundToInt().coerceAtLeast(1)
    var targetH = (size.height * cover).roundToInt().coerceAtLeast(1)
    val cap = budget + budget / 2
    val targetPixels = targetW.toLong() * targetH
    if (targetPixels > cap) {
        val down = sqrt(cap.toDouble() / targetPixels)
        targetW = (targetW * down).roundToInt().coerceAtLeast(1)
        targetH = (targetH * down).roundToInt().coerceAtLeast(1)
    }
    val decoded = decodeExposureBitmap(file, targetW, targetH, mutable = false)
    if (decoded.width == outW && decoded.height == outH) return decoded
    try {
        val crop = centerCoverCrop(decoded.width, decoded.height, outW, outH)
        val aligned = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        Canvas(aligned).drawBitmap(
            decoded,
            Rect(crop.x, crop.y, crop.x + crop.width, crop.y + crop.height),
            Rect(0, 0, outW, outH),
            Paint(Paint.FILTER_BITMAP_FLAG),
        )
        return aligned
    } finally {
        decoded.recycle()
    }
}

private suspend fun blendExposureBitmaps(
    base: Bitmap,
    overlay: Bitmap,
    blend: ExposureBlend,
    opacity: Float,
) {
    val width = base.width
    val height = base.height
    check(overlay.width == width && overlay.height == height) { "叠加图尺寸不一致" }
    val rows = min(height, 64)
    val basePixels = IntArray(width * rows)
    val overlayPixels = IntArray(width * rows)
    val task = currentCoroutineContext()
    var y = 0
    while (y < height) {
        task.ensureActive()
        val count = min(rows, height - y)
        base.getPixels(basePixels, 0, width, 0, y, width, count)
        overlay.getPixels(overlayPixels, 0, width, 0, y, width, count)
        applyDoubleExposureBlend(basePixels, overlayPixels, width * count, blend, opacity)
        base.setPixels(basePixels, 0, width, 0, y, width, count)
        y += count
    }
}

internal suspend fun composeDoubleExposure(
    context: Context,
    first: File,
    second: File,
    blend: ExposureBlend,
    output: File,
    opacity: Float = 1f,
) = withContext(Dispatchers.IO) {
    val budget = doubleExposureMaxPixels(context)
    val baseSize = probeOrientedSize(first)
    val basePixels = baseSize.width.toLong() * baseSize.height
    val scale = if (basePixels <= budget) 1.0 else sqrt(budget.toDouble() / basePixels)
    val outW = (baseSize.width * scale).roundToInt().coerceAtLeast(1)
    val outH = (baseSize.height * scale).roundToInt().coerceAtLeast(1)
    val baseBitmap = decodeExposureBitmap(first, outW, outH, mutable = true)
    try {
        currentCoroutineContext().ensureActive()
        val overlayBitmap = overlayExposureBitmap(second, outW, outH, budget)
        try {
            blendExposureBitmaps(baseBitmap, overlayBitmap, blend, opacity)
        } finally {
            if (overlayBitmap !== baseBitmap) overlayBitmap.recycle()
        }
        currentCoroutineContext().ensureActive()
        FileOutputStream(output).use { stream ->
            check(baseBitmap.compress(Bitmap.CompressFormat.JPEG, 97, stream)) { "无法写入双重曝光成片" }
        }
    } finally {
        baseBitmap.recycle()
    }
}

internal suspend fun composeAndPublishDoubleExposure(
    context: Context,
    projectName: String,
    first: File,
    second: File,
    blend: ExposureBlend,
): String = withContext(Dispatchers.IO) {
    val temp = File.createTempFile("double-exposure-", ".jpg", context.cacheDir)
    try {
        composeDoubleExposure(context, first, second, blend, temp)
        currentCoroutineContext().ensureActive()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val name = "双重曝光_$stamp.jpg"
        check(PhotoLibrary.publishExport(context, projectName, temp, name, "image/jpeg")) {
            "无法写入项目「$projectName」的成片目录"
        }
        name
    } finally {
        temp.delete()
    }
}

internal fun decodeDoubleExposurePreview(file: File, maxLongEdge: Int = 1280): Bitmap {
    val size = probeOrientedSize(file)
    val longEdge = max(size.width, size.height)
    val scale = if (longEdge <= maxLongEdge) 1.0 else maxLongEdge.toDouble() / longEdge
    val width = (size.width * scale).roundToInt().coerceAtLeast(1)
    val height = (size.height * scale).roundToInt().coerceAtLeast(1)
    return decodeExposureBitmap(file, width, height, mutable = false)
}

internal fun orientExposurePreview(bitmap: Bitmap, targetAspect: Float): Bitmap {
    val aspect = bitmap.width.toFloat() / bitmap.height
    if (!preferRotatedExposureGhost(aspect, targetAspect)) return bitmap
    val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(90f) }, true)
    if (rotated !== bitmap) bitmap.recycle()
    return rotated
}
