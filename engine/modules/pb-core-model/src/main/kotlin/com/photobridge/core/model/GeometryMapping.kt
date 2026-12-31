package com.photobridge.core.model

import java.io.DataOutputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.max

enum class GeometrySpace { FILE, BASE, EDIT, VIEWPORT, OUTPUT, DISPLAY }

data class GeometryFrame(
    val space: GeometrySpace,
    val width: Int,
    val height: Int,
) {
    init {
        require(width in 1..PipelineLimits.MAX_DIMENSION && height in 1..PipelineLimits.MAX_DIMENSION)
    }

    fun pixelCenter(
        column: Int,
        row: Int,
    ): GeometryPoint {
        require(column in 0 until width && row in 0 until height)
        return GeometryPoint(space, column + .5, row + .5)
    }

    fun normalizedPoint(
        x: Double,
        y: Double,
    ): GeometryPoint {
        require(x.isFinite() && y.isFinite() && x in 0.0..1.0 && y in 0.0..1.0)
        return GeometryPoint(space, x * width, y * height)
    }
}

data class GeometryPoint(
    val space: GeometrySpace,
    val x: Double,
    val y: Double,
) {
    init {
        require(x.isFinite() && y.isFinite())
    }
}

data class GeometryIdentity(
    val sourceRevision: String,
    val analysisHash: String,
    val algorithm: String,
) {
    companion object {
        const val NO_ANALYSIS_HASH = "0000000000000000000000000000000000000000000000000000000000000000"
    }

    init {
        require(sourceRevision.isNotBlank() && sourceRevision.length <= 4096)
        require(analysisHash.matches(Regex("[0-9a-f]{64}")))
        require(algorithm.isNotBlank() && algorithm.length <= 200)
    }
}

enum class GeometryMappingFailure { SPACE_MISMATCH, ITERATION_LIMIT, NON_FINITE_RESULT, ERROR_BUDGET, GEOMETRY_UNAVAILABLE }

sealed interface GeometryMappingResult {
    data class Mapped(
        val point: GeometryPoint,
        val iterationErrorBoundPixels: Double,
    ) : GeometryMappingResult {
        init {
            require(iterationErrorBoundPixels.isFinite() && iterationErrorBoundPixels >= 0.0)
        }
    }

    data class Unmappable(
        val reason: GeometryMappingFailure,
    ) : GeometryMappingResult
}

interface GeometryMapping {
    val from: GeometryFrame
    val to: GeometryFrame
    val identity: GeometryIdentity
    val contentHash: String

    fun inverse(
        point: GeometryPoint,
        isCurrent: () -> Boolean = { true },
    ): GeometryMappingResult

    fun forward(
        point: GeometryPoint,
        maxIterations: Int = 32,
        tolerancePixels: Double = 1e-6,
        isCurrent: () -> Boolean = { true },
    ): GeometryMappingResult
}

sealed interface RasterWarpField : GeometryMapping {
    val storageBytes: Long
    val forwardBound: Double
    val inverseBound: Double

    fun inverseRow(
        left: Double,
        y: Double,
        step: Double,
        count: Int,
        coordinates: DoubleArray,
        isCurrent: () -> Boolean = { true },
    )
}

class DisplacementGrid(
    override val from: GeometryFrame,
    override val to: GeometryFrame,
    override val identity: GeometryIdentity,
    val left: Double,
    val top: Double,
    val width: Double,
    val height: Double,
    val columns: Int,
    val rows: Int,
    displacements: DoubleArray,
) : RasterWarpField {
    companion object {
        const val VERSION = "photobridge-displacement-grid-boundary-pixels-v1"
        const val MAX_SLOPE = .45

        @JvmStatic fun identity(
            from: GeometryFrame,
            to: GeometryFrame,
            identity: GeometryIdentity,
        ) = DisplacementGrid(from, to, identity, 0.0, 0.0, from.width.toDouble(), from.height.toDouble(), 2, 2, DoubleArray(8))
    }

    private val values: DoubleArray
    private val cellWidth: Double
    private val cellHeight: Double
    val lipschitzBound: Double

    override val storageBytes: Long get() = values.size.toLong() * 8
    override val forwardBound get() = 1 / (1 - lipschitzBound)
    override val inverseBound get() = 1 + lipschitzBound
    override val contentHash: String

    init {
        require(from.width == to.width && from.height == to.height) { "Grid mapping cannot resize an image" }
        require(columns in 2..128 && rows in 2..160)
        require(displacements.size == columns * rows * 2)
        require(listOf(left, top, width, height).all { it.isFinite() })
        require(width in 1e-6..131072.0 && height in 1e-6..131072.0)
        require(listOf(left, top, left + width, top + height).all { abs(it) <= 131072.0 })
        require(left + width > left && top + height > top)
        require(displacements.all { it.isFinite() && abs(it) <= PipelineLimits.MAX_DIMENSION.toDouble() })
        values = displacements.copyOf()
        cellWidth = width / (columns - 1)
        cellHeight = height / (rows - 1)
        for (y in 0 until rows) {
            for (x in 0 until columns) {
                if (x == 0 || y == 0 || x == columns - 1 || y == rows - 1) {
                    val i = (y * columns + x) * 2
                    require(values[i] == 0.0 && values[i + 1] == 0.0) { "Identity extension requires zero boundary nodes" }
                }
            }
        }
        var bound = 0.0
        for (y in 0 until rows - 1) {
            for (x in 0 until columns - 1) {
                for (component in 0..1) {
                    val i = (y * columns + x) * 2 + component
                    val below = i + columns * 2
                    val dx = max(abs(values[i + 2] - values[i]), abs(values[below + 2] - values[below])) / cellWidth
                    val dy = max(abs(values[below] - values[i]), abs(values[below + 2] - values[i + 2])) / cellHeight
                    bound = max(bound, dx + dy)
                }
            }
        }
        require(bound.isFinite() && bound <= MAX_SLOPE + 1e-12) { "Displacement gradient exceeds the invertible profile" }
        lipschitzBound = bound
        contentHash = hashContent()
    }

    fun copyDisplacements(): DoubleArray = values.copyOf()

    override fun inverseRow(
        left: Double,
        y: Double,
        step: Double,
        count: Int,
        coordinates: DoubleArray,
        isCurrent: () -> Boolean,
    ) {
        require(count in 1..PipelineLimits.MAX_DIMENSION && coordinates.size == count * 2)
        require(listOf(left, y, step, left + (count - 1) * step).all { it.isFinite() })
        current(isCurrent)
        val d = DoubleArray(2)
        for (i in 0 until count) {
            if (i % 256 == 0) current(isCurrent)
            val x = left + i * step
            sample(x, y, d)
            coordinates[i * 2] = x - d[0]
            coordinates[i * 2 + 1] = y - d[1]
        }
        current(isCurrent)
    }

    fun inversePoints(
        coordinates: DoubleArray,
        isCurrent: () -> Boolean = { true },
    ) {
        current(isCurrent)
        require(coordinates.size in 2..65536 && coordinates.size % 2 == 0 && coordinates.all { it.isFinite() })
        val d = DoubleArray(2)
        for (i in coordinates.indices step 2) {
            if (i % 512 == 0) current(isCurrent)
            val x = coordinates[i]
            val y = coordinates[i + 1]
            sample(x, y, d)
            coordinates[i] = x - d[0]
            coordinates[i + 1] = y - d[1]
        }
        current(isCurrent)
    }

    private fun current(isCurrent: () -> Boolean) {
        if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
    }

    private fun sample(
        x: Double,
        y: Double,
        result: DoubleArray,
    ) {
        if (x <= left || y <= top || x >= left + width || y >= top + height) {
            result[0] = 0.0
            result[1] = 0.0
            return
        }
        val gx = (x - left) / cellWidth
        val gy = (y - top) / cellHeight
        val ix = gx.toInt().coerceIn(0, columns - 2)
        val iy = gy.toInt().coerceIn(0, rows - 2)
        val tx = (gx - ix).coerceIn(0.0, 1.0)
        val ty = (gy - iy).coerceIn(0.0, 1.0)
        val i = (iy * columns + ix) * 2
        val below = i + columns * 2
        for (c in 0..1) {
            result[c] =
                (values[i + c] * (1 - tx) + values[i + 2 + c] * tx) * (1 - ty) +
                (values[below + c] * (1 - tx) + values[below + 2 + c] * tx) * ty
        }
    }

    override fun inverse(
        point: GeometryPoint,
        isCurrent: () -> Boolean,
    ): GeometryMappingResult {
        current(isCurrent)
        if (point.space != to.space) return GeometryMappingResult.Unmappable(GeometryMappingFailure.SPACE_MISMATCH)
        val d = DoubleArray(2)
        sample(point.x, point.y, d)
        val x = point.x - d[0]
        val y = point.y - d[1]
        current(isCurrent)
        if (!x.isFinite() || !y.isFinite()) return GeometryMappingResult.Unmappable(GeometryMappingFailure.NON_FINITE_RESULT)
        return GeometryMappingResult.Mapped(GeometryPoint(from.space, x, y), 0.0)
    }

    override fun forward(
        point: GeometryPoint,
        maxIterations: Int,
        tolerancePixels: Double,
        isCurrent: () -> Boolean,
    ): GeometryMappingResult {
        require(maxIterations in 1..32 && tolerancePixels.isFinite() && tolerancePixels in 1e-9..1e-3)
        current(isCurrent)
        if (point.space != from.space) return GeometryMappingResult.Unmappable(GeometryMappingFailure.SPACE_MISMATCH)
        var x = point.x
        var y = point.y
        val d = DoubleArray(2)
        repeat(maxIterations) {
            current(isCurrent)
            sample(x, y, d)
            x = point.x + d[0]
            y = point.y + d[1]
            if (!x.isFinite() || !y.isFinite()) return GeometryMappingResult.Unmappable(GeometryMappingFailure.NON_FINITE_RESULT)
            sample(x, y, d)
            val residual = max(abs(x - d[0] - point.x), abs(y - d[1] - point.y))
            val errorBound = residual / (1 - lipschitzBound)
            if (errorBound <= tolerancePixels) {
                current(isCurrent)
                return GeometryMappingResult.Mapped(GeometryPoint(to.space, x, y), errorBound)
            }
        }
        current(isCurrent)
        return GeometryMappingResult.Unmappable(GeometryMappingFailure.ITERATION_LIMIT)
    }

    private fun hashContent(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val sink =
            object : OutputStream() {
                override fun write(value: Int) {}
            }
        DataOutputStream(DigestOutputStream(sink, digest)).use { out ->
            fun text(value: String) {
                val bytes = value.toByteArray(Charsets.UTF_8)
                out.writeInt(bytes.size)
                out.write(bytes)
            }

            fun number(value: Double) {
                out.writeDouble(if (value == 0.0) 0.0 else value)
            }
            text(VERSION)
            text(identity.sourceRevision)
            text(identity.analysisHash)
            text(identity.algorithm)
            for (frame in listOf(from, to)) {
                text(frame.space.name)
                out.writeInt(frame.width)
                out.writeInt(frame.height)
            }
            number(left)
            number(top)
            number(width)
            number(height)
            out.writeInt(columns)
            out.writeInt(rows)
            values.forEach(::number)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
