package com.photobridge.app.prototype.data

import com.photobridge.app.prototype.domain.FrameSettings
import com.photobridge.app.prototype.domain.FrameTemplate
import kotlin.math.roundToInt

internal data class FrameLayout(
    val width: Int,
    val height: Int,
    val unit: Float,
    val photoWidth: Int,
    val photoHeight: Int,
    val left: Float,
    val top: Float,
    val footer: Float,
) {
    fun outputSize(maxSide: Int): Pair<Int, Int> {
        if (maxSide <= 0 || maxOf(width, height) <= maxSide) return width to height
        val scale = maxSide.toDouble() / maxOf(width, height)
        return (width * scale).roundToInt().coerceAtLeast(1) to
            (height * scale).roundToInt().coerceAtLeast(1)
    }

    companion object {
        fun calculate(width: Int, height: Int, template: FrameTemplate?, settings: FrameSettings?): FrameLayout {
            val referenceEdge = when {
                template != FrameTemplate.BLUR -> 400f
                width >= height -> 500.1f
                else -> 450.1f
            }
            val unit = maxOf(width, height) / referenceEdge
            val border = (settings?.border ?: 0) * unit
            val footer = (settings?.footer ?: 0) * unit
            val canvasWidth = width + border.toInt()
            val canvasHeight = height + (border + footer).toInt()
            val left = (canvasWidth - width) * 0.5f
            val top = border / if (template == FrameTemplate.WATERMARK_BLUR) 2f else 4f
            return FrameLayout(canvasWidth, canvasHeight, unit, width, height, left, top, footer)
        }
    }
}
