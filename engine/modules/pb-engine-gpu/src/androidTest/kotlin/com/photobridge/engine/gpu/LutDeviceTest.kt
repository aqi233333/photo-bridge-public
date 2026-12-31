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
import com.photobridge.core.model.CubeLut
import com.photobridge.core.model.LutAsset
import com.photobridge.core.model.LutCodec
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.ToneCodec
import com.photobridge.core.render.BitmapFrame
import com.photobridge.core.render.RenderLimit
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
class LutDeviceTest {
    private lateinit var source: File
    private lateinit var bench: File
    private val opened = mutableListOf<GpuRenderBackend>()
    private val assets = LinkedHashMap<String, CubeLut>()

    private val resolver: (String, String) -> CubeLut = { _, hash ->
        assets[hash] ?: throw IllegalStateException("missing LUT $hash")
    }

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        source = File(context.cacheDir, "lut-1200x900.jpg")
        val bitmap = Bitmap.createBitmap(1200, 900, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawRect(0f, 0f, 1200f, 900f, Paint().apply { color = Color.rgb(18, 28, 38) })
            drawRect(0f, 0f, 1200f, 900f, Paint().apply {
                shader = LinearGradient(0f, 0f, 1200f, 900f, Color.rgb(232, 126, 64), Color.rgb(44, 96, 206), Shader.TileMode.CLAMP)
            })
            drawCircle(600f, 450f, 220f, Paint().apply { color = Color.rgb(248, 238, 220) })
        }
        source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 94, it) }
        bitmap.recycle()

        bench = File(context.cacheDir, "lut-2048x1536.jpg")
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
        bench.delete()
    }

    private fun backend(): GpuRenderBackend {
        val backend = GpuRenderBackend(JpegBackend(resolveLut = resolver), resolver, null, { "" }, assetManager(), GpuBackendConfig())
        opened.add(backend)
        return backend
    }

    private fun assetManager(): AssetManager = InstrumentationRegistry.getInstrumentation().targetContext.assets

    private fun cpuBackend() = JpegBackend(resolveLut = resolver)

    private fun register(
        table: CubeLut,
        name: String,
    ): LutAsset {
        val hash = UUID.randomUUID().toString().replace("-", "").repeat(2)
        assets[hash] = table
        return LutAsset(UUID.randomUUID().toString(), name, hash, table.size)
    }

    private fun RecipeDocument.lut(
        table: CubeLut,
        amount: Double = 1.0,
    ): RecipeDocument {
        val added = LutCodec.add(this, register(table, "test-${table.size}"))
        val id = LutCodec.instances(added).last().instanceId
        return LutCodec.amount(added, id, amount)
    }

    private fun tone(
        vararg entries: Pair<String, Double>,
    ): RecipeDocument {
        var document = RecipeDocument.empty()
        entries.forEach { (key, value) -> document = ToneCodec.update(document, key, value) }
        return document
    }

    private fun assertParity(
        sourceFile: File,
        recipe: RecipeDocument,
        maxSide: Int = 1024,
    ) {
        val request = RenderRequest(sourceFile, "dev:lut:${sourceFile.length()}:${recipe.hash}:$maxSide", recipe, maxSide, RenderPurpose.PREVIEW)
        val cpu = cpuBackend().render(request)
        val gpu = backend()
        val frame = gpu.render(request)
        assertEquals("route", GpuRoute.GPU, gpu.lastRoute)
        assertPixelsClose(cpu, frame, 1)
    }

    @Test
    fun identityN2MatchesCpu() {
        assertParity(source, RecipeDocument.empty().lut(identity(2)))
    }

    @Test
    fun invertN17MatchesCpu() {
        assertParity(source, RecipeDocument.empty().lut(invert(17)))
    }

    @Test
    fun nonlinearN33WithAmountMatchesCpu() {
        assertParity(source, RecipeDocument.empty().lut(nonlinear(33), amount = 0.65))
    }

    @Test
    fun maxSizeN65MatchesCpu() {
        assertParity(source, RecipeDocument.empty().lut(nonlinear(65)))
    }

    @Test
    fun zeroAmountIsNoOpMatchesCpu() {
        assertParity(source, RecipeDocument.empty().lut(invert(33), amount = 0.0))
    }

    @Test
    fun twoInstancesApplyInNodeOrder() {
        assertParity(
            source,
            RecipeDocument.empty()
                .lut(invert(17))
                .lut(swapRedBlue(17), amount = 0.8),
        )
    }

    @Test
    fun lutRunsAfterToneMatchesCpu() {
        assertParity(
            source,
            tone(
                "exposure" to 0.5,
                "contrast" to 25.0,
                "saturation" to 1.25,
                "vibrance" to 35.0,
            ).lut(nonlinear(33), amount = 0.85),
        )
    }

    @Test
    fun missingAssetFailsWithLimit() {
        val recipe = RecipeDocument.empty().lut(identity(17))
        assets.clear()
        var cpuCode: String? = null
        var gpuCode: String? = null
        try {
            cpuBackend().render(RenderRequest(source, "dev:lut:missing-cpu", recipe, 1024, RenderPurpose.PREVIEW))
        } catch (limit: RenderLimit) {
            cpuCode = limit.code
        }
        try {
            backend().render(RenderRequest(source, "dev:lut:missing-gpu", recipe, 1024, RenderPurpose.PREVIEW))
        } catch (limit: RenderLimit) {
            gpuCode = limit.code
        }
        assertEquals("ASSET_MISSING_OR_INVALID", cpuCode)
        assertEquals(cpuCode, gpuCode)
    }

    @Test
    fun singleLutTimingAtLargeSize() {
        val withLut =
            RenderRequest(
                bench,
                "dev:lut:timing-with:${bench.length()}",
                tone("contrast" to 20.0, "shadows" to 30.0).lut(identity(33)),
                2048,
                RenderPurpose.PREVIEW,
            )
        val without =
            RenderRequest(
                bench,
                "dev:lut:timing-without:${bench.length()}",
                tone("contrast" to 20.0, "shadows" to 30.0),
                2048,
                RenderPurpose.PREVIEW,
            )
        val gpu = backend()
        gpu.measureStageChainForTest = true
        gpu.render(withLut)
        gpu.render(without)
        val base = bestStageNanos(gpu, without)
        val lut = bestStageNanos(gpu, withLut)
        assertEquals(GpuRoute.GPU, gpu.lastRoute)
        val delta = (lut - base) / 1_000_000.0
        Log.i("LutBench", "2048x1536 single LUT base=${base / 1_000_000.0}ms with=${lut / 1_000_000.0}ms delta=$delta ms")
        assertTrue("single LUT took $delta ms", delta <= 8.0)
    }

    private fun bestStageNanos(
        gpu: GpuRenderBackend,
        request: RenderRequest,
    ): Long {
        var best = Long.MAX_VALUE
        repeat(5) {
            gpu.render(request)
            best = minOf(best, gpu.lastStageChainNanos)
        }
        return best
    }

    private fun identity(n: Int): CubeLut = build(n) { r, g, b -> floatArrayOf(r, g, b) }

    private fun invert(n: Int): CubeLut =
        build(n) { r, g, b -> floatArrayOf(1f - r, 1f - g, 1f - b) }

    private fun swapRedBlue(n: Int): CubeLut = build(n) { r, g, b -> floatArrayOf(b, g, r) }

    private fun nonlinear(n: Int): CubeLut =
        build(n) { r, g, b -> floatArrayOf(r * r * (3f - 2f * r), 0.15f + 0.8f * g, 1f - b * b) }

    private fun build(
        n: Int,
        f: (Float, Float, Float) -> FloatArray,
    ): CubeLut {
        val step = 1f / (n - 1)
        val samples = FloatArray(n * n * n * 3)
        var o = 0
        for (bi in 0 until n) {
            for (gi in 0 until n) {
                for (ri in 0 until n) {
                    val rgb = f(ri * step, gi * step, bi * step)
                    samples[o++] = rgb[0]
                    samples[o++] = rgb[1]
                    samples[o++] = rgb[2]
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
