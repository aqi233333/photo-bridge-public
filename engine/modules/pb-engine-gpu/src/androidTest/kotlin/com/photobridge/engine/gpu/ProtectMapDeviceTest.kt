package com.photobridge.engine.gpu

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.photobridge.core.model.FaceMesh
import com.photobridge.engine.gpu.context.GpuThread
import com.photobridge.engine.gpu.readback.Readback
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TexturePool
import com.photobridge.engine.gpu.session.GpuSession
import com.photobridge.engine.gpu.stage.portrait.protect.ProtectMapStage
import com.photobridge.engine.gpu.reference.LegacyProtectMapStage
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class ProtectMapDeviceTest {
    private val imageWidth = 800
    private val imageHeight = 600

    @Test
    fun protectionMatchesCpuOnFullRoi() {
        val coordinates = mesh().copyCoordinates()
        val roiX = 0
        val roiY = 0
        val width = imageWidth
        val height = imageHeight
        val expected = oracle(coordinates, roiX, roiY, width, height, replicate = false)
        val actual = gpuProtection(coordinates, roiX, roiY, width, height)

        val maxDiff = maxDiff(expected, actual)
        assertTrue("protection max diff $maxDiff > 0.01", maxDiff <= 0.01f)
        assertTrue("fixture must contain protected pixels", expected.any { it > 0.9f })
        assertTrue("fixture must contain feathered pixels", expected.any { it > 0.01f && it < 0.99f })
    }

    @Test
    fun protectionMatchesCpuWhenRoiClipsFeature() {
        val coordinates = mesh().copyCoordinates()
        val roiX = 320
        val roiY = 220
        val width = 220
        val height = 180
        val expected = oracle(coordinates, roiX, roiY, width, height, replicate = false)
        val actual = gpuProtection(coordinates, roiX, roiY, width, height)

        val maxDiff = maxDiff(expected, actual)
        assertTrue("clipped ROI max diff $maxDiff > 0.01", maxDiff <= 0.01f)
        assertTrue("fixture must be clipped at ROI edge", expected.any { it > 0.9f })

        val replicate = oracle(coordinates, roiX, roiY, width, height, replicate = true)
        assertTrue(
            "CLIPPED_COUNT must differ from REPLICATE at ROI edge",
            maxDiff(expected, replicate) > 0.01f,
        )
    }

    private fun gpuProtection(
        coordinates: FloatArray,
        roiX: Int,
        roiY: Int,
        width: Int,
        height: Int,
    ): FloatArray =
        GpuThread.open().use { thread ->
            thread.submit { gpu ->
                val session = GpuSession(gpu, TexturePool(96L * 1024 * 1024), ProgramCache.assets(InstrumentationRegistry.getInstrumentation().context.assets))
                val texture =
                    ProtectMapStage.build(
                        session = session,
                        programs = session.programs,
                        version = ProtectMapStage.PROGRAM_VERSION,
                        roiX = roiX,
                        roiY = roiY,
                        roiWidth = width,
                        roiHeight = height,
                        imageWidth = imageWidth,
                        imageHeight = imageHeight,
                        coordinates = coordinates,
                        isCurrent = { true },
                    )
                val floats: FloatArray =
                    try {
                        Readback.floats(session, texture, { true })
                    } finally {
                        session.release(texture)
                    }
                FloatArray(width * height) { floats[it * 4] }
            }
        }

    private fun oracle(
        coordinates: FloatArray,
        roiX: Int,
        roiY: Int,
        width: Int,
        height: Int,
        replicate: Boolean,
    ): FloatArray {
        val vertices = LegacyProtectMapStage.regionVertices(coordinates, imageWidth, imageHeight, roiX, roiY)
        val radius = LegacyProtectMapStage.blurRadius(coordinates, imageWidth, roiX)
        val hard = FloatArray(width * height)
        for (poly in vertices) {
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            for (k in 0 until poly.size / 2) {
                minX = min(minX, poly[k * 2])
                minY = min(minY, poly[k * 2 + 1])
                maxX = max(maxX, poly[k * 2])
                maxY = max(maxY, poly[k * 2 + 1])
            }
            val x0 = max(0, floor(minX).toInt())
            val y0 = max(0, floor(minY).toInt())
            val x1 = min(width - 1, ceil(maxX).toInt())
            val y1 = min(height - 1, ceil(maxY).toInt())
            for (y in y0..y1) {
                for (x in x0..x1) {
                    if (pointInPoly(x.toFloat(), y.toFloat(), poly)) hard[y * width + x] = 1f
                }
            }
        }
        val horizontal = blurAxis(hard, width, height, radius, horizontal = true, replicate = replicate)
        val soft = blurAxis(horizontal, width, height, radius, horizontal = false, replicate = replicate)
        return FloatArray(width * height) { max(hard[it], soft[it]) }
    }

    private fun pointInPoly(
        px: Float,
        py: Float,
        poly: FloatArray,
    ): Boolean {
        var inside = false
        val n = poly.size / 2
        var j = n - 1
        for (i in 0 until n) {
            val xi = poly[i * 2]
            val yi = poly[i * 2 + 1]
            val xj = poly[j * 2]
            val yj = poly[j * 2 + 1]
            if ((yi > py) != (yj > py) && px < (xj - xi) * (py - yi) / (yj - yi + 1e-9f) + xi) {
                inside = !inside
            }
            j = i
        }
        return inside
    }

    private fun blurAxis(
        src: FloatArray,
        width: Int,
        height: Int,
        radius: Int,
        horizontal: Boolean,
        replicate: Boolean,
    ): FloatArray {
        val dst = FloatArray(width * height)
        if (replicate) {
            val limit = if (horizontal) width else height
            for (y in 0 until height) {
                for (x in 0 until width) {
                    var sum = 0.0
                    for (t in -radius..radius) {
                        val i = ((if (horizontal) x else y) + t).coerceIn(0, limit - 1)
                        sum += src[if (horizontal) y * width + i else i * width + x]
                    }
                    dst[y * width + x] = (sum / (2 * radius + 1)).toFloat()
                }
            }
            return dst
        }
        if (horizontal) {
            for (y in 0 until height) {
                var sum = 0.0
                var count = 0
                for (i in 0..radius) {
                    if (i < width) {
                        sum += src[y * width + i]
                        count += 1
                    }
                }
                for (x in 0 until width) {
                    dst[y * width + x] = (sum / count).toFloat()
                    val add = x + radius + 1
                    val sub = x - radius
                    if (add < width) {
                        sum += src[y * width + add]
                        count += 1
                    }
                    if (sub >= 0) {
                        sum -= src[y * width + sub]
                        count -= 1
                    }
                }
            }
        } else {
            for (x in 0 until width) {
                var sum = 0.0
                var count = 0
                for (i in 0..radius) {
                    if (i < height) {
                        sum += src[i * width + x]
                        count += 1
                    }
                }
                for (y in 0 until height) {
                    dst[y * width + x] = (sum / count).toFloat()
                    val add = y + radius + 1
                    val sub = y - radius
                    if (add < height) {
                        sum += src[add * width + x]
                        count += 1
                    }
                    if (sub >= 0) {
                        sum -= src[sub * width + x]
                        count -= 1
                    }
                }
            }
        }
        return dst
    }

    private fun maxDiff(
        a: FloatArray,
        b: FloatArray,
    ): Float {
        var diff = 0f
        for (i in a.indices) diff = max(diff, abs(a[i] - b[i]))
        return diff
    }

    private fun mesh(): FaceMesh {
        val c = FloatArray(FaceMesh.POINTS * 3)
        for (i in c.indices step 3) {
            c[i] = 0.5f
            c[i + 1] = 0.5f
        }
        FACE_OVAL.forEachIndexed { k, index ->
            val angle = 2.0 * PI * k / FACE_OVAL.size
            c[index * 3] = (0.5 + 0.22 * cos(angle)).toFloat()
            c[index * 3 + 1] = (0.45 + 0.27 * sin(angle)).toFloat()
        }
        cluster(c, LEFT_EYE, 0.42f, 0.455f, 0.030f, 0.012f)
        cluster(c, RIGHT_EYE, 0.58f, 0.455f, 0.030f, 0.012f)
        cluster(c, LEFT_BROW, 0.42f, 0.415f, 0.035f, 0.008f)
        cluster(c, RIGHT_BROW, 0.58f, 0.415f, 0.035f, 0.008f)
        cluster(c, OUTER_LIP, 0.50f, 0.55f, 0.055f, 0.022f)
        cluster(c, INNER_LIP, 0.50f, 0.55f, 0.030f, 0.010f)
        return FaceMesh(c)
    }

    private fun cluster(
        c: FloatArray,
        indices: IntArray,
        cx: Float,
        cy: Float,
        rx: Float,
        ry: Float,
    ) {
        indices.forEachIndexed { k, index ->
            val angle = 2.0 * PI * k / indices.size
            c[index * 3] = (cx + rx * cos(angle)).toFloat()
            c[index * 3 + 1] = (cy + ry * sin(angle)).toFloat()
        }
    }

    private companion object {
        val FACE_OVAL =
            intArrayOf(
                10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288,
                397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136,
                172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109,
            )
        val LEFT_EYE = intArrayOf(33, 160, 158, 133, 153, 144)
        val RIGHT_EYE = intArrayOf(362, 385, 387, 263, 373, 380)
        val LEFT_BROW = intArrayOf(70, 63, 105, 66, 107, 55, 65, 52, 53, 46)
        val RIGHT_BROW = intArrayOf(336, 296, 334, 293, 300, 276, 283, 282, 295, 285)
        val OUTER_LIP = intArrayOf(61, 40, 37, 0, 267, 270, 291, 321, 314, 17, 84, 91)
        val INNER_LIP = intArrayOf(98, 97, 2, 326, 327, 294, 278, 344, 440, 275, 4, 45, 220, 115, 48, 64)
    }
}
