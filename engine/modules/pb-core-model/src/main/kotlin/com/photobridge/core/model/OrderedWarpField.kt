package com.photobridge.core.model

import java.util.Collections
import java.util.UUID
import java.util.concurrent.CancellationException

data class PersonWarp(
    val personId: String,
    val grid: DisplacementGrid,
) {
    init {
        require(UUID.fromString(personId).toString() == personId)
    }
}

class OrderedWarpField(
    override val from: GeometryFrame,
    override val to: GeometryFrame,
    override val identity: GeometryIdentity,
    people: List<PersonWarp>,
) : RasterWarpField {
    companion object {
        const val VERSION = "ordered-person-grids-single-sample-v1"
        const val MAX_PEOPLE = 8
    }

    val people: List<PersonWarp>
    override val storageBytes: Long
    override val forwardBound: Double
    override val inverseBound: Double
    override val contentHash: String

    init {
        require(identity.algorithm == VERSION && from.space == GeometrySpace.BASE && to == from.copy(space = GeometrySpace.EDIT))
        require(people.size <= MAX_PEOPLE)
        this.people = Collections.unmodifiableList(people.toList())
        require(
            this.people.size <= MAX_PEOPLE &&
                this.people
                    .map { it.personId }
                    .distinct()
                    .size == this.people.size,
        )
        this.people.forEach {
            require(
                it.grid.from == from &&
                    it.grid.to == to &&
                    it.grid.identity.sourceRevision == identity.sourceRevision &&
                    it.grid.identity.analysisHash == identity.analysisHash,
            )
        }
        storageBytes = this.people.sumOf { it.grid.storageBytes }
        forwardBound = this.people.fold(1.0) { a, b -> a * b.grid.forwardBound }
        inverseBound = this.people.fold(1.0) { a, b -> a * b.grid.inverseBound }
        contentHash =
            geometryHash(
                listOf(
                    VERSION,
                    identity.sourceRevision,
                    identity.analysisHash,
                    identity.algorithm,
                    "${from.space}:${from.width}:${from.height}",
                    "${to.space}:${to.width}:${to.height}",
                    this.people.size.toString(),
                ) +
                    this.people.flatMap { listOf(it.personId, it.grid.contentHash) },
            )
    }

    private fun current(isCurrent: () -> Boolean) {
        if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
    }

    private fun unavailable(reason: GeometryMappingFailure) = GeometryMappingResult.Unmappable(reason)

    override fun inverseRow(
        left: Double,
        y: Double,
        step: Double,
        count: Int,
        coordinates: DoubleArray,
        isCurrent: () -> Boolean,
    ) {
        current(isCurrent)
        require(
            count in 1..PipelineLimits.MAX_DIMENSION &&
                coordinates.size == count * 2 &&
                listOf(left, y, step, left + (count - 1) * step).all { it.isFinite() },
        )
        for (i in 0 until count) {
            if (i % 256 == 0) current(isCurrent)
            coordinates[i * 2] = left + i * step
            coordinates[i * 2 + 1] = y
        }
        for (person in people.asReversed()) {
            current(isCurrent)
            person.grid.inversePoints(coordinates, isCurrent)
        }
        current(isCurrent)
    }

    override fun inverse(
        point: GeometryPoint,
        isCurrent: () -> Boolean,
    ): GeometryMappingResult {
        current(isCurrent)
        if (point.space != to.space) return unavailable(GeometryMappingFailure.SPACE_MISMATCH)
        val coordinates = doubleArrayOf(point.x, point.y)
        for (person in people.asReversed()) {
            current(isCurrent)
            person.grid.inversePoints(coordinates, isCurrent)
        }
        current(isCurrent)
        return GeometryMappingResult.Mapped(GeometryPoint(from.space, coordinates[0], coordinates[1]), 0.0)
    }

    override fun forward(
        point: GeometryPoint,
        maxIterations: Int,
        tolerancePixels: Double,
        isCurrent: () -> Boolean,
    ): GeometryMappingResult {
        require(maxIterations in 1..32 && tolerancePixels.isFinite() && tolerancePixels in 1e-9..1e-3)
        current(isCurrent)
        if (point.space != from.space) return unavailable(GeometryMappingFailure.SPACE_MISMATCH)
        val active = people.count { it.grid.lipschitzBound > 0 }
        val suffix = DoubleArray(people.size)
        var factor = 1.0
        for (i in people.indices.reversed()) {
            suffix[i] = factor
            factor *= people[i].grid.forwardBound
        }
        val budgets = DoubleArray(people.size) { i -> minOf(1e-3, tolerancePixels / maxOf(1, active) / suffix[i]) }
        if (people.indices.any { people[it].grid.lipschitzBound > 0 && budgets[it] < 1e-9 }) {
            return unavailable(
                GeometryMappingFailure.ERROR_BUDGET,
            )
        }
        var x = point.x
        var y = point.y
        var error = 0.0
        for (i in people.indices) {
            current(isCurrent)
            val grid = people[i].grid
            if (grid.lipschitzBound == 0.0) continue
            when (val result = grid.forward(GeometryPoint(grid.from.space, x, y), maxIterations, budgets[i], isCurrent)) {
                is GeometryMappingResult.Unmappable -> return result
                is GeometryMappingResult.Mapped -> {
                    x = result.point.x
                    y = result.point.y
                    error = error * grid.forwardBound + result.iterationErrorBoundPixels
                }
            }
        }
        current(isCurrent)
        if (error > tolerancePixels) return unavailable(GeometryMappingFailure.ERROR_BUDGET)
        return GeometryMappingResult.Mapped(GeometryPoint(to.space, x, y), error)
    }
}
