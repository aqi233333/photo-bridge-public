package com.photobridge.engine.gpu

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.photobridge.core.model.ExportSpec
import com.photobridge.core.model.MetadataPolicy
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.render.BitmapFrame
import com.photobridge.core.render.RenderPurpose
import com.photobridge.core.render.RenderRequest
import com.photobridge.data.export.JpegEncoder
import com.photobridge.data.export.PngEncoder
import com.photobridge.engine.jpeg.JpegBackend
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class GpuBackendDeviceTest {
    private lateinit var source: File
    private val recipe = RecipeDocument.empty()
    private val opened = mutableListOf<GpuRenderBackend>()

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        source = File(context.cacheDir, "gpu-backend-1600x1200.jpg")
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
    }

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        opened.clear()
        source.delete()
    }

    private fun request(
        maxSide: Int = 1024,
        purpose: RenderPurpose = RenderPurpose.PREVIEW,
    ) = RenderRequest(source, "dev:gpu:${source.length()}:$maxSide:$purpose", recipe, maxSide, purpose)

    private fun backend(
        config: GpuBackendConfig = GpuBackendConfig(),
        shaderAssets: AssetManager = InstrumentationRegistry.getInstrumentation().targetContext.assets,
    ): GpuRenderBackend {
        val backend = GpuRenderBackend(JpegBackend(), null, null, { "" }, shaderAssets, config)
        opened.add(backend)
        return backend
    }

    @Test
    fun disabledBackendMatchesCpu() {
        val request = request()
        val cpu = JpegBackend().render(request)
        val gpu = backend(GpuBackendConfig(enabled = false))
        val frame = gpu.render(request)
        assertEquals(GpuRoute.FALLBACK_DISABLED, gpu.lastRoute)
        assertEquals(1024, request.maxSide)
        assertPixelsEqual(cpu, frame, 0)
    }

    @Test
    fun fixedOutputAlwaysCpu() {
        val request = request(purpose = RenderPurpose.FIXED_OUTPUT)
        val gpu = backend()
        val frame = gpu.render(request)
        assertEquals(GpuRoute.FALLBACK_DISABLED, gpu.lastRoute)
        assertEquals(GpuRoute.FALLBACK_DISABLED, gpu.advise(request).route)
        assertPixelsEqual(JpegBackend().render(request), frame, 0)
    }

    @Test
    fun gpuOnlyRendersJpegPreviewAndFixedOutput() {
        val gpu = GpuRenderBackend(null, null, null, { "" },
            InstrumentationRegistry.getInstrumentation().targetContext.assets).also { opened += it }
        for (purpose in listOf(RenderPurpose.PREVIEW, RenderPurpose.FIXED_OUTPUT)) {
            val request = request(purpose = purpose)
            val frame = gpu.render(request)
            try {
                assertEquals(GpuRoute.GPU, gpu.lastRoute)
                assertEquals(1024, frame.bitmap.width)
                assertEquals(purpose == RenderPurpose.PREVIEW, frame.approximate)
            } finally {
                frame.bitmap.recycle()
            }
        }
    }

    @Test
    fun gpuOnlyExportsTransparentPngAndFlattensJpegAgainstBackground() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val input = File(context.cacheDir, "gpu-alpha-input.png")
        val png = File(context.cacheDir, "gpu-alpha-output.png")
        val jpeg = File(context.cacheDir, "gpu-alpha-output.jpg")
        val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.argb(128, 200, 20, 40))
            input.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val gpu = GpuRenderBackend(null, null, null, { "" }, context.assets).also { opened += it }
            val request = RenderRequest(input, "gpu-alpha", recipe, 0, RenderPurpose.FIXED_OUTPUT)
            val rendered = gpu.render(request)
            try {
                assertEquals(GpuRoute.GPU, gpu.lastRoute)
                assertFalse(rendered.bitmap.isPremultiplied)
                PngEncoder().write(rendered, input, ExportSpec.png(0), png) { true }
                JpegEncoder().write(rendered, input, ExportSpec(0, 100, Color.WHITE, MetadataPolicy.NONE), jpeg) { true }
            } finally {
                rendered.bitmap.recycle()
            }
            val decodedPng = BitmapFactory.decodeFile(png.path)
            val decodedJpeg = BitmapFactory.decodeFile(jpeg.path)
            try {
                assertEquals(128, Color.alpha(decodedPng.getPixel(15, 10)))
                val baked = decodedJpeg.getPixel(15, 10)
                assertTrue(kotlin.math.abs(Color.red(baked) - 227) <= 3)
                assertTrue(kotlin.math.abs(Color.green(baked) - 137) <= 3)
                assertTrue(kotlin.math.abs(Color.blue(baked) - 147) <= 3)
            } finally {
                decodedJpeg.recycle()
                decodedPng.recycle()
            }
        } finally {
            bitmap.recycle()
            listOf(input, png, jpeg).forEach { it.delete() }
        }
    }

    @Test
    fun budgetPrecheckFallsBackWithCpuPixels() {
        val request = request()
        val cpu = JpegBackend().render(request)
        val gpu = backend(GpuBackendConfig(gpuBudgetBytes = 1))
        val frame = gpu.render(request)
        assertEquals(GpuRoute.FALLBACK_BUDGET, gpu.lastRoute)
        assertPixelsEqual(cpu, frame, 0)
        assertEquals(GpuRoute.FALLBACK_BUDGET, gpu.advise(request).route)
    }

    @Test
    fun injectedShaderFailureFallsBackAndCountsTowardBreaker() {
        val request = request()
        val cpu = JpegBackend().render(request)
        val gpu = backend(GpuBackendConfig(failureCircuitBreaker = 1))
        gpu.advise(request)
        gpu.failNextGpuForTest = GpuFailure(GpuFailure.Code.SHADER_COMPILE, "injected")
        val frame = gpu.render(request)
        assertEquals(GpuRoute.FALLBACK_ERROR, gpu.lastRoute)
        assertPixelsEqual(cpu, frame, 0)

        val second = gpu.render(request)
        assertEquals(GpuRoute.FALLBACK_DISABLED, gpu.lastRoute)
        assertPixelsEqual(cpu, second, 0)
        gpu.resetCircuitBreaker()
        assertEquals(GpuRoute.GPU, gpu.advise(request).route)
    }

    @Test
    fun injectedContextLossFallsBackThenRecovers() {
        val request = request()
        val cpu = JpegBackend().render(request)
        val gpu = backend()
        gpu.advise(request)
        gpu.failNextGpuForTest = GpuFailure(GpuFailure.Code.CONTEXT_LOST, "injected")
        val fallback = gpu.render(request)
        assertEquals(GpuRoute.FALLBACK_CONTEXT_LOST, gpu.lastRoute)
        assertPixelsEqual(cpu, fallback, 0)

        val recovered = gpu.render(request)
        assertEquals(GpuRoute.GPU, gpu.lastRoute)
        assertPixelsEqual(cpu, recovered, 1)
    }

    @Test
    fun passthroughGpuMatchesCpuWithinOneLevel() {
        val request = request()
        val cpu = JpegBackend().render(request)
        val gpu = backend()
        val frame = gpu.render(request)
        assertEquals(GpuRoute.GPU, gpu.lastRoute)
        assertEquals(GpuRoute.GPU, gpu.advise(request).route)
        assertEquals(cpu.bitmap.width, frame.bitmap.width)
        assertEquals(cpu.bitmap.height, frame.bitmap.height)
        assertEquals(1024, frame.maxSide)
        assertFalse(frame.bitmap.isMutable)
        assertPixelsEqual(cpu, frame, 1)
    }

    private fun assertPixelsEqual(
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
        for (index in a.indices) {
            for (shift in intArrayOf(0, 8, 16, 24)) {
                val diff = kotlin.math.abs(((a[index] ushr shift) and 0xFF) - ((b[index] ushr shift) and 0xFF))
                if (diff > maxDiff) maxDiff = diff
            }
        }
        assertTrue("max channel diff $maxDiff > $tolerance", maxDiff <= tolerance)
    }
}
