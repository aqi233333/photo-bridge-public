package com.photobridge.engine.gpu

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.ToneCodec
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

@RunWith(AndroidJUnit4::class)
class ToneChainDeviceTest {
    private lateinit var source: File
    private lateinit var hazy: File
    private lateinit var bench: File
    private val opened = mutableListOf<GpuRenderBackend>()

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        source = File(context.cacheDir, "tone-chain-1600x1200.jpg")
        val bitmap = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawRect(0f, 0f, 1600f, 1200f, Paint().apply { color = Color.rgb(20, 30, 40) })
            drawRect(0f, 0f, 1600f, 1200f, Paint().apply {
                shader = LinearGradient(0f, 0f, 1600f, 1200f, Color.rgb(230, 120, 60), Color.rgb(40, 90, 200), Shader.TileMode.CLAMP)
            })
            drawCircle(800f, 600f, 300f, Paint().apply { color = Color.rgb(250, 240, 220) })
        }
        source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 94, it) }
        bitmap.recycle()

        hazy = File(context.cacheDir, "tone-chain-hazy.jpg")
        val haze = Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888)
        Canvas(haze).apply {
            drawRect(0f, 0f, 1200f, 900f, Paint().apply { color = Color.rgb(205, 214, 224) })
            drawRect(0f, 250f, 1200f, 650f, Paint().apply {
                shader = LinearGradient(0f, 0f, 1200f, 0f, Color.rgb(185, 196, 208), Color.rgb(226, 233, 240), Shader.TileMode.CLAMP)
            })
        }
        hazy.outputStream().use { haze.compress(Bitmap.CompressFormat.JPEG, 94, it) }
        haze.recycle()

        bench = File(context.cacheDir, "tone-chain-2048x1536.jpg")
        val big = Bitmap.createBitmap(2048, 1536, Bitmap.Config.ARGB_8888)
        Canvas(big).apply {
            drawRect(0f, 0f, 2048f, 1536f, Paint().apply { color = Color.rgb(24, 34, 44) })
            drawRect(0f, 0f, 2048f, 1536f, Paint().apply {
                shader = LinearGradient(0f, 0f, 2048f, 1536f, Color.rgb(235, 130, 70), Color.rgb(45, 95, 205), Shader.TileMode.CLAMP)
            })
            drawCircle(1024f, 768f, 380f, Paint().apply { color = Color.rgb(252, 242, 224) })
        }
        bench.outputStream().use { big.compress(Bitmap.CompressFormat.JPEG, 94, it) }
        big.recycle()
    }

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        opened.clear()
        source.delete()
        hazy.delete()
        bench.delete()
    }

    private fun backend(
        config: GpuBackendConfig = GpuBackendConfig(),
        shaderAssets: AssetManager = InstrumentationRegistry.getInstrumentation().targetContext.assets,
    ): GpuRenderBackend {
        val backend = GpuRenderBackend(JpegBackend(), null, null, { "" }, shaderAssets, config)
        opened.add(backend)
        return backend
    }

    private fun recipe(
        vararg entries: Pair<String, Double>,
        hsl: List<Double>? = null,
    ): RecipeDocument {
        var document = RecipeDocument.empty()
        entries.forEach { (key, value) -> document = ToneCodec.update(document, key, value) }
        if (hsl != null) document = ToneCodec.updateHsl(document, hsl)
        return document
    }

    private fun assertParity(
        sourceFile: File,
        recipe: RecipeDocument,
        maxSide: Int = 1024,
    ) {
        val request = RenderRequest(sourceFile, "dev:tone:${sourceFile.length()}:${recipe.hash}:$maxSide", recipe, maxSide, RenderPurpose.PREVIEW)
        val cpu = JpegBackend().render(request)
        val gpu = backend()
        val frame = gpu.render(request)
        assertEquals("route", GpuRoute.GPU, gpu.lastRoute)
        assertPixelsClose(cpu, frame, 1)
    }

    @Test
    fun basicToneMatchesCpu() {
        assertParity(source, recipe(
            "exposure" to 0.7,
            "contrast" to 30.0,
            "temperature" to 25.0,
            "tint" to -10.0,
            "saturation" to 1.3,
            "vibrance" to 40.0,
            "fade" to 0.1,
            "vignette" to -30.0,
        ))
    }

    @Test
    fun levelsAndGammaMatchCpu() {
        assertParity(source, recipe(
            "blackPoint" to 0.06,
            "whitePoint" to 0.94,
            "gamma" to 1.3,
            "monochrome" to 0.0,
        ))
    }

    @Test
    fun monochromeSkipsColourControls() {
        assertParity(source, recipe(
            "monochrome" to 1.0,
            "saturation" to 1.6,
            "vibrance" to 80.0,
            "contrast" to 20.0,
        ))
    }

    @Test
    fun hslBandsMatchCpu() {
        val hsl = MutableList(24) { 0.0 }
        hsl[0] = 40.0
        hsl[1] = 30.0
        hsl[2] = -20.0
        hsl[6] = -25.0
        hsl[7] = 55.0
        hsl[15] = 35.0
        hsl[16] = -40.0
        hsl[17] = 20.0
        assertParity(source, recipe("contrast" to 10.0, hsl = hsl))
    }

    @Test
    fun denoiseMatchesCpu() {
        assertParity(source, recipe("denoise" to 70.0, "exposure" to 0.2))
    }

    @Test
    fun dehazeMatchesCpu() {
        assertParity(hazy, recipe("dehaze" to 80.0))
    }

    @Test
    fun localToneAndLightLiftMatchCpu() {
        assertParity(source, recipe(
            "shadows" to 60.0,
            "highlights" to -40.0,
            "clarity" to 30.0,
            "lightLift" to 70.0,
        ))
    }

    @Test
    fun fullChainMatchesCpu() {
        assertParity(source, recipe(
            "exposure" to 0.4,
            "contrast" to 25.0,
            "saturation" to 1.2,
            "vibrance" to 30.0,
            "shadows" to 35.0,
            "highlights" to -25.0,
            "clarity" to 20.0,
            "denoise" to 40.0,
            "vignette" to 25.0,
            "fade" to 0.05,
        ))
    }

    @Test
    fun sharpenMatchesCpuBeforeLut() {
        assertParity(source, recipe("sharpen" to 50.0))
    }

    @Test
    fun fullChainTimingAtLargeSize() {
        val request = RenderRequest(
            bench,
            "dev:tone:bench:${bench.length()}",
            recipe(
                "exposure" to 0.3,
                "contrast" to 20.0,
                "shadows" to 40.0,
                "highlights" to -30.0,
                "clarity" to 25.0,
                "denoise" to 30.0,
                "vignette" to 20.0,
            ),
            2048,
            RenderPurpose.PREVIEW,
        )
        val gpu = backend()
        gpu.render(request)
        var best = Long.MAX_VALUE
        repeat(3) {
            val start = System.nanoTime()
            gpu.render(request)
            best = minOf(best, (System.nanoTime() - start) / 1_000_000)
        }
        assertEquals(GpuRoute.GPU, gpu.lastRoute)
        assertEquals(2048, gpu.advise(request).requestedMaxSide)
        Log.i("ToneChainBench", "2048x1536 full tone chain best=${best}ms")
        assertTrue("chain took ${best}ms", best < 500)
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
