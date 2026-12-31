package com.photobridge.core.model

import java.security.MessageDigest
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.max

private fun geometryCurrent(current: () -> Boolean) {
    if (!current() || Thread.currentThread().isInterrupted) throw CancellationException()
}

internal fun geometryHash(parts: List<String>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    parts.forEach { value ->
        val bytes = value.toByteArray(Charsets.UTF_8)
        digest.update(
            java.nio.ByteBuffer
                .allocate(4)
                .putInt(bytes.size)
                .array(),
        )
        digest.update(bytes)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

private fun number(value: Double) = if (value == 0.0) "0.0" else value.toString()

private fun frameKey(frame: GeometryFrame) = "${frame.space.name}:${frame.width}:${frame.height}"

class AffineGeometry(
    override val from: GeometryFrame,
    override val to: GeometryFrame,
    override val identity: GeometryIdentity,
    val a: Double,
    val b: Double,
    val c: Double,
    val d: Double,
    val tx: Double,
    val ty: Double,
) : GeometryMapping {
    private val determinant = a * d - b * c
    val forwardBound = max(abs(a) + abs(b), abs(c) + abs(d))
    val inverseBound = max(abs(d) + abs(b), abs(c) + abs(a)) / abs(determinant)

    init {
        require(listOf(a, b, c, d, tx, ty).all { it.isFinite() && abs(it) <= 1e6 })
        require(determinant.isFinite() && abs(determinant) >= 1e-12)
        require(forwardBound > 0 && forwardBound <= 1e12 && inverseBound.isFinite() && inverseBound <= 1e12)
    }

    override val contentHash =
        geometryHash(
            listOf(
                "photobridge-affine-boundary-v1",
                frameKey(from),
                frameKey(to),
                identity.sourceRevision,
                identity.analysisHash,
                identity.algorithm,
            ) + listOf(a, b, c, d, tx, ty).map(::number),
        )

    private fun result(
        space: GeometrySpace,
        x: Double,
        y: Double,
    ): GeometryMappingResult =
        if (x.isFinite() && y.isFinite()) {
            GeometryMappingResult.Mapped(GeometryPoint(space, x, y), 0.0)
        } else {
            GeometryMappingResult.Unmappable(GeometryMappingFailure.NON_FINITE_RESULT)
        }

    override fun forward(
        point: GeometryPoint,
        maxIterations: Int,
        tolerancePixels: Double,
        isCurrent: () -> Boolean,
    ): GeometryMappingResult {
        require(maxIterations in 1..32 && tolerancePixels.isFinite() && tolerancePixels in 1e-9..1e-3)
        geometryCurrent(isCurrent)
        if (point.space != from.space) return GeometryMappingResult.Unmappable(GeometryMappingFailure.SPACE_MISMATCH)
        return result(to.space, a * point.x + b * point.y + tx, c * point.x + d * point.y + ty)
    }

    override fun inverse(
        point: GeometryPoint,
        isCurrent: () -> Boolean,
    ): GeometryMappingResult {
        geometryCurrent(isCurrent)
        if (point.space != to.space) return GeometryMappingResult.Unmappable(GeometryMappingFailure.SPACE_MISMATCH)
        val x = point.x - tx
        val y = point.y - ty
        return result(from.space, (d * x - b * y) / determinant, (-c * x + a * y) / determinant)
    }

    companion object {
        @JvmStatic fun viewport(
            edit: GeometryFrame,
            spec: ViewportSpec,
            identity: GeometryIdentity,
        ): AffineGeometry {
            require(edit.space == GeometrySpace.EDIT)
            val crop = spec.pixelCrop(edit.width, edit.height)
            val w = spec.rotatedWidth(edit.width, edit.height).toDouble()
            val h = spec.rotatedHeight(edit.width, edit.height).toDouble()
            val terms =
                when (spec.turns) {
                    0 -> doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
                    1 -> doubleArrayOf(0.0, -1.0, 1.0, 0.0, edit.height.toDouble(), 0.0)
                    2 -> doubleArrayOf(-1.0, 0.0, 0.0, -1.0, edit.width.toDouble(), edit.height.toDouble())
                    else -> doubleArrayOf(0.0, 1.0, -1.0, 0.0, 0.0, edit.width.toDouble())
                }
            if (spec.flipH) {
                terms[0] *= -1
                terms[1] *= -1
                terms[4] = w - terms[4]
            }
            if (spec.flipV) {
                terms[2] *= -1
                terms[3] *= -1
                terms[5] = h - terms[5]
            }
            terms[4] -= crop.left
            terms[5] -= crop.top
            return AffineGeometry(
                edit,
                GeometryFrame(GeometrySpace.VIEWPORT, crop.width, crop.height),
                identity,
                terms[0],
                terms[1],
                terms[2],
                terms[3],
                terms[4],
                terms[5],
            )
        }

        @JvmStatic fun output(
            viewport: GeometryFrame,
            width: Int,
            height: Int,
            identity: GeometryIdentity,
        ): AffineGeometry {
            require(viewport.space == GeometrySpace.VIEWPORT)
            val target = GeometryFrame(GeometrySpace.OUTPUT, width, height)
            return AffineGeometry(
                viewport,
                target,
                identity,
                width.toDouble() / viewport.width,
                0.0,
                0.0,
                height.toDouble() / viewport.height,
                0.0,
                0.0,
            )
        }
    }
}

class GeometryChain(
    mappings: List<GeometryMapping>,
    override val identity: GeometryIdentity,
) : GeometryMapping {
    private val steps: List<GeometryMapping>
    private val forwardBounds: DoubleArray
    private val inverseBounds: DoubleArray
    override val from: GeometryFrame
    override val to: GeometryFrame
    override val contentHash: String

    init {
        require(mappings.size in 1..16)
        steps = mappings.toList()
        require(steps.size in 1..16)
        forwardBounds = DoubleArray(steps.size)
        inverseBounds = DoubleArray(steps.size)
        val visited = mutableSetOf(steps.first().from.space)
        steps.forEachIndexed { i, step ->
            require(i == 0 || steps[i - 1].to == step.from) { "Mismatched geometry frames" }
            require(visited.add(step.to.space)) { "Geometry space cycle" }
            require(step.identity.sourceRevision == identity.sourceRevision && step.identity.analysisHash == identity.analysisHash)
            when (step) {
                is DisplacementGrid -> {
                    forwardBounds[i] = step.forwardBound
                    inverseBounds[i] = step.inverseBound
                }
                is OrderedWarpField -> {
                    forwardBounds[i] = step.forwardBound
                    inverseBounds[i] = step.inverseBound
                }
                is AffineGeometry -> {
                    forwardBounds[i] = step.forwardBound
                    inverseBounds[i] = step.inverseBound
                }
                else -> throw IllegalArgumentException("Uncertified geometry mapping")
            }
        }
        require(forwardBounds.fold(1.0) { a, b -> a * b }.let { it.isFinite() && it <= 1e12 })
        require(inverseBounds.fold(1.0) { a, b -> a * b }.let { it.isFinite() && it <= 1e12 })
        from = steps.first().from
        to = steps.last().to
        contentHash =
            geometryHash(
                listOf("photobridge-geometry-chain-v1", identity.sourceRevision, identity.analysisHash, identity.algorithm) +
                    steps.map { it.contentHash },
            )
    }

    override fun forward(
        point: GeometryPoint,
        maxIterations: Int,
        tolerancePixels: Double,
        isCurrent: () -> Boolean,
    ): GeometryMappingResult {
        require(maxIterations in 1..32 && tolerancePixels.isFinite() && tolerancePixels in 1e-9..1e-3)
        geometryCurrent(isCurrent)
        if (point.space != from.space) return GeometryMappingResult.Unmappable(GeometryMappingFailure.SPACE_MISMATCH)
        val suffix = DoubleArray(steps.size)
        var factor = 1.0
        for (i in steps.indices.reversed()) {
            suffix[i] = factor
            factor *= forwardBounds[i]
        }
        val fields = steps.count { it is RasterWarpField }
        val budgets =
            DoubleArray(steps.size) { i ->
                if (steps[i] is RasterWarpField) minOf(1e-3, tolerancePixels / max(1, fields) / suffix[i]) else tolerancePixels
            }
        if (steps.indices.any { steps[it] is RasterWarpField && budgets[it] < 1e-9 }) {
            return GeometryMappingResult.Unmappable(GeometryMappingFailure.ERROR_BUDGET)
        }
        var p = point
        var error = 0.0
        for (i in steps.indices) {
            geometryCurrent(isCurrent)
            when (val value = steps[i].forward(p, maxIterations, budgets[i], isCurrent)) {
                is GeometryMappingResult.Unmappable -> return value
                is GeometryMappingResult.Mapped -> {
                    p = value.point
                    error = error * forwardBounds[i] + value.iterationErrorBoundPixels
                }
            }
        }
        geometryCurrent(isCurrent)
        if (!error.isFinite() || error > tolerancePixels) return GeometryMappingResult.Unmappable(GeometryMappingFailure.ERROR_BUDGET)
        return GeometryMappingResult.Mapped(p, error)
    }

    override fun inverse(
        point: GeometryPoint,
        isCurrent: () -> Boolean,
    ): GeometryMappingResult {
        geometryCurrent(isCurrent)
        if (point.space != to.space) return GeometryMappingResult.Unmappable(GeometryMappingFailure.SPACE_MISMATCH)
        var p = point
        var error = 0.0
        for (i in steps.indices.reversed()) {
            geometryCurrent(isCurrent)
            when (val value = steps[i].inverse(p, isCurrent)) {
                is GeometryMappingResult.Unmappable -> return value
                is GeometryMappingResult.Mapped -> {
                    p = value.point
                    error = error * inverseBounds[i] + value.iterationErrorBoundPixels
                }
            }
        }
        geometryCurrent(isCurrent)
        return GeometryMappingResult.Mapped(p, error)
    }
}
