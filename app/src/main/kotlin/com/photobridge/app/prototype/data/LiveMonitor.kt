package com.photobridge.app.prototype.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import com.photobridge.app.prototype.domain.CropRect
import kotlin.math.abs
import kotlin.math.roundToInt

internal val frameAspectPresets = mapOf(
    "16:9" to 16f / 9f,
    "19:10" to 19f / 10f,
    "4:3" to 4f / 3f,
    "1:1" to 1f,
)

enum class LiveMonitorMode { ZEBRA, FALSE_COLOR }

data class LiveMonitorSettings(
    val mode: LiveMonitorMode? = null,
    val zebraThreshold: Float = 0.95f,
    val aspectMask: Float? = null,
) {
    val active: Boolean get() = mode != null || aspectMask != null

    fun sanitized(): LiveMonitorSettings {
        val threshold = if (zebraThreshold.isFinite()) zebraThreshold.coerceIn(0.85f, 1f) else 0.95f
        val aspect = aspectMask?.takeIf { it.isFinite() }?.let { raw ->
            MONITOR_ASPECTS.minByOrNull { abs(it - raw) }
        }
        return copy(zebraThreshold = threshold, aspectMask = aspect)
    }

    companion object {
        val MONITOR_ASPECTS = frameAspectPresets.values.toList() + listOf(3f / 4f, 9f / 16f)
    }
}

data class LiveMonitorOutput(
    val overlay: Bitmap,
    val mode: LiveMonitorMode,
)

data class MonitorRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height
}

fun monitorAspectRect(area: MonitorRect, targetAspect: Float?): MonitorRect {
    if (area.width <= 0f || area.height <= 0f) return area
    if (targetAspect == null || !targetAspect.isFinite() || targetAspect <= 0f) return area
    val current = area.width / area.height
    return if (current > targetAspect) {
        val width = area.height * targetAspect
        MonitorRect(area.left + (area.width - width) / 2f, area.top, width, area.height)
    } else {
        val height = area.width / targetAspect
        MonitorRect(area.left, area.top + (area.height - height) / 2f, area.width, height)
    }
}

internal fun captureCropFromMask(width: Int, height: Int, aspect: Float): CropRect {
    require(width > 0 && height > 0 && aspect.isFinite() && aspect > 0f)
    val area = MonitorRect(0f, 0f, width.toFloat(), height.toFloat())
    val target = monitorAspectRect(area, aspect)
    return CropRect(target.left / area.width, target.top / area.height, target.width / area.width, target.height / area.height)
}

internal fun liveLuma(pixel: Int): Int {
    val r = (pixel shr 16) and 0xFF
    val g = (pixel shr 8) and 0xFF
    val b = pixel and 0xFF
    return (r * 54 + g * 183 + b * 19) shr 8
}

internal const val ZEBRA_STRIPE_COLOR = 0xCCFF3B30.toInt()
internal const val FALSE_COLOR_DARK = 0xFF2448FF.toInt()
internal const val FALSE_COLOR_SHADOW = 0xFF22C86A.toInt()
internal const val FALSE_COLOR_MID = 0xFFF2D22E.toInt()
internal const val FALSE_COLOR_HIGH = 0xFFFF9A24.toInt()
internal const val FALSE_COLOR_CLIP = 0xFFFF3224.toInt()

internal fun falseColorForLuma(luma: Int): Int = when {
    luma < 26 -> FALSE_COLOR_DARK
    luma < 128 -> FALSE_COLOR_SHADOW
    luma < 204 -> FALSE_COLOR_MID
    luma < 250 -> FALSE_COLOR_HIGH
    else -> FALSE_COLOR_CLIP
}

fun renderLiveMonitorPixels(
    pixels: IntArray,
    width: Int,
    height: Int,
    settings: LiveMonitorSettings,
): IntArray? {
    if (width <= 0 || height <= 0 || pixels.size < width * height) return null
    val clean = settings.sanitized()
    val mode = clean.mode ?: return null
    val out = IntArray(width * height)
    when (mode) {
        LiveMonitorMode.FALSE_COLOR -> {
            for (i in 0 until width * height) out[i] = falseColorForLuma(liveLuma(pixels[i]))
        }
        LiveMonitorMode.ZEBRA -> {
            val threshold = (clean.zebraThreshold * 255f).roundToInt().coerceIn(0, 255)
            var i = 0
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val px = pixels[i]
                    if (((x + y) and 7) < 4 && liveLuma(px) >= threshold) out[i] = ZEBRA_STRIPE_COLOR
                    i++
                }
            }
        }
    }
    return out
}

class LiveMonitorAnalyzer(private val maxSide: Int = 512) {
    private var scaled: Bitmap? = null
    private var scaledCanvas: Canvas? = null
    private var pixels = IntArray(0)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    @Synchronized
    fun analyze(source: Bitmap, settings: LiveMonitorSettings): LiveMonitorOutput? {
        val clean = settings.sanitized()
        val mode = clean.mode ?: return null
        val sourceWidth = source.width
        val sourceHeight = source.height
        if (sourceWidth <= 0 || sourceHeight <= 0) return null
        val target = maxSide.coerceAtLeast(64)
        val longest = maxOf(sourceWidth, sourceHeight)
        val ratio = if (longest > target) target.toFloat() / longest else 1f
        val width = maxOf(1, (sourceWidth * ratio).roundToInt())
        val height = maxOf(1, (sourceHeight * ratio).roundToInt())

        val sample: Bitmap = if (width == sourceWidth && height == sourceHeight) {
            source
        } else {
            val buffer = scaled?.takeIf { !it.isRecycled && it.width == width && it.height == height }
                ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                    scaled = it
                    scaledCanvas = Canvas(it)
                }
            scaledCanvas!!.drawBitmap(source, null, Rect(0, 0, width, height), paint)
            buffer
        }

        val count = width * height
        if (pixels.size != count) pixels = IntArray(count)
        sample.getPixels(pixels, 0, width, 0, 0, width, height)
        val overlayPixels = renderLiveMonitorPixels(pixels, width, height, clean) ?: return null
        val overlay = Bitmap.createBitmap(overlayPixels, width, height, Bitmap.Config.ARGB_8888)
        return LiveMonitorOutput(overlay, mode)
    }
}
