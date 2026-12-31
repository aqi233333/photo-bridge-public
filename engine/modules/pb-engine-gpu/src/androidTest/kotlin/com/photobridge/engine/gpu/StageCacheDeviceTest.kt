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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(AndroidJUnit4::class)
class StageCacheDeviceTest {
    private lateinit var source: File
    private lateinit var bench: File
    private val opened = mutableListOf<GpuRenderBackend>()
    private val luts = LinkedHashMap<String, CubeLut>()

    private val resolver: (String, String) -> CubeLut = { _, hash ->
        luts[hash] ?: throw IllegalStateException("missing LUT $hash")
    }

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        source = File(context.cacheDir, "stage-cache-800x600.jpg")
        val bitmap = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawRect(0f, 0f, 800f, 600f, Paint().apply { color = Color.rgb(20, 30, 40) })
            drawRect(0f, 0f, 800f, 600f, Paint().apply {
                shader = LinearGradient(0f, 0f, 800f, 600f, Color.rgb(230, 120, 60), Color.rgb(40, 90, 200), Shader.TileMode.CLAMP)
            })
            drawCircle(400f, 300f, 150f, Paint().apply { color = Color.rgb(250, 240, 220) })
        }
        source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 94, it) }
        bitmap.recycle()

        bench = File(context.cacheDir, "stage-cache-2048x1536.jpg")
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

    private fun backend(config: GpuBackendConfig = GpuBackendConfig()): GpuRenderBackend {
        val backend =
            GpuRenderBackend(
                JpegBackend(resolveLut = resolver),
                resolver,
                null,
                { "" },
                InstrumentationRegistry.getInstrumentation().targetContext.assets,
                config,
            )
        opened.add(backend)
        return backend
    }

    private fun tone(vararg entries: Pair<String, Double>): RecipeDocument {
        var document = RecipeDocument.empty()
        entries.forEach { (key, value) -> document = ToneCodec.update(document, key, value) }
        return document
    }

    private fun register(
        table: CubeLut,
        name: String,
    ): LutAsset {
        val hash = UUID.randomUUID().toString().replace("-", "").repeat(2)
        luts[hash] = table
        return LutAsset(UUID.randomUUID().toString(), name, hash, table.size)
    }

    private fun RecipeDocument.lut(
        table: CubeLut,
        amount: Double = 1.0,
    ): RecipeDocument {
        val added = LutCodec.add(this, register(table, "cache-${table.size}"))
        val id = LutCodec.instances(added).last().instanceId
        return LutCodec.amount(added, id, amount)
    }

    private fun request(
        recipe: RecipeDocument,
        file: File = source,
        maxSide: Int = 800,
        salt: String = "",
    ) = RenderRequest(file, "dev:cache:${file.length()}:$maxSide:$salt", recipe, maxSide, RenderPurpose.PREVIEW)

    private fun cacheOf(backend: GpuRenderBackend): com.photobridge.engine.gpu.session.StageCache {
        val cache = backend.stageCacheForTest()
        assertNotNull("stage cache exists after render", cache)
        return requireNotNull(cache)
    }

    @Test
    fun exposureChangeRecomputesDownstreamOnly() {
        val gpu = backend()
        gpu.render(request(tone("exposure" to 0.2, "contrast" to 15.0)))
        val cache = cacheOf(gpu)
        cache.resetStats()

        val second = request(tone("exposure" to 0.6, "contrast" to 15.0))
        val frame = gpu.render(second)
        val stats = cache.stats()
        assertEquals(1, stats.hits["S0.source"])
        assertEquals(0, stats.misses["S0.source"] ?: 0)
        assertEquals(1, stats.misses["S5.tone"])
        assertEquals(0, stats.hits["S5.tone"] ?: 0)
        assertTrue("only source+tone cached", cache.keys().map { it.stageId }.toSet() == setOf("S0.source", "S5.tone"))

        assertPixelsClose(JpegBackend().render(second), frame, 1)
    }

    @Test
    fun lutAmountChangeKeepsUpstreamStages() {
        val gpu = backend()
        val table = identity(17)
        gpu.render(request(tone("exposure" to 0.25).lut(table, amount = 0.7)))
        val cache = cacheOf(gpu)
        cache.resetStats()

        val second = request(tone("exposure" to 0.25).lut(table, amount = 0.95))
        val frame = gpu.render(second)
        val stats = cache.stats()
        assertEquals(1, stats.hits["S0.source"])
        assertEquals(1, stats.hits["S5.tone"])
        assertEquals(0, stats.misses["S5.tone"] ?: 0)
        assertEquals(1, stats.misses["S9.lut"])
        assertEquals(0, stats.hits["S9.lut"] ?: 0)

        assertPixelsClose(JpegBackend(resolveLut = resolver).render(second), frame, 1)
    }

    @Test
    fun cropChangeRecomputesViewportOnly() {
        val gpu = backend()
        val base = tone("exposure" to 0.3, "contrast" to 10.0)
        gpu.render(request(ViewportCodec.update(base, ViewportSpec(left = 0.05, top = 0.1, right = 0.95, bottom = 0.9)), maxSide = 0))
        val cache = cacheOf(gpu)
        cache.resetStats()

        val second = request(ViewportCodec.update(base, ViewportSpec(left = 0.15, top = 0.2, right = 0.85, bottom = 0.8)), maxSide = 0)
        val frame = gpu.render(second)
        val stats = cache.stats()
        assertEquals(1, stats.hits["S0.source"])
        assertEquals(1, stats.hits["S5.tone"])
        assertEquals(0, stats.misses["S5.tone"] ?: 0)
        assertEquals(1, stats.misses["S10.viewport"])
        assertEquals(0, stats.hits["S10.viewport"] ?: 0)

        assertPixelsClose(JpegBackend().render(second), frame, 1)
    }

    @Test
    fun stageCacheStaysWithinBudgetAndEvictsDownstreamFirst() {
        val budget = 700_000L
        val gpu = backend(GpuBackendConfig(stageCacheBytes = budget))
        gpu.render(request(tone("exposure" to 0.2), maxSide = 320))
        val cache = cacheOf(gpu)
        gpu.render(request(tone("exposure" to 0.7), maxSide = 320))

        assertTrue("cache bytes ${cache.bytes} exceed $budget", cache.bytes <= budget)
        assertEquals(setOf("S0.source", "S5.tone"), cache.keys().map { it.stageId }.toSet())

        cache.resetStats()
        gpu.render(request(tone("exposure" to 0.7), maxSide = 320))
        val stats = cache.stats()
        assertEquals(1, stats.hits["S0.source"])
        assertEquals(1, stats.hits["S5.tone"])
        assertTrue("no misses expected, got ${stats.misses}", stats.misses.isEmpty())
    }

    @Test
    fun cancelledRenderReleasesPoolTextures() {
        val gpu = backend()
        gpu.render(request(tone("exposure" to 0.4, "denoise" to 60.0), file = bench, maxSide = 2048))

        var cancelled = false
        var attempt = 0
        while (!cancelled && attempt < 4) {
            attempt += 1
            val delayMs = 4L / attempt
            val live = AtomicBoolean(true)
            val canceller = Thread { Thread.sleep(delayMs); live.set(false) }
            canceller.start()
            val recipe = tone("exposure" to (0.4 + attempt * 0.05), "denoise" to 60.0)
            try {
                gpu.render(request(recipe, file = bench, maxSide = 2048), { live.get() })
            } catch (_: CancellationException) {
                cancelled = true
            } finally {
                live.set(false)
                canceller.join()
            }
        }
        assertTrue("render never observed cancellation", cancelled)
        assertEquals(0L, gpu.drainPoolsForTest())
    }

    private fun identity(n: Int): CubeLut {
        val step = 1f / (n - 1)
        val samples = FloatArray(n * n * n * 3)
        var o = 0
        for (bi in 0 until n) {
            for (gi in 0 until n) {
                for (ri in 0 until n) {
                    samples[o++] = ri * step
                    samples[o++] = gi * step
                    samples[o++] = bi * step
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
        var worst = 0
        for (index in a.indices) {
            for (shift in intArrayOf(0, 8, 16, 24)) {
                val diff = kotlin.math.abs(((a[index] ushr shift) and 0xFF) - ((b[index] ushr shift) and 0xFF))
                if (diff > maxDiff) {
                    maxDiff = diff
                    worst = index
                }
            }
        }
        assertTrue(
            "max channel diff $maxDiff > $tolerance at (${worst % width}, ${worst / width}), " +
                "expected ARGB=${a[worst].toUInt().toString(16)}, actual ARGB=${b[worst].toUInt().toString(16)}",
            maxDiff <= tolerance,
        )
    }
}
