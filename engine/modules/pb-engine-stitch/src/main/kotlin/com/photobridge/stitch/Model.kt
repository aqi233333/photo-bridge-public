package com.photobridge.stitch

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class StitchFrame(
    val width: Int,
    val height: Int,
    val argb: IntArray,
) {
    init {
        require(width > 0 && height > 0) { "frame size must be positive" }
        require(argb.size.toLong() == width.toLong() * height) { "argb length must equal width * height" }
    }
}

data class AffineTransform(
    val a: Double = 1.0,
    val b: Double = 0.0,
    val tx: Double = 0.0,
    val c: Double = 0.0,
    val d: Double = 1.0,
    val ty: Double = 0.0,
) {
    fun mapX(x: Double, y: Double): Double = a * x + b * y + tx

    fun mapY(x: Double, y: Double): Double = c * x + d * y + ty

    fun determinant(): Double = a * d - b * c

    fun inverse(): AffineTransform {
        val det = determinant()
        require(abs(det) > 1e-12) { "affine transform is singular" }
        val ia = d / det
        val ib = -b / det
        val ic = -c / det
        val id = a / det
        return AffineTransform(ia, ib, -(ia * tx + ib * ty), ic, id, -(ic * tx + id * ty))
    }

    fun then(next: AffineTransform): AffineTransform = AffineTransform(
        a = next.a * a + next.b * c,
        b = next.a * b + next.b * d,
        tx = next.a * tx + next.b * ty + next.tx,
        c = next.c * a + next.d * c,
        d = next.c * b + next.d * d,
        ty = next.c * tx + next.d * ty + next.ty,
    )

    companion object {
        fun identity(): AffineTransform = AffineTransform()

        fun translation(dx: Double, dy: Double): AffineTransform = AffineTransform(tx = dx, ty = dy)

        fun scale(sx: Double, sy: Double): AffineTransform = AffineTransform(a = sx, d = sy)

        fun rotation(radians: Double): AffineTransform {
            val cs = cos(radians)
            val sn = sin(radians)
            return AffineTransform(a = cs, b = -sn, c = sn, d = cs)
        }
    }
}

data class AlignConfig(
    val maxFeatures: Int = 1200,
    val pyramidLevels: Int = 4,
    val fastThreshold: Int = 20,
    val descriptorBytes: Int = 32,
    val matchRatio: Float = 0.78f,
    val ransacIterations: Int = 2000,
    val ransacThresholdPx: Double = 3.0,
    val minInliers: Int = 12,
    val minInlierRatio: Double = 0.15,
    val minNcc: Double = 0.55,
    val seed: Long = 0x9E3779B97F4A7C15uL.toLong(),
) {
    init {
        require(maxFeatures >= 16) { "maxFeatures must be >= 16" }
        require(pyramidLevels >= 1) { "pyramidLevels must be >= 1" }
        require(descriptorBytes in 8..64) { "descriptorBytes must be in 8..64" }
        require(ransacIterations in 32..20000) { "ransacIterations must be in 32..20000" }
        require(minInliers >= 4) { "minInliers must be >= 4" }
        require(matchRatio > 0.0f && matchRatio < 1.0f) { "matchRatio must be in (0, 1)" }
        require(ransacThresholdPx > 0.0) { "ransacThresholdPx must be positive" }
        require(minInlierRatio > 0.0) { "minInlierRatio must be positive" }
        require(minNcc >= 0.0) { "minNcc must be non-negative" }
    }
}

enum class StitchMode(internal val nativeId: Int) {
    PANORAMA(0),
    MULTI_EXPOSURE(1),
    FOCUS_STACK(2),
    PIXEL_SHIFT(3),
    LUNAR_STACK(4),
    STAR_STACK(5);

    val isAstronomy: Boolean get() = this == LUNAR_STACK || this == STAR_STACK
}

enum class ExposureBlend(internal val nativeId: Int) {
    AVERAGE(0),
    LIGHTEN(1),
    SCREEN(2),
    WEIGHTED_65_35(3),
    MULTIPLY(4),
}

enum class AstroBlend(internal val nativeId: Int) {
    MEAN(0),
    MEDIAN(1),
    SIGMA_CLIP(2),
}

class StitchConfig(
    val workingLongEdge: Int = 1536,
    val maxFrames: Int = 8,
    val featherFraction: Double = 0.02,
    val featherMinPx: Double = 6.0,
    val fillArgb: Int = 0xFF000000.toInt(),
    val maxOutputPixels: Long = 64_000_000L,
    val align: AlignConfig = AlignConfig(),
    val useGpu: Boolean = true,
    val gpuMinOutputPixels: Long = 0,
    val mode: StitchMode = StitchMode.PANORAMA,
    val exposureBlend: ExposureBlend = ExposureBlend.AVERAGE,
    val astroBlend: AstroBlend = AstroBlend.SIGMA_CLIP,
    val requireGpu: Boolean = useGpu,
) {
    init {
        require(workingLongEdge >= 64) { "workingLongEdge must be >= 64" }
        val maximum = if (mode.isAstronomy) 64 else 32
        require(maxFrames in 2..maximum) { "maxFrames must be in 2..$maximum" }
        require(featherFraction.isFinite() && featherFraction >= 0.0) { "featherFraction must be non-negative" }
        require(featherMinPx.isFinite() && featherMinPx >= 0.0) { "featherMinPx must be non-negative" }
        require(maxOutputPixels > 0) { "maxOutputPixels must be positive" }
        require(!requireGpu || useGpu) { "requireGpu needs useGpu" }
        require(gpuMinOutputPixels >= 0) { "gpuMinOutputPixels must be non-negative" }
    }
}

data class CanvasPlan(
    val width: Int,
    val height: Int,
    val offsetX: Double,
    val offsetY: Double,
    val referenceIndex: Int? = null,
    val rejectedMask: Long = 0L,
)

data class AlignStats(
    val featuresRef: Int,
    val featuresMov: Int,
    val matches: Int,
    val inliers: Int,
    val inlierRatio: Double,
    val ncc: Double,
    val trusted: Boolean,
    val refinementRms: Double? = null,
)

data class AlignResult(
    val transform: AffineTransform,
    val stats: AlignStats,
    val code: String?,
    val message: String?,
) {
    val ok: Boolean get() = code == null
}

data class StitchDiagnostics(
    val transforms: List<AffineTransform>,
    val pairs: List<AlignStats>,
    val canvas: CanvasPlan,
    val workingWidth: Int,
    val workingHeight: Int,
    val totalMs: Double,
    val backend: String = "cpu",
    val fallbackReason: String? = null,
) {
    val rejectedFrameIndices: List<Int>
        get() = transforms.indices.filter { canvas.rejectedMask and (1L shl it) != 0L }
}

data class StitchResult(
    val image: StitchFrame,
    val diagnostics: StitchDiagnostics,
)

class StitchPlan internal constructor(
    val frames: List<StitchFrame>,
    val transforms: List<AffineTransform>,
    val pairs: List<AlignStats>,
    val canvas: CanvasPlan,
    val workingWidth: Int,
    val workingHeight: Int,
    internal val config: StitchConfig,
)

class StitchException(
    val code: String,
    message: String,
) : RuntimeException(if (message.isEmpty()) code else "$code: $message")
