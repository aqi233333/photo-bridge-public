package com.photobridge.engine.color

import com.photobridge.core.model.DisplacementGrid
import com.photobridge.core.model.FaceMesh
import com.photobridge.core.model.GeometryFrame
import com.photobridge.core.model.GeometryIdentity
import com.photobridge.core.model.GeometrySpace
import com.photobridge.core.model.PortraitShapeCodec
import com.photobridge.core.model.PortraitShapeParameters
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.max

object PortraitFaceShapeV12 {
    const val VERSION = PortraitShapeCodec.JAWLINE_ALGORITHM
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
    private val temple = intArrayOf(127, 356, 234, 454)
    private val cheek = intArrayOf(50, 280, 205, 425)
    private val jawL = intArrayOf(172, 136, 150, 149, 176, 148)
    private val jawR = intArrayOf(397, 365, 379, 378, 400, 377)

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
        require(base.space == GeometrySpace.BASE && identity.algorithm == PortraitWarpGrid.VERSION)
        val xyz = face.copyCoordinates()

        fun x(n: Int) = xyz[n * 3].toDouble() * base.width

        fun y(n: Int) = xyz[n * 3 + 1].toDouble() * base.height
        val centerX = oval.sumOf(::x) / oval.size
        val centerY = oval.sumOf(::y) / oval.size
        val faceH = abs(y(10) - y(152))
        val amount = if (parameters.active) parameters.smallFace else 0.0
        val widthAmount = if (parameters.active) parameters.faceWidth else 0.0
        val templeAmount = if (parameters.active) parameters.temple else 0.0
        val cheekAmount = if (parameters.active) parameters.cheek else 0.0
        val jawAmount = if (parameters.active) parameters.jaw else 0.0
        val shortAmount = if (parameters.active) parameters.shortFace else 0.0
        val vFaceAmount = if (parameters.active) parameters.vFace else 0.0
        val chinAmount = if (parameters.active) parameters.chinLength else 0.0
        val tuckAmount = if (parameters.active) parameters.chinTuck else 0.0
        val pointAmount = if (parameters.active) parameters.chinPoint else 0.0
        val doubleAmount = if (parameters.active) parameters.doubleChin else 0.0
        val jawlineAmount = if (parameters.active) parameters.jawline else 0.0
        val ovalWidth = max(8.0, oval.maxOf(::x) - oval.minOf(::x))
        val controls =
            moving.map { n ->
                current()
                val vx = x(n) - centerX
                val vy = y(n) - centerY
                var dx = -vx * .028 * amount
                var dy = -vy * .028 * amount
                if (widthAmount != 0.0 && abs(vx) > ovalWidth * .12) dx += -vx * .035 * widthAmount
                if (templeAmount != 0.0 && n in temple) dx += (if (vx > 0) -1 else 1) * ovalWidth * .035 * templeAmount
                if (cheekAmount != 0.0 && n in cheek) dx += (if (vx > 0) -1 else 1) * ovalWidth * .03 * cheekAmount
                if (jawAmount != 0.0 && (n in jawL || n in jawR)) {
                    dx += (if (vx > 0) -1 else 1) * ovalWidth * .038 * jawAmount
                    dy += -faceH * .008 * jawAmount
                }
                if (shortAmount != 0.0) dy += -vy * .024 * shortAmount
                if (vFaceAmount != 0.0 && y(n) > centerY + faceH * .15) dx += (if (vx > 0) -1 else 1) * abs(vx) * .09 * vFaceAmount
                if (chinAmount != 0.0 && (n == 152 || n == 149 || n == 378)) dy += faceH * .07 * chinAmount
                if (tuckAmount != 0.0 && (n == 152 || n == 149 || n == 378)) dx += (if (vx > 0) -1 else 1) * ovalWidth * .025 * tuckAmount
                if (pointAmount != 0.0 && n == 152) dy += faceH * .02 * pointAmount
                if (doubleAmount != 0.0 &&
                    (n == 149 || n == 378 || n == 148 || n == 377 || n == 400 || n == 176)
                ) {
                    dy += -faceH * .035 * doubleAmount
                }
                if (jawlineAmount != 0.0 && (n in jawL || n in jawR)) {
                    dx += (if (vx > 0) 1 else -1) * ovalWidth * .025 * jawlineAmount
                    dy += faceH * .008 * jawlineAmount
                }
                WarpControl(x(n), y(n), dx, dy)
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
