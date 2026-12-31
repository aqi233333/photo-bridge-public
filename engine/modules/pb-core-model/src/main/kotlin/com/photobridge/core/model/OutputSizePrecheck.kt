package com.photobridge.core.model

import kotlin.math.min
import kotlin.math.roundToInt

data class OutputSizeEstimate(
    val contentWidth: Int,
    val contentHeight: Int,
    val width: Int,
    val height: Int,
    val scaled: Boolean,
    val presentationApplied: Boolean,
    val unsupportedReason: String? = null,
) {
    val pixels: Long get() = width.toLong() * height
    val usable: Boolean get() = unsupportedReason == null && width > 0 && height > 0

    fun describe(): String =
        if (!usable) {
            (unsupportedReason ?: "尺寸无法预检")
        } else {
            "$width × $height 像素" + (if (scaled) " · 已按长边缩放" else " · 不放大")
        }
}

object OutputSizePrecheck {
    const val MAX_OUTPUT_PIXELS: Long = PipelineLimits.MAX_PIXELS
    const val MAX_SIDE: Int = PipelineLimits.MAX_DIMENSION

    fun estimate(
        document: RecipeDocument,
        baseWidth: Int,
        baseHeight: Int,
        spec: ExportSpec,
        cropOverride: ViewportSpec? = null,
    ): OutputSizeEstimate {
        if (baseWidth <= 0 || baseHeight <= 0) return blocked("尚未获得源尺寸，无法预检最终输出")
        if (document.immutable) return blocked("当前配方由宿主标记为不可变，不能预检导出")
        if (!document.schemaSupported) return blocked("当前配方来自更新版本的 schema，不能预检导出")
        val viewport =
            when {
                cropOverride != null -> cropOverride
                else -> runCatching { ViewportCodec.read(document) }.getOrElse { return blocked("裁剪参数无法解析，需先修复配方") }
            }
        val crop = runCatching { viewport.pixelCrop(baseWidth, baseHeight) }.getOrElse { return blocked("裁剪范围无效，需重新裁剪") }
        val maxSide = spec.maxSide
        val longEdge = maxOf(crop.width, crop.height)
        val scale = if (maxSide == 0) 1.0 else min(1.0, maxSide.toDouble() / longEdge)
        val w = maxOf(1, (crop.width * scale).roundToInt())
        val h = maxOf(1, (crop.height * scale).roundToInt())
        if (w !in 1..MAX_SIDE || h !in 1..MAX_SIDE) return blocked("最终画布超出可编码范围，请降低尺寸")
        val pixels = w.toLong() * h
        if (pixels > MAX_OUTPUT_PIXELS) return blocked("最终 $w×$h 超出固定输出像素上限，不会自动缩小，请改用较小尺寸")
        return OutputSizeEstimate(w, h, w, h, scaled = scale < 1.0, presentationApplied = false)
    }

    private fun blocked(reason: String) =
        OutputSizeEstimate(0, 0, 0, 0, scaled = false, presentationApplied = false, unsupportedReason = reason)
}
