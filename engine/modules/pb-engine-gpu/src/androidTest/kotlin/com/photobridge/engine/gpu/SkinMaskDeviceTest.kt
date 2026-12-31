package com.photobridge.engine.gpu

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.model.FaceMesh
import com.photobridge.engine.color.PortraitSkinMaskSource
import com.photobridge.engine.gpu.context.GpuThread
import com.photobridge.engine.gpu.readback.Readback
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TexturePool
import com.photobridge.engine.gpu.session.GpuSession
import com.photobridge.engine.gpu.stage.portrait.mask.SkinMaskStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class SkinMaskDeviceTest {
    private val budget = 64L * 1024 * 1024
    private val faceId = UUID.randomUUID().toString()

    @Test
    fun uploadedMaskMatchesCpuWeights() {
        val bitmap = sourceBitmap()
        val face = faceMesh()
        val segmentation = segmentation()
        val expected = PortraitSkinMaskSource.build(bitmap, face, segmentation, budget) { true }
        assertTrue("fixture must produce a non-trivial mask", expected.weights.any { it > 0.5f })

        val floats = onGpu { session, stage ->
            val texture = stage.upload(session, bitmap, "dev:mask:1", faceId, face, segmentation, budget) { true }
            try {
                Readback.floats(session, texture, { true })
            } finally {
                session.release(texture)
            }
        }
        assertEquals(expected.width * expected.height * 4, floats.size)
        var maxDiff = 0f
        for (i in expected.weights.indices) {
            maxDiff = maxOf(maxDiff, abs(expected.weights[i] - floats[i * 4]))
        }
        assertTrue("mask upload max diff $maxDiff exceeds half-float precision", maxDiff <= 0.001f)
    }

    @Test
    fun nativeCacheReusesWeightsAndResetsWithContext() {
        val bitmap = sourceBitmap()
        val face = faceMesh()
        val seg = segmentation()
        val stage = SkinMaskStage()
        try {
            onGpu<Unit> { session, _ ->
                session.release(stage.upload(session, bitmap, "native-cache", faceId, face, seg, budget) { true })
                session.release(stage.upload(session, bitmap, "native-cache", faceId, face, seg, 1) { true })
            }
            onGpu<Unit> { session, _ ->
                try {
                    session.release(stage.upload(session, bitmap, "native-cache", faceId, face, seg, 1) { true })
                    org.junit.Assert.fail("A new context must rebuild the mask")
                } catch (limit: com.photobridge.engine.color.PortraitSkinRangeLimit) {
                    assertEquals("PORTRAIT_SKIN_MASK_BUDGET", limit.code)
                }
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun secondUploadHitsMaskCache() {
        val bitmap = sourceBitmap()
        val face = faceMesh()
        val segmentation = segmentation()
        var builds = 0
        val counters = SkinMaskStage(
            build = { b, f, s, bytes, isCurrent ->
                builds += 1
                PortraitSkinMaskSource.build(b, f, s, bytes, isCurrent)
            },
        )
        onGpu<Unit> { session, _ ->
            repeat(2) {
                val texture = counters.upload(session, bitmap, "dev:mask:1", faceId, face, segmentation, budget) { true }
                session.release(texture)
            }
        }
        assertEquals("mask must be rebuilt only once", 1, builds)
    }

    @Test
    fun foreheadSkinAboveOvalIsIncludedWithoutLeakingToOtherFaces() {
        val mask = PortraitSkinMaskSource.build(sourceBitmap(), faceMesh(), foreheadSegmentation(), budget) { true }

        fun at(
            nx: Double,
            ny: Double,
        ): Float {
            val x = (nx * mask.width).toInt().coerceIn(0, mask.width - 1)
            val y = (ny * mask.height).toInt().coerceIn(0, mask.height - 1)
            return mask.weights[y * mask.width + x]
        }
        assertTrue("forehead above the oval must be covered", at(0.5, 0.13) > 0.5f)
        assertTrue("hair above the forehead must stay out", at(0.5, 0.05) < 0.05f)
        assertTrue("other face skin must stay isolated", at(0.93, 0.5) < 0.05f)
    }

    private fun foreheadSegmentation(): ColorMatchSegmentation {
        val width = 256
        val height = 256
        val classes = ByteArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val nx = (x + 0.5) / width
                val ny = (y + 0.5) / height
                val dx = (nx - 0.5) / 0.22
                val dy = (ny - 0.5) / 0.28
                val faceEllipse = dx * dx + dy * dy <= 1.0
                val forehead = nx in 0.40..0.60 && ny in 0.10..0.30
                val otherDx = nx - 0.93
                val otherDy = ny - 0.5
                classes[y * width + x] =
                    when {
                        faceEllipse || forehead -> 3
                        otherDx * otherDx + otherDy * otherDy <= 0.04 * 0.04 -> 3
                        ny < 0.08 -> 1
                        else -> 0
                    }
            }
        }
        return ColorMatchSegmentation("dev-forehead-seg-v1", width, height, classes)
    }

    private fun <T> onGpu(block: (GpuSession, SkinMaskStage) -> T): T =
        GpuThread.open().use { thread ->
            thread.submit { gpu ->
                val session = GpuSession(gpu, TexturePool(96L * 1024 * 1024), ProgramCache.assets(InstrumentationRegistry.getInstrumentation().context.assets))
                val stage = SkinMaskStage()
                block(session, stage)
            }
        }

    private fun sourceBitmap(): Bitmap {
        val bitmap = Bitmap.createBitmap(900, 1200, Bitmap.Config.ARGB_8888)
        val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader =
                    RadialGradient(
                        450f, 560f, 430f,
                        intArrayOf(Color.rgb(238, 198, 168), Color.rgb(88, 62, 48), Color.rgb(30, 24, 20)),
                        floatArrayOf(0f, 0.65f, 1f),
                        Shader.TileMode.CLAMP,
                    )
            }
        Canvas(bitmap).drawRect(0f, 0f, 900f, 1200f, paint)
        return bitmap
    }

    private fun faceMesh(): FaceMesh {
        val c = FloatArray(FaceMesh.POINTS * 3)
        for (i in c.indices step 3) {
            c[i] = 0.5f
            c[i + 1] = 0.5f
        }
        FACE_OVAL.forEachIndexed { k, index ->
            val angle = 2.0 * Math.PI * k / FACE_OVAL.size
            c[index * 3] = (0.5 + 0.22 * cos(angle)).toFloat()
            c[index * 3 + 1] = (0.45 + 0.27 * sin(angle)).toFloat()
        }
        c[152 * 3] = 0.5f
        c[152 * 3 + 1] = 0.72f
        return FaceMesh(c)
    }

    private fun segmentation(): ColorMatchSegmentation {
        val width = 256
        val height = 256
        val classes = ByteArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val dx = (x + 0.5 - 128) / 70.0
                val dy = (y + 0.5 - 128) / 95.0
                classes[y * width + x] = if (dx * dx + dy * dy <= 1.0) 3 else 0
            }
        }
        return ColorMatchSegmentation("dev-seg-v1", width, height, classes)
    }

    private companion object {
        val FACE_OVAL =
            intArrayOf(
                10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288,
                397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136,
                172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109,
            )
    }
}
