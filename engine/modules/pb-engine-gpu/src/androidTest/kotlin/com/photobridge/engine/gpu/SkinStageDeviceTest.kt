package com.photobridge.engine.gpu

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.opengl.GLES30
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.model.FaceMesh
import com.photobridge.core.model.PortraitSkinParameters
import com.photobridge.engine.color.NativePortraitSkin
import com.photobridge.engine.gpu.context.GpuThread
import com.photobridge.engine.gpu.readback.Readback
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TexturePool
import com.photobridge.engine.gpu.session.GpuSession
import com.photobridge.engine.gpu.session.StageCache
import com.photobridge.engine.gpu.source.SourceUpload
import com.photobridge.engine.gpu.stage.portrait.skin.SkinStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class SkinStageDeviceTest {
    private val budget = 512L * 1024 * 1024
    private val faceId = UUID.randomUUID().toString()

    @Test
    fun nativeSkinHandlesEvictionCancellationAndMaskFailure() {
        val large = sourceBitmap()
        val source = Bitmap.createScaledBitmap(large, 137, 91, true)
        large.recycle()
        val mesh = faceMesh()
        val seg = segmentation()
        onGpu { session, stage, cache ->
            val input = SourceUpload.upload(session, source)
            fun render(target: StageCache, current: () -> Boolean = { true }) =
                stage.apply(session, session.programs, target, VERSION, 1000, source,
                    "skin-eviction", input, "source", faceId, mesh, seg, parameters(), budget, current)
            fun pixels(target: StageCache): IntArray {
                val out = render(target)
                val bitmap = try { Readback.toImmutableBitmap(session, out) { true } }
                    finally { session.release(out) }
                return IntArray(137 * 91).also {
                    bitmap.getPixels(it, 0, 137, 0, 0, 137, 91)
                    bitmap.recycle()
                }
            }
            try {
                val expected = pixels(cache)
                cache.clear()
                for (limit in listOf(0L, 512L)) {
                    val small = StageCache(session.pool, limit)
                    try { org.junit.Assert.assertArrayEquals("skin budget $limit", expected, pixels(small)) }
                    finally { small.clear() }
                }
                var completed = false
                for (stop in 1..512) {
                    var count = 0
                    try {
                        val out = render(cache) { ++count < stop }
                        session.release(out)
                        completed = true
                    } catch (_: java.util.concurrent.CancellationException) {
                    } finally { cache.clear(); session.pool.trimTo(0) }
                    assertEquals(137L * 91 * 4, session.pool.bytes)
                    if (completed) break
                }
                assertTrue("must cover all skin cancellation checkpoints", completed)
                val failure = IllegalStateException("skin mask failure")
                val broken = SkinStage(com.photobridge.engine.gpu.stage.portrait.mask.SkinMaskStage(
                    build = { _, _, _, _, _ -> throw failure }))
                try {
                    broken.apply(session, session.programs, cache, VERSION, 1000, source, "broken-skin",
                        input, "source", faceId, mesh, seg, parameters(), budget) { true }
                    org.junit.Assert.fail("missing mask exception")
                } catch (actual: IllegalStateException) { org.junit.Assert.assertSame(failure, actual) }
                finally { cache.clear(); session.pool.trimTo(0) }
                assertEquals(137L * 91 * 4, session.pool.bytes)
            } finally { cache.clear(); session.release(input); session.pool.trimTo(0) }
        }
        source.recycle()
    }

    @Test
    fun nativeSkinMatchesLegacyPixelsAndCacheKeys() {
        val source = sourceBitmap()
        val mesh = faceMesh()
        val seg = segmentation()
        onGpu { session, stage, cache ->
            val legacy = com.photobridge.engine.gpu.reference.LegacySkinStage()
            val input = SourceUpload.upload(session, source)
            try {
                val full = parameters()
                val none = full.copy(smooth = 0.0, whiten = 0.0, rosy = 0.0, temperature = 0.0,
                    unify = 0.0, matte = 0.0, clarity = 0.0)
                for (p in listOf(full, full.copy(temperature = -.43, clarity = -.37), none,
                    none.copy(smooth = .83), none.copy(unify = .79), none.copy(matte = .63),
                    none.copy(clarity = -.72), full.copy(faceAmount = 0.0, neckAmount = 0.0))) {
                    cache.clear()
                    val old = legacy.apply(session, session.programs, cache, VERSION, 1000, source,
                        "脸😀\u0000skin", input, "上游😀", "人物😀", mesh, seg, p, budget) { true }
                    val expected = try { Readback.toImmutableBitmap(session, old) { true } }
                        finally { if (old !== input) session.release(old) }
                    val keys = cache.keys().toSet()
                    cache.clear()
                    val out = stage.apply(session, session.programs, cache, VERSION, 1000, source,
                        "脸😀\u0000skin", input, "上游😀", "人物😀", mesh, seg, p, budget) { true }
                    val actual = try { Readback.toImmutableBitmap(session, out) { true } }
                        finally { if (out !== input) session.release(out) }
                    assertEquals("native skin cache keys", keys, cache.keys().toSet())
                    val a = IntArray(WIDTH * HEIGHT)
                    val b = IntArray(a.size)
                    expected.getPixels(a, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
                    actual.getPixels(b, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
                    org.junit.Assert.assertArrayEquals("native skin pixels", a, b)
                    expected.recycle()
                    actual.recycle()
                }
            } finally { cache.clear(); session.release(input) }
        }
        source.recycle()
    }

    @Test
    fun skinStageMatchesCpu() {
        val source = sourceBitmap()
        val mesh = faceMesh()
        val segmentation = segmentation()
        val parameters = parameters()
        val expected = NativePortraitSkin.render(source, mesh, segmentation, parameters, budget)

        val actual = onGpu { session, stage, cache ->
            val input = SourceUpload.upload(session, source)
            var output: GlTexture? = null
            try {
                val identity = stage.identity("dev:skin:1", source.width, source.height, faceId, mesh, segmentation)
                output =
                    stage.apply(
                        session = session,
                        programs = session.programs,
                        cache = cache,
                        version = VERSION,
                        stepRank = 1000,
                        source = source,
                        identity = identity,
                        input = input,
                        upstream = "dev:upstream",
                        faceId = faceId,
                        mesh = mesh,
                        segmentation = segmentation,
                        parameters = parameters,
                        maxWorkingBytes = budget,
                        isCurrent = { true },
                    )
                Readback.toImmutableBitmap(session, output, { true })
            } finally {
                output?.let(session::release)
                session.release(input)
            }
        }

        val width = source.width
        val height = source.height
        val a = IntArray(width * height)
        val b = IntArray(width * height)
        val src = IntArray(width * height)
        expected.getPixels(a, 0, width, 0, 0, width, height)
        actual.getPixels(b, 0, width, 0, 0, width, height)
        source.getPixels(src, 0, width, 0, 0, width, height)
        var maxDiff = 0
        var sumDiff = 0L
        var overTwo = 0
        for (i in a.indices) {
            for (shift in CHANNELS) {
                val d = abs(((a[i] ushr shift) and 255) - ((b[i] ushr shift) and 255))
                maxDiff = maxOf(maxDiff, d)
                sumDiff += d
                if (d > 2) overTwo += 1
            }
        }
        assertTrue("max channel diff $maxDiff exceeds ±2", maxDiff <= 2)
        assertEquals("pixels outside ±2 tolerance", 0, overTwo)
        var changed = 0
        for (i in src.indices) {
            if (abs(((b[i] ushr 8) and 255) - ((src[i] ushr 8) and 255)) > 2) changed += 1
        }
        assertTrue("skin must visibly change the face ($changed px)", changed > 1000)
        println("skin parity: max=$maxDiff mean=${sumDiff.toDouble() / (a.size * 3)} changed=$changed")
    }

    @Test
    fun parameterChangeRerunsOnlyTrailingPasses() {
        val source = sourceBitmap()
        val mesh = faceMesh()
        val segmentation = segmentation()
        val first = parameters()
        val second = first.copy(clarity = 0.55)

        val result =
            onGpu { session, stage, cache ->
                val identity = stage.identity("dev:skin:1", source.width, source.height, faceId, mesh, segmentation)
                val input = SourceUpload.upload(session, source)
                fun render(parameters: PortraitSkinParameters): Long {
                    val start = System.nanoTime()
                    val texture =
                        stage.apply(
                            session, session.programs, cache, VERSION, 1000, source, identity,
                            input, "dev:upstream", faceId, mesh, segmentation, parameters, budget, { true },
                        )
                    GLES30.glFinish()
                    val nanos = System.nanoTime() - start
                    session.release(texture)
                    return nanos
                }
                try {
                    val firstNanos = render(first)
                    cache.clear()

                    val steadyNanos = render(first)

                    val noClarityNanos = (1..3).minOf { render(first.copy(clarity = 0.0)) }
                    val blurNanos = (1..3).minOf { render(first) }
                    var changeNanos = Long.MAX_VALUE
                    var changeMisses: Map<String, Int> = emptyMap()
                    repeat(3) {
                        cache.clear()
                        render(first)
                        cache.resetStats()
                        changeNanos = minOf(changeNanos, render(second))
                        changeMisses = cache.stats().misses
                    }
                    val stats = cache.stats()
                    Timing(
                        firstNanos,
                        steadyNanos,
                        noClarityNanos,
                        blurNanos,
                        changeNanos,
                        changeMisses,
                        stats.hits,
                    )
                } finally {
                    session.release(input)
                }
            }

        println(
            "skin timings: first=${result.firstNanos / 1e6}ms steady=${result.steadyNanos / 1e6}ms " +
                "noClarity=${result.noClarityNanos / 1e6}ms blurOnly=${result.blurNanos / 1e6}ms " +
                "change=${result.changeNanos / 1e6}ms misses=${result.changeMisses} hits=${result.changeHits}",
        )
        val detail =
            "steady=${result.steadyNanos / 1e6}ms noClarity=${result.noClarityNanos / 1e6}ms " +
                "blurOnly=${result.blurNanos / 1e6}ms first=${result.firstNanos / 1e6}ms " +
                "misses=${result.changeMisses} hits=${result.changeHits}"
        assertTrue("steady render ${result.steadyNanos / 1e6}ms exceeds 80ms; $detail", result.steadyNanos <= FIRST_ALLOWED_NANOS)
        assertEquals("a clarity change may only rebuild skin.clarity.apply; $detail", setOf("skin.clarity.apply"), result.changeMisses.keys)
        assertTrue("parameter change ${result.changeNanos / 1e6}ms exceeds 12ms; $detail", result.changeNanos <= CHANGE_ALLOWED_NANOS)
    }

    private data class Timing(
        val firstNanos: Long,
        val steadyNanos: Long,
        val noClarityNanos: Long,
        val blurNanos: Long,
        val changeNanos: Long,
        val changeMisses: Map<String, Int>,
        val changeHits: Map<String, Int>,
    )

    private fun <T> onGpu(block: (GpuSession, SkinStage, StageCache) -> T): T =
        GpuThread.open().use { thread ->
            thread.submit { gpu ->
                val pool = TexturePool(512L * 1024 * 1024)
                val cache = StageCache(pool, 256L * 1024 * 1024)
                val session =
                    GpuSession(
                        gpu,
                        pool,
                        ProgramCache.assets(InstrumentationRegistry.getInstrumentation().targetContext.assets),
                        cache,
                    )
                try {
                    block(session, SkinStage(), cache)
                } finally {
                    session.stages.clear()
                    pool.trimTo(0)
                }
            }
        }

    private fun sourceBitmap(): Bitmap {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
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
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), paint)
        val speckle = Paint()
        var seed = 12345
        repeat(600) {
            seed = seed * 1103515245 + 12345
            val x = (seed ushr 8) % WIDTH
            seed = seed * 1103515245 + 12345
            val y = (seed ushr 8) % HEIGHT
            speckle.color = Color.argb(40, 240, 230, 220)
            canvas.drawCircle(x.toFloat(), y.toFloat(), 1.6f, speckle)
        }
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

    private fun parameters() =
        PortraitSkinParameters(
            smooth = 0.55,
            texture = 0.45,
            whiten = 0.25,
            rosy = 0.2,
            temperature = 0.3,
            unify = 0.5,
            matte = 0.4,
            clarity = 0.3,
            faceAmount = 0.9,
            neckAmount = 0.7,
        )

    private companion object {
        const val VERSION = "skin-guided-s1b-v2"
        const val WIDTH = 900
        const val HEIGHT = 1200
        const val FIRST_ALLOWED_NANOS = 80_000_000L
        const val CHANGE_ALLOWED_NANOS = 12_000_000L
        val CHANNELS = intArrayOf(0, 8, 16)

        val FACE_OVAL =
            intArrayOf(
                10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288,
                397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136,
                172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109,
            )
    }
}
