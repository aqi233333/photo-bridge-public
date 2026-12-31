package com.photobridge.engine.color

import com.photobridge.core.model.DisplacementGrid
import com.photobridge.core.model.FaceMesh
import com.photobridge.core.model.GeometryFrame
import com.photobridge.core.model.GeometryIdentity
import com.photobridge.core.model.GeometrySpace
import com.photobridge.core.model.PortraitShapeCodec
import com.photobridge.core.model.PortraitShapeParameters
import java.util.concurrent.CancellationException
import kotlin.math.max

object PortraitSmallFace {
    const val VERSION = PortraitShapeCodec.ALGORITHM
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
    private val moving =
        (
            oval.toList() +
                listOf(
                    152,
                    149,
                    378,
                    172,
                    136,
                    150,
                    149,
                    176,
                    148,
                    397,
                    365,
                    379,
                    378,
                    400,
                    377,
                    105,
                    334,
                    107,
                    336,
                    50,
                    280,
                    205,
                    425,
                )
        ).distinct()
    private val protected = intArrayOf(33, 133, 362, 263, 1, 4, 61, 291, 13, 14)

    @JvmStatic fun build(
        base: GeometryFrame,
        identity: GeometryIdentity,
        face: FaceMesh,
        parameters: PortraitShapeParameters,
        isCurrent: () -> Boolean = { true },
    ): DisplacementGrid = buildWithSampler(base, identity, face, parameters, isCurrent, PortraitWarpGrid::build)

    fun buildWithSampler(
        base: GeometryFrame,
        identity: GeometryIdentity,
        face: FaceMesh,
        parameters: PortraitShapeParameters,
        isCurrent: () -> Boolean,
        sampler: WarpGridSampler,
    ): DisplacementGrid {
        fun current() {
            if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
        }
        current()
        require(parameters.faceWidth == 0.0) { "Legacy small-face producer cannot consume face-width controls" }
        require(base.space == GeometrySpace.BASE && identity.algorithm == PortraitWarpGrid.VERSION)
        val xyz = face.copyCoordinates()

        fun x(n: Int) = xyz[n * 3].toDouble() * base.width

        fun y(n: Int) = xyz[n * 3 + 1].toDouble() * base.height
        val centerX = oval.sumOf(::x) / oval.size
        val centerY = oval.sumOf(::y) / oval.size
        val amount = if (parameters.smallFace > .003) parameters.smallFace else 0.0
        val controls =
            moving.map { n ->
                current()
                WarpControl(x(n), y(n), -(x(n) - centerX) * .028 * amount, -(y(n) - centerY) * .028 * amount)
            } +
                protected.map { n ->
                    current()
                    WarpControl(x(n), y(n), 0.0, 0.0)
                }
        val minX = controls.minOf { it.x }
        val maxX = controls.maxOf { it.x }
        val minY = controls.minOf { it.y }
        val maxY = controls.maxOf { it.y }
        require(maxX - minX >= 1 && maxY - minY >= 1)
        val width = max(8.0, maxX - minX)
        val height = maxY - minY
        val result =
            sampler(
                base,
                base.copy(space = GeometrySpace.EDIT),
                identity,
                (minX + maxX) * .5,
                (minY + maxY) * .5,
                width,
                height,
                controls,
                isCurrent,
            )
        current()
        return result
    }
}
