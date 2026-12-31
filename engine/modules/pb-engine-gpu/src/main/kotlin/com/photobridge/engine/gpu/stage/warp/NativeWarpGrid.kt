package com.photobridge.engine.gpu.stage.warp

import com.photobridge.core.model.DisplacementGrid
import com.photobridge.core.model.GeometryFrame
import com.photobridge.core.model.GeometryIdentity
import com.photobridge.core.model.PipelineLimits
import com.photobridge.engine.color.PortraitWarpGrid
import com.photobridge.engine.color.WarpControl
import com.photobridge.engine.gpu.nativebridge.NativeGpu
import java.util.concurrent.CancellationException
import kotlin.math.abs

internal object NativeWarpGrid {
    fun build(
        from: GeometryFrame,
        to: GeometryFrame,
        identity: GeometryIdentity,
        centerX: Double,
        centerY: Double,
        width: Double,
        height: Double,
        controls: List<WarpControl>,
        isCurrent: () -> Boolean,
    ): DisplacementGrid {
        fun current(): Boolean = isCurrent() && !Thread.currentThread().isInterrupted
        if (!current()) throw CancellationException()
        val maxSide = PipelineLimits.MAX_DIMENSION.toDouble()
        require(identity.algorithm == PortraitWarpGrid.VERSION && from.width == to.width && from.height == to.height)
        require(abs(centerX) <= maxSide && abs(centerY) <= maxSide)
        require(width in 1.0..maxSide && height in 1.0..maxSide && height / width in .1..10.0)
        require(controls.size <= PortraitWarpGrid.MAX_CONTROLS)
        val anchors = DoubleArray(controls.size * 4)
        controls.forEachIndexed { i, control ->
            require(abs(control.x - centerX) <= width * .5 && abs(control.y - centerY) <= height * .5)
            anchors[i * 4] = control.x
            anchors[i * 4 + 1] = control.y
            anchors[i * 4 + 2] = control.dx
            anchors[i * 4 + 3] = control.dy
        }
        val packet = NativeGpu.buildWarpGrid(centerX, centerY, width, height, anchors, ::current)
        check(packet.size >= 6) { "Native warp grid header is incomplete" }
        val columns = packet[4].toInt()
        val rows = packet[5].toInt()
        check(columns in 12..128 && rows in 12..160 &&
            packet[4] == columns.toDouble() && packet[5] == rows.toDouble() &&
            packet.size == 6 + columns * rows * 2) { "Native warp grid payload has invalid dimensions" }
        val grid = DisplacementGrid(from, to, identity, packet[0], packet[1], packet[2], packet[3],
            columns, rows, packet.copyOfRange(6, packet.size))
        if (!current()) throw CancellationException()
        return grid
    }
}
