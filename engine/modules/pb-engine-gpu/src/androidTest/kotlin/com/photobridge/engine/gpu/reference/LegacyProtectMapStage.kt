package com.photobridge.engine.gpu.reference

import com.photobridge.engine.gpu.resource.Bindings
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TextureFormat
import com.photobridge.engine.gpu.resource.UniformBlock
import com.photobridge.engine.gpu.session.GpuSession
import java.util.concurrent.CancellationException
import kotlin.math.ceil

internal object LegacyProtectMapStage {
    const val PROGRAM_VERSION = "protect-v2"

    private val REGIONS =
        arrayOf(
            intArrayOf(33, 160, 158, 133, 153, 144),
            intArrayOf(362, 385, 387, 263, 373, 380),
            intArrayOf(70, 63, 105, 66, 107, 55, 65, 52, 53, 46),
            intArrayOf(336, 296, 334, 293, 300, 276, 283, 282, 295, 285),
            intArrayOf(61, 40, 37, 0, 267, 270, 291, 321, 314, 17, 84, 91),
        )

    private val FACE_OVAL =
        intArrayOf(
            10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288,
            397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136,
            172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109,
        )

    fun build(
        session: GpuSession,
        programs: ProgramCache,
        version: String,
        roiX: Int,
        roiY: Int,
        roiWidth: Int,
        roiHeight: Int,
        imageWidth: Int,
        imageHeight: Int,
        coordinates: FloatArray,
        isCurrent: () -> Boolean,
    ): GlTexture {
        require(roiWidth > 0 && roiHeight > 0) { "Protection ROI must be non-empty" }
        if (!isCurrent()) throw CancellationException()
        val points = coordinates.size / 3
        val xs = FloatArray(points)
        val ys = FloatArray(points)
        for (i in 0 until points) {
            xs[i] = coordinates[i * 3] * imageWidth - 0.5f - roiX
            ys[i] = coordinates[i * 3 + 1] * imageHeight - 0.5f - roiY
        }
        val hasLandmarks = points >= 468
        val radius =
            if (hasLandmarks) {
                val faceWidth = faceWidth(xs)
                maxOf(1, (faceWidth * 2f / 400f + 0.5f).toInt())
            } else {
                1
            }

        val packed = FloatArray(32 * 4)
        val ranges = FloatArray(3 * 4)
        val bounds = FloatArray(6 * 4)
        var vertexCount = 0
        if (hasLandmarks) {
            REGIONS.forEachIndexed { region, indices ->
                var cx = 0f
                var cy = 0f
                for (index in indices) {
                    cx += xs[index]
                    cy += ys[index]
                }
                cx /= indices.size
                cy /= indices.size
                var minX = Float.MAX_VALUE
                var minY = Float.MAX_VALUE
                var maxX = -Float.MAX_VALUE
                var maxY = -Float.MAX_VALUE
                for (index in indices) {
                    val x = cx + (xs[index] - cx) * 1.12f
                    val y = cy + (ys[index] - cy) * 1.25f
                    packed[vertexCount * 2] = x
                    packed[vertexCount * 2 + 1] = y
                    vertexCount += 1
                    minX = minOf(minX, x)
                    minY = minOf(minY, y)
                    maxX = maxOf(maxX, x)
                    maxY = maxOf(maxY, y)
                }
                val start = vertexCount - indices.size
                ranges[region * 2] = start.toFloat()
                ranges[region * 2 + 1] = indices.size.toFloat()
                bounds[region * 4] = maxOf(0, minX.toInt()).toFloat()
                bounds[region * 4 + 1] = maxOf(0, minY.toInt()).toFloat()
                bounds[region * 4 + 2] = minOf(roiWidth - 1, ceil(maxX).toInt()).toFloat()
                bounds[region * 4 + 3] = minOf(roiHeight - 1, ceil(maxY).toInt()).toFloat()
            }
        }

        val temps = ArrayList<GlTexture>(3)
        var result: GlTexture? = null
        try {
            val hard = session.acquire(roiWidth, roiHeight, TextureFormat.R16F, "protect_hard")
            temps.add(hard)
            session.pass(
                programs.get("protect_hard", version),
                hard,
                uniforms = UniformBlock().array4f("uPoly[0]", packed).array4f("uRanges[0]", ranges).array4f("uBounds[0]", bounds),
            )
            if (!isCurrent()) throw CancellationException()

            val blurH = session.acquire(roiWidth, roiHeight, TextureFormat.R16F, "protect_blur_h")
            temps.add(blurH)
            session.pass(
                programs.get("protect_blur", version),
                blurH,
                Bindings().texture("source", hard),
                UniformBlock().int("uDir", 0).int("uRadius", radius),
            )
            if (!isCurrent()) throw CancellationException()

            val out = session.acquire(roiWidth, roiHeight, TextureFormat.R16F, "protect_out")
            temps.add(out)
            session.pass(
                programs.get("protect_combine", version),
                out,
                Bindings().texture("uHard", hard).texture("uSoft", blurH),
                UniformBlock().int("uRadius", radius),
            )
            result = out
            return out
        } finally {
            temps.forEach { if (it !== result) session.release(it) }
        }
    }

    private fun faceWidth(xs: FloatArray): Float {
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        for (index in FACE_OVAL) {
            lo = minOf(lo, xs[index])
            hi = maxOf(hi, xs[index])
        }
        return maxOf(8f, hi - lo)
    }

    internal fun regionVertices(
        coordinates: FloatArray,
        imageWidth: Int,
        imageHeight: Int,
        roiX: Int,
        roiY: Int,
    ): List<FloatArray> {
        val points = coordinates.size / 3
        val xs = FloatArray(points) { coordinates[it * 3] * imageWidth - 0.5f - roiX }
        val ys = FloatArray(points) { coordinates[it * 3 + 1] * imageHeight - 0.5f - roiY }
        return REGIONS.map { indices ->
            var cx = 0f
            var cy = 0f
            for (index in indices) {
                cx += xs[index]
                cy += ys[index]
            }
            cx /= indices.size
            cy /= indices.size
            FloatArray(indices.size * 2).also { out ->
                indices.forEachIndexed { k, index ->
                    out[k * 2] = cx + (xs[index] - cx) * 1.12f
                    out[k * 2 + 1] = cy + (ys[index] - cy) * 1.25f
                }
            }
        }
    }

    internal fun blurRadius(
        coordinates: FloatArray,
        imageWidth: Int,
        roiX: Int,
    ): Int {
        val xs = FloatArray(coordinates.size / 3) { coordinates[it * 3] * imageWidth - 0.5f - roiX }
        return maxOf(1, (faceWidth(xs) * 2f / 400f + 0.5f).toInt())
    }
}
