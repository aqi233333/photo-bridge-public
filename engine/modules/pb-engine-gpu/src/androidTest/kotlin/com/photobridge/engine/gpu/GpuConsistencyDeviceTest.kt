package com.photobridge.engine.gpu

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.photobridge.core.model.CubeLut
import com.photobridge.core.model.LutAsset
import com.photobridge.core.model.LutCodec
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.ToneCodec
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
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class GpuConsistencyDeviceTest {
    private lateinit var pngAlpha: File
    private lateinit var bench2k: File
    private lateinit var bench4k: File
    private val opened = mutableListOf<GpuRenderBackend>()
    private val assets = LinkedHashMap<String, CubeLut>()

    private val resolver: (String, String) -> CubeLut = { _, hash ->
        assets[hash] ?: throw IllegalStateException("missing LUT $hash")
    }

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext

        pngAlpha = File(context.cacheDir, "t16-alpha-1600x1200.png")
        val alpha = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888)
        Canvas(alpha).apply {
            drawRect(0f, 0f, 1600f, 1200f, Paint().apply {
                shader = LinearGradient(
                    0f, 0f, 1600f, 1200f,
                    intArrayOf(Color.rgb(230, 120, 60), Color.rgb(40, 90, 200)),
                    floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
                )
            })
            drawCircle(800f, 600f, 280f, Paint().apply { color = Color.argb(120, 250, 240, 220) })
            drawRect(1180f, 900f, 1500f, 1120f, Paint().apply { color = Color.argb(40, 10, 10, 10) })
        }
        save(alpha, pngAlpha)
        alpha.recycle()

        bench2k = File(context.cacheDir, "t16-2048x1536.jpg")
        val big = Bitmap.createBitmap(2048, 1536, Bitmap.Config.ARGB_8888)
        Canvas(big).apply {
            drawRect(0f, 0f, 2048f, 1536f, Paint().apply { color = Color.rgb(24, 34, 44) })
            drawRect(0f, 0f, 2048f, 1536f, Paint().apply {
                shader = LinearGradient(0f, 0f, 2048f, 1536f, Color.rgb(235, 130, 70), Color.rgb(45, 95, 205), Shader.TileMode.CLAMP)
            })
            drawCircle(1024f, 768f, 380f, Paint().apply { color = Color.rgb(252, 242, 224) })
        }
        save(big, bench2k)
        big.recycle()

        bench4k = File(context.cacheDir, "t16-4096x2304.jpg")
        val four = Bitmap.createBitmap(4096, 2304, Bitmap.Config.ARGB_8888)
        Canvas(four).apply {
            drawRect(0f, 0f, 4096f, 2304f, Paint().apply { color = Color.rgb(22, 32, 42) })
            drawRect(0f, 0f, 4096f, 2304f, Paint().apply {
                shader = LinearGradient(0f, 0f, 4096f, 2304f, Color.rgb(236, 132, 72), Color.rgb(46, 96, 206), Shader.TileMode.CLAMP)
            })
            drawCircle(2048f, 1152f, 560f, Paint().apply { color = Color.rgb(250, 240, 222) })
        }
        save(four, bench4k)
        four.recycle()
    }

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        opened.clear()
        pngAlpha.delete()
        bench2k.delete()
        bench4k.delete()
    }

    private fun assetManager(): AssetManager = InstrumentationRegistry.getInstrumentation().targetContext.assets

    private fun save(
        bitmap: Bitmap,
        file: File,
    ) {
        FileOutputStream(file).use { out ->
            val format = if (file.name.endsWith(".png")) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            bitmap.compress(format, if (format == Bitmap.CompressFormat.PNG) 100 else 94, out)
        }
    }

    private fun backend(config: GpuBackendConfig = GpuBackendConfig()): GpuRenderBackend {
        val backend =
            GpuRenderBackend(JpegBackend(resolveLut = resolver), resolver, null, { "" }, assetManager(), config)
        opened.add(backend)
        return backend
    }

    private fun request(
        file: File,
        recipe: RecipeDocument,
        maxSide: Int,
    ) = RenderRequest(file, "dev:t16:${file.length()}:${recipe.hash}:$maxSide", recipe, maxSide, RenderPurpose.PREVIEW)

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
        assets[hash] = table
        return LutAsset(UUID.randomUUID().toString(), name, hash, table.size)
    }

    private fun RecipeDocument.lut(
        table: CubeLut,
        amount: Double = 1.0,
    ): RecipeDocument {
        val added = LutCodec.add(this, register(table, "t16-${table.size}"))
        val id = LutCodec.instances(added).last().instanceId
        return LutCodec.amount(added, id, amount)
    }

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

    private fun assertParity(
        request: RenderRequest,
        tolerance: Int,
        config: GpuBackendConfig = GpuBackendConfig(),
        cpuBudget: Long? = null,
    ) {
        val cpuBackend = if (cpuBudget == null) JpegBackend(resolveLut = resolver) else JpegBackend(cpuBudget, resolver)
        val cpu = cpuBackend.render(request)
        val gpu = backend(config)
        val frame = gpu.render(request)
        assertEquals("route ${gpu.lastRoute}", GpuRoute.GPU, gpu.lastRoute)
        assertEquals(cpu.bitmap.width, frame.bitmap.width)
        assertEquals(cpu.bitmap.height, frame.bitmap.height)
        val stats = compare(cpu.bitmap, frame.bitmap)
        println("t16 parity ${request.maxSide}: rgb max=${stats.maxRgb} mean=${stats.meanRgb} alpha max=${stats.maxAlpha}")
        assertTrue("max channel diff ${stats.maxRgb} exceeds ±$tolerance", stats.maxRgb <= tolerance)
        assertTrue("mean channel diff ${stats.meanRgb} exceeds 0.5", stats.meanRgb <= 0.5)
    }

    private data class ParityStats(
        val maxRgb: Int,
        val meanRgb: Double,
        val maxAlpha: Int,
    )

    private fun compare(
        cpu: Bitmap,
        gpu: Bitmap,
        opaqueOnly: Boolean = false,
    ): ParityStats {
        val w = cpu.width
        val h = cpu.height
        val a = IntArray(w * h)
        val b = IntArray(w * h)
        cpu.getPixels(a, 0, w, 0, 0, w, h)
        gpu.getPixels(b, 0, w, 0, 0, w, h)
        var maxRgb = 0
        var sum = 0L
        var count = 0L
        var maxAlpha = 0
        for (i in a.indices) {
            val alpha = (a[i] ushr 24) and 255
            maxAlpha = maxOf(maxAlpha, abs(alpha - ((b[i] ushr 24) and 255)))
            if (opaqueOnly && alpha < 250) continue
            for (shift in RGB) {
                sum += abs(((a[i] ushr shift) and 255) - ((b[i] ushr shift) and 255))
                if (abs(((a[i] ushr shift) and 255) - ((b[i] ushr shift) and 255)) > maxRgb) {
                    maxRgb = abs(((a[i] ushr shift) and 255) - ((b[i] ushr shift) and 255))
                }
            }
            count += RGB.size
        }
        return ParityStats(maxRgb, sum.toDouble() / count, maxAlpha)
    }

    @Test
    fun pngAlphaRoundtripMatchesCpu() {
        val req = request(pngAlpha, tone("contrast" to 8.0), 1600)
        val cpu = JpegBackend(resolveLut = resolver).render(req)
        val gpu = backend(GpuBackendConfig())
        val frame = gpu.render(req)
        assertEquals("route", GpuRoute.GPU, gpu.lastRoute)
        assertEquals(cpu.bitmap.width, frame.bitmap.width)
        assertEquals(cpu.bitmap.height, frame.bitmap.height)
        val stats = compare(cpu.bitmap, frame.bitmap, opaqueOnly = true)
        val alpha = compare(cpu.bitmap, frame.bitmap).maxAlpha
        println("t16 png alpha: rgb max=${stats.maxRgb} mean=${stats.meanRgb} alpha max=$alpha")
        assertTrue("alpha max diff $alpha exceeds ±1", alpha <= 1)
        assertTrue("rgb max ${stats.maxRgb} exceeds ±1", stats.maxRgb <= 1)
    }

    @Test
    fun originalSizeMatchesCpu() {
        assertParity(request(bench2k, tone("exposure" to 0.15, "contrast" to 6.0), 0), 1)
    }

    @Test
    fun multiLutChainMatchesCpu() {
        val recipe =
            tone("exposure" to 0.12, "contrast" to 9.0)
                .lut(build(17) { r, g, b -> floatArrayOf(1f - r, 1f - g, 1f - b) }, 0.8)
                .lut(build(9) { r, g, b -> floatArrayOf(r * r * (3f - 2f * r), 0.15f + 0.8f * g, 1f - b * b) }, 0.5)
        assertParity(request(bench2k, recipe, 2048), 1)
    }

    @Test
    fun fourKMatchesCpu() {
        val config = GpuBackendConfig(maxWorkingSide = 4096, gpuBudgetBytes = 1536L * 1024 * 1024)
        val recipe = tone("exposure" to 0.1, "contrast" to 7.0).lut(build(33) { r, g, b ->
            floatArrayOf(r * r * (3f - 2f * r), 0.1f + 0.85f * g, 1f - b * b)
        }, 0.6)
        assertParity(request(bench4k, recipe, 4096), 1, config, cpuBudget = 1024L * 1024 * 1024)
    }

    @Test
    fun fullGlobalChainP95() {
        val recipe =
            tone(
                "exposure" to 0.1, "contrast" to 8.0, "highlights" to -12.0, "shadows" to 10.0,
                "saturation" to 1.06, "sharpen" to 35.0,
            ).lut(build(33) { r, g, b -> floatArrayOf(r * r * (3f - 2f * r), 0.1f + 0.85f * g, 1f - b * b) }, 0.6)
        val req = request(bench2k, recipe, 2048)
        val cpu = JpegBackend(768L * 1024 * 1024, resolver).render(req)
        val gpu = backend(GpuBackendConfig(gpuBudgetBytes = 512L * 1024 * 1024))
        gpu.render(req)
        val w = cpu.bitmap.width
        val h = cpu.bitmap.height
        val a = IntArray(w * h)
        val b = IntArray(w * h)
        cpu.bitmap.getPixels(a, 0, w, 0, 0, w, h)
        gpu.render(req).bitmap.getPixels(b, 0, w, 0, 0, w, h)
        var maxDiff = 0
        for (i in a.indices) {
            for (shift in RGB) maxDiff = maxOf(maxDiff, abs(((a[i] ushr shift) and 255) - ((b[i] ushr shift) and 255)))
        }
        assertTrue("2K 全局链 parity $maxDiff exceeds ±3", maxDiff <= 3)

        val runs = LongArray(20)
        for (i in runs.indices) {
            val start = System.nanoTime()
            gpu.render(req)
            android.opengl.GLES30.glFinish()
            runs[i] = System.nanoTime() - start
        }
        runs.sort()
        val p50 = runs[9] / 1e6
        val p95 = runs[18] / 1e6
        println("T16 bench model=${Build.MODEL} 2K global chain p50=${p50}ms p95=${p95}ms")
        println("T16 bench runs(ms)=${runs.map { "%.1f".format(it / 1e6) }}")
        assertTrue("p95 ${p95}ms exceeds 70ms", p95 <= 70.0)
    }

    private companion object {
        val RGB = intArrayOf(0, 8, 16)
    }
}
