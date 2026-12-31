package com.photobridge.core.model

class FrameGeometry(
    val identity: GeometryIdentity,
    val base: GeometryFrame,
    val output: GeometryFrame,
    val baseToOutput: GeometryChain?,
    val fileToBase: AffineGeometry?,
) {
    init {
        require(base.space == GeometrySpace.BASE && output.space == GeometrySpace.OUTPUT)
        require(baseToOutput == null || baseToOutput.from == base && baseToOutput.to == output && baseToOutput.identity == identity)
        require(
            fileToBase == null || fileToBase.from.space == GeometrySpace.FILE && fileToBase.to == base && fileToBase.identity == identity,
        )
    }

    private fun unavailable() = GeometryMappingResult.Unmappable(GeometryMappingFailure.GEOMETRY_UNAVAILABLE)

    private fun current(isCurrent: () -> Boolean) {
        if (!isCurrent() || Thread.currentThread().isInterrupted) throw java.util.concurrent.CancellationException()
    }

    private fun valid(display: AffineGeometry) =
        display.from == output && display.to.space == GeometrySpace.DISPLAY && display.identity == identity

    fun displayToBase(
        point: GeometryPoint,
        display: AffineGeometry,
        isCurrent: () -> Boolean = { true },
    ): GeometryMappingResult {
        current(isCurrent)
        if (!valid(display)) return GeometryMappingResult.Unmappable(GeometryMappingFailure.SPACE_MISMATCH)
        val chain = baseToOutput ?: return unavailable()
        return when (val p = display.inverse(point, isCurrent)) {
            is GeometryMappingResult.Unmappable -> p
            is GeometryMappingResult.Mapped -> chain.inverse(p.point, isCurrent)
        }
    }

    fun baseToDisplay(
        point: GeometryPoint,
        display: AffineGeometry,
        tolerancePixels: Double = 1e-6,
        isCurrent: () -> Boolean = {
            true
        },
    ): GeometryMappingResult {
        current(isCurrent)
        require(tolerancePixels.isFinite() && tolerancePixels in 1e-9..1e-3)
        if (!valid(display)) return GeometryMappingResult.Unmappable(GeometryMappingFailure.SPACE_MISMATCH)
        val chain = baseToOutput ?: return unavailable()
        val tolerance = minOf(1e-3, tolerancePixels / display.forwardBound)
        if (tolerance < 1e-9) return GeometryMappingResult.Unmappable(GeometryMappingFailure.ERROR_BUDGET)
        return when (val p = chain.forward(point, tolerancePixels = tolerance, isCurrent = isCurrent)) {
            is GeometryMappingResult.Unmappable -> p
            is GeometryMappingResult.Mapped ->
                when (val q = display.forward(p.point, isCurrent = isCurrent)) {
                    is GeometryMappingResult.Unmappable -> q
                    is GeometryMappingResult.Mapped -> {
                        val error = p.iterationErrorBoundPixels * display.forwardBound
                        if (error >
                            tolerancePixels
                        ) {
                            GeometryMappingResult.Unmappable(GeometryMappingFailure.ERROR_BUDGET)
                        } else {
                            GeometryMappingResult.Mapped(q.point, error)
                        }
                    }
                }
        }
    }

    fun filePointToBase(
        point: GeometryPoint,
        isCurrent: () -> Boolean = { true },
    ): GeometryMappingResult {
        current(isCurrent)
        return fileToBase?.forward(point, isCurrent = isCurrent) ?: unavailable()
    }
}
