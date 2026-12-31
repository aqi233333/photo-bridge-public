package com.photobridge.app.prototype.ui

import androidx.compose.ui.geometry.Offset
import com.photobridge.core.model.ViewportSpec

internal fun baseToViewport(
    viewport: ViewportSpec,
    x: Float,
    y: Float,
): Offset {
    val rotatedX: Float
    val rotatedY: Float
    when (viewport.turns and 3) {
        0 -> {
            rotatedX = x
            rotatedY = y
        }
        1 -> {
            rotatedX = 1f - y
            rotatedY = x
        }
        2 -> {
            rotatedX = 1f - x
            rotatedY = 1f - y
        }
        else -> {
            rotatedX = y
            rotatedY = 1f - x
        }
    }
    val flippedX = if (viewport.flipH) 1f - rotatedX else rotatedX
    val flippedY = if (viewport.flipV) 1f - rotatedY else rotatedY
    val left = viewport.left.toFloat()
    val top = viewport.top.toFloat()
    return Offset(
        (flippedX - left) / (viewport.right.toFloat() - left),
        (flippedY - top) / (viewport.bottom.toFloat() - top),
    )
}

internal fun viewportToBase(
    viewport: ViewportSpec,
    x: Float,
    y: Float,
): Offset {
    val left = viewport.left.toFloat()
    val top = viewport.top.toFloat()
    var rotatedX = left + x * (viewport.right.toFloat() - left)
    var rotatedY = top + y * (viewport.bottom.toFloat() - top)
    if (viewport.flipH) rotatedX = 1f - rotatedX
    if (viewport.flipV) rotatedY = 1f - rotatedY
    return when (viewport.turns and 3) {
        0 -> Offset(rotatedX, rotatedY)
        1 -> Offset(rotatedY, 1f - rotatedX)
        2 -> Offset(1f - rotatedX, 1f - rotatedY)
        else -> Offset(1f - rotatedY, rotatedX)
    }
}
