package com.photobridge.engine.jpeg

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.model.FaceMesh
import com.photobridge.core.model.PortraitSkinParameters
import com.photobridge.core.model.RecipeDocument
import com.photobridge.engine.color.NativePortraitSkin
import com.photobridge.engine.color.PortraitSkinLimit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class EngineDeviceTest {
    @Test
    fun renders2kJpegWithPlanGeometry() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "pb2k.jpg")
        val source = Bitmap.createBitmap(2560, 1440, Bitmap.Config.ARGB_8888)
        Canvas(source).drawColor(Color.rgb(96, 128, 64))
        FileOutputStream(file).use { source.compress(Bitmap.CompressFormat.JPEG, 100, it) }
        source.recycle()

        val frame = JpegBackend().render(file, "rev-1", RecipeDocument.empty(), 0) { true }
        try {
            assertEquals(2560, frame.bitmap.width)
            assertEquals(1440, frame.bitmap.height)
            assertFalse(frame.bitmap.isMutable)
            val geometry = checkNotNull(frame.geometry) { "geometry must be available for a 2K JPEG" }
            assertEquals(frame.bitmap.width, geometry.output.width)
            assertEquals(frame.bitmap.height, geometry.output.height)
            assertEquals("rev-1", geometry.identity.sourceRevision)
            val pixel = frame.bitmap.getPixel(1280, 720)
            assertTrue(abs(Color.red(pixel) - 96) <= 8)
            assertTrue(abs(Color.green(pixel) - 128) <= 8)
            assertTrue(abs(Color.blue(pixel) - 64) <= 8)
        } finally {
            frame.bitmap.recycle()
        }
    }

    @Test
    fun skinBudgetUsesFaceRoiInsteadOfFullFrame() {
        val roi = NativePortraitSkin.workingBytes(2560, 1440, faceMesh(), skinSegmentation())
        val full = NativePortraitSkin.workingBytes(2560, 1440)
        assertTrue("ROI estimate must be positive", roi > 0)
        assertTrue("ROI estimate $roi must stay below the full-frame bound $full", roi < full)
        assertTrue("ROI estimate $roi must stay well below the flat bound $full", roi < full * 9 / 10)
    }

    @Test
    fun skinRejectsBeforeAllocatingWhenBudgetIsTooSmall() {
        val bitmap = Bitmap.createBitmap(2560, 1440, Bitmap.Config.ARGB_8888)
        try {
            NativePortraitSkin.applyToPrivate(
                bitmap,
                faceMesh(),
                skinSegmentation(),
                PortraitSkinParameters(smooth = 0.5),
                64L * 1024 * 1024,
                null,
            ) { true }
            fail("A 64MB budget must reject a 2K skin pass")
        } catch (e: PortraitSkinLimit) {
            assertEquals("MEMORY_BUDGET_EXCEEDED", e.code)
        } finally {
            bitmap.recycle()
        }
    }

    private fun faceMesh(): FaceMesh {
        val xyz =
            FloatArray(FaceMesh.POINTS * 3) { i ->
                val point = i / 3
                when (i % 3) {
                    0 -> 0.35f + 0.3f * (point % 10) / 9f
                    1 -> 0.30f + 0.4f * (point / 10 % 10) / 9f
                    else -> 0f
                }
            }
        return FaceMesh(xyz)
    }

    private fun skinSegmentation(): ColorMatchSegmentation {
        val size = 256
        val classes =
            ByteArray(size * size) { i ->
                val x = i % size
                val y = i / size
                if (x in 70..185 && y in 60..200) 2 else 0
            }
        return ColorMatchSegmentation("test-seg-v1", size, size, classes)
    }
}
