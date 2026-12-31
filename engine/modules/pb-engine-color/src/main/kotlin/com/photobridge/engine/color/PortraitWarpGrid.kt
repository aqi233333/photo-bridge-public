package com.photobridge.engine.color

import com.photobridge.core.model.DisplacementGrid
import com.photobridge.core.model.GeometryFrame
import com.photobridge.core.model.GeometryIdentity
import com.photobridge.core.model.PipelineLimits
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

typealias WarpGridSampler = (
    GeometryFrame, GeometryFrame, GeometryIdentity, Double, Double, Double, Double,
    List<WarpControl>, () -> Boolean,
) -> DisplacementGrid

data class WarpControl(
    val x: Double,
    val y: Double,
    val dx: Double,
    val dy: Double,
) {
    init {
        require(listOf(x, y, dx, dy).all { it.isFinite() && abs(it) <= 131072.0 })
    }
}

object PortraitWarpGrid {
    const val VERSION = "photobridge-local-idw-boundary-pixels-v1"
    const val MAX_CONTROLS = 512

    @JvmStatic fun build(
        from: GeometryFrame,
        to: GeometryFrame,
        identity: GeometryIdentity,
        centerX: Double,
        centerY: Double,
        faceWidth: Double,
        faceHeight: Double,
        controls: List<WarpControl>,
        isCurrent: () -> Boolean = { true },
    ): DisplacementGrid {
        fun current() {
            if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
        }
        current()
        require(identity.algorithm == VERSION) { "Warp producer requires its fixed algorithm identity" }
        require(from.width == to.width && from.height == to.height)
        require(listOf(centerX, centerY).all { it.isFinite() && abs(it) <= PipelineLimits.MAX_DIMENSION.toDouble() })
        require(faceWidth.isFinite() && faceWidth in 1.0..PipelineLimits.MAX_DIMENSION.toDouble())
        require(faceHeight.isFinite() && faceHeight in 1.0..PipelineLimits.MAX_DIMENSION.toDouble() && faceHeight / faceWidth in .1..10.0)
        require(controls.size <= MAX_CONTROLS)
        val anchors = controls.toList()
        require(anchors.size <= MAX_CONTROLS)
        val radius = faceWidth * .8
        val left = centerX - faceWidth * .5 - radius
        val top = centerY - faceHeight * .5 - radius
        val width = faceWidth + 2 * radius
        val height = faceHeight + 2 * radius
        for (a in anchors) {
            current()
            require(abs(a.x - centerX) <= faceWidth * .5 && abs(a.y - centerY) <= faceHeight * .5)
        }
        val columns = (ceil(width / (faceWidth / 24.0)).toInt() + 1).coerceIn(12, 128)
        val rows = (ceil(height / (faceWidth / 24.0)).toInt() + 1).coerceIn(12, 160)
        val cellX = width / (columns - 1)
        val cellY = height / (rows - 1)
        val values = DoubleArray(columns * rows * 2)
        val soften = faceWidth * faceWidth * .0004
        val limit = faceWidth * .08
        for (y in 1 until rows - 1) {
            current()
            for (x in 1 until columns - 1) {
                val px = left + x * cellX
                val py = top + y * cellY
                var sw = 0.0
                var sx = 0.0
                var sy = 0.0
                var envelope = 0.0
                for (a in anchors) {
                    current()
                    val ax = px - a.x
                    val ay = py - a.y
                    val d2 = ax * ax + ay * ay
                    val t = (hypot(ax, ay) / radius).coerceIn(0.0, 1.0)
                    val fall = 1 - t * t * (3 - 2 * t)
                    val weight = fall * fall / (d2 + soften)
                    sw += weight
                    sx += a.dx * weight
                    sy += a.dy * weight
                    envelope = max(envelope, fall)
                }
                if (sw > 0) {
                    val ox = sx / sw * envelope
                    val oy = sy / sw * envelope
                    val length = hypot(ox, oy)
                    val scale = if (length > limit) limit / length else 1.0
                    val i = (y * columns + x) * 2
                    values[i] = ox * scale
                    values[i + 1] = oy * scale
                }
            }
        }
        var slope = 0.0
        for (y in 0 until rows - 1) {
            current()
            for (x in 0 until columns - 1) {
                for (c in 0..1) {
                    val i = (y * columns + x) * 2 + c
                    val below = i + columns * 2
                    val dx = max(abs(values[i + 2] - values[i]), abs(values[below + 2] - values[below])) / cellX
                    val dy = max(abs(values[below] - values[i]), abs(values[below + 2] - values[i + 2])) / cellY
                    slope = max(slope, dx + dy)
                }
            }
        }
        val scale = min(1.0, DisplacementGrid.MAX_SLOPE * (1 - 1e-12) / max(slope, 1e-300))
        if (scale < 1) for (i in values.indices) values[i] *= scale
        current()
        val result = DisplacementGrid(from, to, identity, left, top, width, height, columns, rows, values)
        current()
        return result
    }
}
