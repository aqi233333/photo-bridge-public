package com.photobridge.engine.gpu

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.photobridge.core.model.CubeLut
import com.photobridge.core.model.LutAsset
import com.photobridge.core.model.LutCodec
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.ToneCodec
import com.photobridge.core.model.ViewportCodec
import com.photobridge.core.model.ViewportSpec
import com.photobridge.core.render.BitmapFrame
import com.photobridge.core.render.RenderPurpose
import com.photobridge.core.render.RenderRequest
import com.photobridge.engine.jpeg.JpegBackend
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class UsmViewportDeviceTest {
    private lateinit var source: File
    private val opened = mutableListOf<GpuRenderBackend>()
    private val lutTable: CubeLut by lazy { buildLut(17) }

    private val resolver: (String, String) -> CubeLut = { _, _ -> lutTable }

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        source = File(context.cacheDir, "usm-viewport-1200x900.jpg")
        val bitmap = Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawRect(0f, 0f, 1200f, 900f, Paint().apply { color = Color.rgb(18, 28, 38) })
            drawRect(0f, 0f, 1200f, 900f, Paint().apply {
                shader = LinearGradient(0f, 0f, 1200f, 900f, Color.rgb(232, 126, 64), Color.rgb(44, 96, 206), Shader.TileMode.CLAMP)
            })
            drawCircle(600f, 450f, 220f, Paint().apply { color = Color.rgb(248, 238, 220) })
            drawRect(80f, 120f, 420f, 260f, Paint().apply { color = Color.rgb(60, 200, 120) })
        }
        source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 94, it) }
        bitmap.recycle()
    }

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        opened.clear()
        source.delete()
    }

    private fun backend(): GpuRenderBackend {
        val backend = GpuRenderBackend(JpegBackend(resolveLut = resolver), resolver, null, { "" }, assets(), GpuBackendConfig())
        opened.add(backend)
        return backend
    }

    private fun assets() = InstrumentationRegistry.getInstrumentation().targetContext.assets

    private fun assertParity(
        recipe: RecipeDocument,
        maxSide: Int = 1024,
        tolerance: Int = 1,
    ) {
        val request = RenderRequest(source, "dev:usmv:${recipe.hash}:$maxSide", recipe, maxSide, RenderPurpose.PREVIEW)
        val cpu = JpegBackend(resolveLut = resolver).render(request)
        val gpu = backend()
        val frame = gpu.render(request)
        assertEquals("route", GpuRoute.GPU, gpu.lastRoute)
        assertPixelsClose(cpu, frame, tolerance)
    }

    private fun tone(
        vararg entries: Pair<String, Double>,
    ): RecipeDocument {
        var document = RecipeDocument.empty()
        entries.forEach { (key, value) -> document = ToneCodec.update(document, key, value) }
        return document
    }

    private fun RecipeDocument.lut(amount: Double = 1.0): RecipeDocument {
        val asset = LutAsset(UUID.randomUUID().toString(), "test-17", "a".repeat(64), 17)
        val added = LutCodec.add(this, asset)
        val id = LutCodec.instances(added).last().instanceId
        return LutCodec.amount(added, id, amount)
    }

    @Test
    fun sharpenModerateMatchesCpu() {
        assertParity(tone("sharpen" to 30.0))
    }

    @Test
    fun sharpenMaxMatchesCpu() {
        assertParity(tone("sharpen" to 100.0))
    }

    @Test
    fun sharpenUpperRangeMatchesCpu() {
        assertParity(tone("sharpen" to 200.0), tolerance = 2)
    }

    @Test
    fun sharpenRunsBeforeLut() {
        assertParity(tone("sharpen" to 45.0, "exposure" to 0.3).lut(0.9), tolerance = 2)
    }

    @Test
    fun viewportTurnsAndFlipsMatchCpu() {
        for (turns in 0..3) {
            for (flipH in listOf(false, true)) {
                for (flipV in listOf(false, true)) {
                    val spec = ViewportSpec(turns = turns, flipH = flipH, flipV = flipV)
                    assertParity(ViewportCodec.update(tone("contrast" to 15.0), spec), 700)
                }
            }
        }
    }

    @Test
    fun viewportCropMatchesCpu() {
        val spec = ViewportSpec(turns = 1, flipH = true, left = 0.1, top = 0.2, right = 0.9, bottom = 0.8)
        assertParity(ViewportCodec.update(RecipeDocument.empty(), spec), 0)
    }

    @Test
    fun viewportCropWithScaleStaysCloseToCpu() {
        val spec = ViewportSpec(turns = 1, flipH = true, left = 0.1, top = 0.2, right = 0.9, bottom = 0.8)
        assertParity(ViewportCodec.update(RecipeDocument.empty(), spec), 640, tolerance = 8)
    }

    @Test
    fun viewportWithFullChainMatchesCpu() {
        val spec = ViewportSpec(turns = 3, flipV = true, left = 0.05, top = 0.1, right = 0.95, bottom = 0.85)
        val recipe =
            ViewportCodec.update(
                tone(
                    "exposure" to 0.25,
                    "contrast" to 20.0,
                    "saturation" to 1.2,
                    "sharpen" to 35.0,
                ).lut(0.75),
                spec,
            )
        assertParity(recipe, 800, tolerance = 8)
    }

    private fun buildLut(n: Int): CubeLut {
        val step = 1f / (n - 1)
        val samples = FloatArray(n * n * n * 3)
        var o = 0
        for (bi in 0 until n) {
            for (gi in 0 until n) {
                for (ri in 0 until n) {
                    val r = ri * step
                    val g = gi * step
                    val b = bi * step
                    samples[o++] = 1f - r * r
                    samples[o++] = 0.2f + 0.7f * g
                    samples[o++] = b
                }
            }
        }
        return CubeLut.fromSamples(n, samples)
    }

    private fun assertPixelsClose(
        expected: BitmapFrame,
        actual: BitmapFrame,
        tolerance: Int,
    ) {
        val width = expected.bitmap.width
        val height = expected.bitmap.height
        assertEquals(width, actual.bitmap.width)
        assertEquals(height, actual.bitmap.height)
        val a = IntArray(width * height)
        val b = IntArray(width * height)
        expected.bitmap.getPixels(a, 0, width, 0, 0, width, height)
        actual.bitmap.getPixels(b, 0, width, 0, 0, width, height)
        var maxDiff = 0
        var worst = -1
        for (index in a.indices) {
            for (shift in intArrayOf(0, 8, 16, 24)) {
                val diff = kotlin.math.abs(((a[index] ushr shift) and 0xFF) - ((b[index] ushr shift) and 0xFF))
                if (diff > maxDiff) {
                    maxDiff = diff
                    worst = index
                }
            }
        }
        assertTrue("max channel diff $maxDiff > $tolerance (pixel $worst)", maxDiff <= tolerance)
    }
}
