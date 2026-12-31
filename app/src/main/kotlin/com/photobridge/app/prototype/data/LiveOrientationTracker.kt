package com.photobridge.app.prototype.data

import kotlin.math.abs
import kotlin.math.hypot

class LiveOrientationTracker {
    private var smoothX = 0f
    private var smoothY = 0f
    private var smoothZ = 0f
    private var hasSample = false
    private var portrait = false
    private var rotation = 0

    val currentRotation: Int get() = rotation

    fun update(rawX: Float, rawY: Float, rawZ: Float, displayRotation: Int): Int {
        if (!hasSample) {
            smoothX = rawX
            smoothY = rawY
            smoothZ = rawZ
            hasSample = true
        } else {
            smoothX += (rawX - smoothX) * SMOOTHING
            smoothY += (rawY - smoothY) * SMOOTHING
            smoothZ += (rawZ - smoothZ) * SMOOTHING
        }
        val norm = kotlin.math.sqrt(smoothX * smoothX + smoothY * smoothY + smoothZ * smoothZ)
        if (norm < MIN_GRAVITY) return rotation
        if (abs(smoothZ) / norm > FLAT_Z_RATIO) return rotation

        val (gx, gy) = displayGravity(smoothX, smoothY, displayRotation)
        val horizontal = hypot(gx, gy)
        if (horizontal < MIN_GRAVITY) return rotation
        val tilt = abs(gx) / horizontal
        when {
            !portrait && tilt >= PORTRAIT_ENTER_TILT -> portrait = true
            portrait && tilt <= PORTRAIT_EXIT_TILT -> portrait = false
        }
        rotation = if (!portrait) 0 else if (gx >= 0f) -90 else 90
        return rotation
    }

    private fun displayGravity(x: Float, y: Float, displayRotation: Int): Pair<Float, Float> = when (displayRotation) {
        1 -> y to -x
        2 -> -x to -y
        3 -> -y to x
        else -> x to y
    }

    private companion object {
        const val SMOOTHING = 0.25f
        const val MIN_GRAVITY = 1.5f
        const val FLAT_Z_RATIO = 0.82f
        const val PORTRAIT_ENTER_TILT = 0.78f
        const val PORTRAIT_EXIT_TILT = 0.56f
    }
}
