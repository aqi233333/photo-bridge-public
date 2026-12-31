package com.photobridge.engine.gpu

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.opengl.GLES30
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.model.FaceMesh
import com.photobridge.core.model.PortraitSkinParameters
import com.photobridge.engine.color.NativePortraitSkin
import com.photobridge.engine.color.PortraitDetails
import com.photobridge.engine.gpu.context.GpuThread
import com.photobridge.engine.gpu.readback.Readback
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TexturePool
import com.photobridge.engine.gpu.session.GpuSession
import com.photobridge.engine.gpu.session.StageCache
import com.photobridge.engine.gpu.source.SourceUpload
import com.photobridge.engine.gpu.stage.portrait.details.DetailsStage
import com.photobridge.engine.gpu.stage.portrait.mask.SkinMaskStage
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
class DetailsStageDeviceTest {
    private val budget = 512L * 1024 * 1024
    private val faceId = UUID.randomUUID().toString()

    @Test
    fun nativeCacheEvictionAndCancellationKeepLiveInputs() {
        val large = sourceBitmap()
        val source = Bitmap.createScaledBitmap(large, 137, 91, true)
        large.recycle()
        val mesh = faceMesh()
        val seg = segmentation()
        onGpu { session, _, details, cache ->
            val input = SourceUpload.upload(session, source)
            fun render(target: StageCache, current: () -> Boolean = { true }): GlTexture =
                details.apply(session, session.programs, target, DETAILS_VERSION, 2000, source,
                    "eviction", input, "source", faceId, mesh, seg, parameters(), budget, current)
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
                    try { org.junit.Assert.assertArrayEquals("cache budget $limit", expected, pixels(small)) }
                    finally { small.clear() }
                }
                var completed = false
                for (stop in 1..128) {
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
                assertTrue("must cover all cancellation checkpoints", completed)
                val failure = IllegalStateException("mask provider failure")
                val broken = DetailsStage(SkinMaskStage(build = { _, _, _, _, _ -> throw failure }))
                try {
                    broken.apply(session, session.programs, cache, DETAILS_VERSION, 2000, source,
                        "broken", input, "source", faceId, mesh, seg, parameters(), budget) { true }
                    org.junit.Assert.fail("missing mask provider exception")
                } catch (actual: IllegalStateException) {
                    org.junit.Assert.assertSame(failure, actual)
                } finally { cache.clear(); session.pool.trimTo(0) }
                assertEquals(137L * 91 * 4, session.pool.bytes)
            } finally { cache.clear(); session.release(input); session.pool.trimTo(0) }
        }
        source.recycle()
    }

    @Test
    fun nativeExecutionMatchesLegacyPixelsAndCacheKeys() {
        val source = sourceBitmap()
        val mesh = faceMesh()
        val seg = segmentation()
        onGpu { session, _, details, cache ->
            val legacy = com.photobridge.engine.gpu.reference.LegacyDetailsStage(SkinMaskStage())
            val input = SourceUpload.upload(session, source)
            val identity = "脸😀\u0000details"
            val face = "人物😀"
            val none = parameters().copy(darkCircle = 0.0, teeth = 0.0, sclera = 0.0, eyeClarity = 0.0)
            try {
                for (p in listOf(parameters(), none.copy(darkCircle = .123456789),
                    none.copy(teeth = .71), none.copy(sclera = .63), none.copy(eyeClarity = .87),
                    parameters().copy(faceAmount = 0.0))) {
                    cache.clear()
                    val old = legacy.apply(session, session.programs, cache, DETAILS_VERSION, 2000,
                        source, identity, input, "上游😀", face, mesh, seg, p, budget) { true }
                    val expected = try { Readback.toImmutableBitmap(session, old) { true } }
                        finally { if (old !== input) session.release(old) }
                    val keys = cache.keys().toSet()
                    cache.clear()
                    val out = details.apply(session, session.programs, cache, DETAILS_VERSION, 2000,
                        source, identity, input, "上游😀", face, mesh, seg, p, budget) { true }
                    val actual = try { Readback.toImmutableBitmap(session, out) { true } }
                        finally { if (out !== input) session.release(out) }
                    assertEquals("native cache keys", keys, cache.keys().toSet())
                    val a = IntArray(WIDTH * HEIGHT)
                    val b = IntArray(a.size)
                    expected.getPixels(a, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
                    actual.getPixels(b, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
                    org.junit.Assert.assertArrayEquals("native details pixels", a, b)
                    expected.recycle()
                    actual.recycle()
                }
            } finally { cache.clear(); session.release(input) }
        }
        source.recycle()
    }

    @Test
    fun detailsMatchCpu() {
        val source = sourceBitmap()
        val mesh = faceMesh()
        val segmentation = segmentation()
        val parameters = parameters()

        val skinned = NativePortraitSkin.render(source, mesh, segmentation, parameters, budget)
        val expected = checkNotNull(skinned.copy(Bitmap.Config.ARGB_8888, true))
        PortraitDetails.applyDarkCircleToPrivate(
            expected, mesh, segmentation, parameters.darkCircle, parameters.faceAmount, budget, null, { true },
        )
        PortraitDetails.applyTeethToPrivate(
            expected, mesh, parameters.teeth, parameters.faceAmount, budget, null, { true },
        )
        PortraitDetails.applyScleraToPrivate(
            expected, mesh, parameters.sclera, parameters.faceAmount, budget, null, { true },
        )
        PortraitDetails.applyEyeClarityToPrivate(
            expected, mesh, parameters.eyeClarity, parameters.faceAmount, budget, null, { true },
        )

        val actual = onGpu { session, skin, details, cache ->
            val input = SourceUpload.upload(session, source)
            var skinOut: GlTexture? = null
            var output: GlTexture? = null
            try {
                val identity = skin.identity("dev:details:1", source.width, source.height, faceId, mesh, segmentation)
                skinOut =
                    skin.apply(
                        session, session.programs, cache, SKIN_VERSION, 1000, source, identity,
                        input, "dev:upstream", faceId, mesh, segmentation, parameters, budget, { true },
                    )
                output =
                    details.apply(
                        session, session.programs, cache, DETAILS_VERSION, 2000, source, identity,
                        skinOut, "dev:skin", faceId, mesh, segmentation, parameters, budget, { true },
                    )
                Readback.toImmutableBitmap(session, output, { true })
            } finally {
                output?.let(session::release)
                skinOut?.let(session::release)
                session.release(input)
            }
        }

        val width = source.width
        val height = source.height
        val a = IntArray(width * height)
        val b = IntArray(width * height)
        val base = IntArray(width * height)
        expected.getPixels(a, 0, width, 0, 0, width, height)
        actual.getPixels(b, 0, width, 0, 0, width, height)
        skinned.getPixels(base, 0, width, 0, 0, width, height)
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
        for (i in base.indices) {
            for (shift in CHANNELS) {
                if (abs(((b[i] ushr shift) and 255) - ((base[i] ushr shift) and 255)) > 2) {
                    changed += 1
                    break
                }
            }
        }
        assertTrue("details must visibly change the face ($changed px)", changed > 200)
        println("details parity: max=$maxDiff mean=${sumDiff.toDouble() / (a.size * 3)} changed=$changed")
    }

    @Test
    fun detailLatencyAndIncrementalMisses() {
        val source = sourceBitmap()
        val mesh = faceMesh()
        val segmentation = segmentation()
        val full = parameters()

        val result =
            onGpu { session, skin, details, cache ->
                val identity = skin.identity("dev:details:2", source.width, source.height, faceId, mesh, segmentation)
                val input = SourceUpload.upload(session, source)
                var skinOut: GlTexture? = null
                try {
                    skinOut =
                        skin.apply(
                            session, session.programs, cache, SKIN_VERSION, 1000, source, identity,
                            input, "dev:upstream", faceId, mesh, segmentation, full, budget, { true },
                        )
                    val skinTexture = skinOut

                    fun render(parameters: PortraitSkinParameters): Long {
                        val start = System.nanoTime()
                        val out =
                            details.apply(
                                session, session.programs, cache, DETAILS_VERSION, 2000, source, identity,
                                skinTexture, "dev:skin", faceId, mesh, segmentation, parameters, budget, { true },
                            )
                        GLES30.glFinish()
                        val nanos = System.nanoTime() - start
                        if (out !== skinTexture) session.release(out)
                        return nanos
                    }

                    fun freshMisses(parameters: PortraitSkinParameters): Pair<Long, Set<String>> {
                        cache.clear()
                        val nanos = render(parameters)
                        cache.resetStats()
                        render(parameters)
                        return nanos to cache.stats().misses.keys
                    }

                    val noDetails = full.copy(darkCircle = 0.0, teeth = 0.0, sclera = 0.0, eyeClarity = 0.0)
                    render(noDetails)
                    render(full)

                    val darkOnly = noDetails.copy(darkCircle = 0.8)
                    val (darkFresh, _) = freshMisses(darkOnly)
                    cache.resetStats()
                    val darkChange = render(darkOnly.copy(darkCircle = 0.9))
                    val darkMisses = cache.stats().misses.keys

                    val teethOnly = noDetails.copy(teeth = 0.9)
                    val (teethFresh, _) = freshMisses(teethOnly)
                    cache.resetStats()
                    val teethChange = render(teethOnly.copy(teeth = 0.7))
                    val teethMisses = cache.stats().misses.keys

                    val scleraOnly = noDetails.copy(sclera = 0.7)
                    val (scleraFresh, _) = freshMisses(scleraOnly)
                    cache.resetStats()
                    val scleraChange = render(scleraOnly.copy(sclera = 0.5))
                    val scleraMisses = cache.stats().misses.keys

                    val clarityOnly = noDetails.copy(eyeClarity = 0.8)
                    val (clarityFresh, _) = freshMisses(clarityOnly)
                    cache.resetStats()
                    val clarityChange = render(clarityOnly.copy(eyeClarity = 0.6))
                    val clarityMisses = cache.stats().misses.keys

                    Timing(
                        darkFresh, darkChange, darkMisses,
                        teethFresh, teethChange, teethMisses,
                        scleraFresh, scleraChange, scleraMisses,
                        clarityFresh, clarityChange, clarityMisses,
                    )
                } finally {
                    skinOut?.let(session::release)
                    session.release(input)
                }
            }

        println(
            "details timings: darkFresh=${result.darkFresh / 1e6}ms darkChange=${result.darkChange / 1e6}ms " +
                "teethFresh=${result.teethFresh / 1e6}ms teethChange=${result.teethChange / 1e6}ms " +
                "scleraFresh=${result.scleraFresh / 1e6}ms scleraChange=${result.scleraChange / 1e6}ms " +
                "clarityFresh=${result.clarityFresh / 1e6}ms clarityChange=${result.clarityChange / 1e6}ms",
        )
        val detail =
            "dark ${result.darkFresh / 1e6}/${result.darkChange / 1e6}ms teeth " +
                "${result.teethFresh / 1e6}/${result.teethChange / 1e6}ms sclera " +
                "${result.scleraFresh / 1e6}/${result.scleraChange / 1e6}ms clarity " +
                "${result.clarityFresh / 1e6}/${result.clarityChange / 1e6}ms"
        assertEquals("dark circle change may only rebuild details.dc; $detail", setOf("details.dc"), result.darkMisses)
        assertEquals("teeth change may only rebuild details.teeth; $detail", setOf("details.teeth"), result.teethMisses)
        assertEquals(
            "sclera change may only rebuild the two sclera passes; $detail",
            setOf("details.sclera.l", "details.sclera.r"),
            result.scleraMisses,
        )
        assertEquals(
            "eye clarity change may only rebuild the two clarity passes; $detail",
            setOf("details.ec.l", "details.ec.r"),
            result.clarityMisses,
        )
        assertTrue("dark circle fresh ${result.darkFresh / 1e6}ms exceeds 40ms; $detail", result.darkFresh <= 40_000_000L)
        assertTrue("dark circle change ${result.darkChange / 1e6}ms exceeds 40ms; $detail", result.darkChange <= 40_000_000L)
        assertTrue("teeth fresh ${result.teethFresh / 1e6}ms exceeds 8ms; $detail", result.teethFresh <= 8_000_000L)
        assertTrue("teeth change ${result.teethChange / 1e6}ms exceeds 8ms; $detail", result.teethChange <= 8_000_000L)
        assertTrue("sclera fresh ${result.scleraFresh / 1e6}ms exceeds 8ms; $detail", result.scleraFresh <= 8_000_000L)
        assertTrue("sclera change ${result.scleraChange / 1e6}ms exceeds 8ms; $detail", result.scleraChange <= 8_000_000L)
        assertTrue("eye clarity fresh ${result.clarityFresh / 1e6}ms exceeds 12ms; $detail", result.clarityFresh <= 12_000_000L)
        assertTrue("eye clarity change ${result.clarityChange / 1e6}ms exceeds 12ms; $detail", result.clarityChange <= 12_000_000L)
    }

    private data class Timing(
        val darkFresh: Long,
        val darkChange: Long,
        val darkMisses: Set<String>,
        val teethFresh: Long,
        val teethChange: Long,
        val teethMisses: Set<String>,
        val scleraFresh: Long,
        val scleraChange: Long,
        val scleraMisses: Set<String>,
        val clarityFresh: Long,
        val clarityChange: Long,
        val clarityMisses: Set<String>,
    )

    private fun <T> onGpu(block: (GpuSession, SkinStage, DetailsStage, StageCache) -> T): T =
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
                val masks = SkinMaskStage()
                try {
                    block(session, SkinStage(masks), DetailsStage(masks), cache)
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
        val underEye =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader =
                    RadialGradient(
                        0f, 0f, 40f,
                        intArrayOf(Color.rgb(118, 92, 76), Color.rgb(160, 128, 102)),
                        floatArrayOf(0f, 1f),
                        Shader.TileMode.CLAMP,
                    )
            }
        for (cx in doubleArrayOf(LEFT_EYE_X, RIGHT_EYE_X)) {
            canvas.save()
            canvas.translate(cx.toFloat(), (EYE_Y + 22).toFloat())
            canvas.drawCircle(0f, 0f, 40f, underEye)
            canvas.restore()
        }
        val sclera = Paint().apply { color = Color.rgb(190, 190, 190) }
        val pupil = Paint().apply { color = Color.rgb(30, 30, 30) }
        for (cx in doubleArrayOf(LEFT_EYE_X, RIGHT_EYE_X)) {
            canvas.drawOval(RectF((cx - 28).toFloat(), (EYE_Y - 11).toFloat(), (cx + 28).toFloat(), (EYE_Y + 11).toFloat()), sclera)
            canvas.drawCircle(cx.toFloat(), EYE_Y.toFloat(), 7f, pupil)
        }
        val lips = Paint().apply { color = Color.rgb(150, 70, 70) }
        val mouth = Paint().apply { color = Color.rgb(135, 135, 135) }
        canvas.drawOval(RectF((MOUTH_X - 52).toFloat(), (MOUTH_Y - 18).toFloat(), (MOUTH_X + 52).toFloat(), (MOUTH_Y + 24).toFloat()), lips)
        canvas.drawOval(RectF((MOUTH_X - 44).toFloat(), (MOUTH_Y - 12).toFloat(), (MOUTH_X + 44).toFloat(), (MOUTH_Y + 18).toFloat()), mouth)
        return bitmap
    }

    private fun faceMesh(): FaceMesh {
        val c = FloatArray(FaceMesh.POINTS * 3)
        for (i in c.indices step 3) {
            c[i] = 0.5f
            c[i + 1] = 0.45f
        }
        FACE_OVAL.forEachIndexed { k, index ->
            val angle = 2.0 * Math.PI * k / FACE_OVAL.size
            c[index * 3] = (0.5 + 0.22 * cos(angle)).toFloat()
            c[index * 3 + 1] = (0.45 + 0.27 * sin(angle)).toFloat()
        }
        c[152 * 3] = 0.5f
        c[152 * 3 + 1] = 0.72f
        setPolygon(c, LEFT_EYE, LEFT_EYE_X, EYE_Y, EYE_OFFSETS)
        setPolygon(c, RIGHT_EYE, RIGHT_EYE_X, EYE_Y, EYE_OFFSETS)
        setPolygon(c, MOUTH, MOUTH_X, MOUTH_Y, MOUTH_OFFSETS)
        return FaceMesh(c)
    }

    private fun setPolygon(
        c: FloatArray,
        indices: IntArray,
        cx: Double,
        cy: Double,
        offsets: DoubleArray,
    ) {
        indices.forEachIndexed { k, index ->
            c[index * 3] = ((cx + offsets[k * 2]) / WIDTH).toFloat()
            c[index * 3 + 1] = ((cy + offsets[k * 2 + 1]) / HEIGHT).toFloat()
        }
    }

    private fun segmentation(): ColorMatchSegmentation {
        val width = 256
        val height = 256
        val classes = ByteArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val dx = (x + 0.5 - 128) / 70.0
                val dy = (y + 0.5 - 128) / 83.0
                classes[y * width + x] = if (dx * dx + dy * dy <= 1.0) 3 else 0
            }
        }
        return ColorMatchSegmentation("dev-details-seg-v1", width, height, classes)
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
            darkCircle = 0.8,
            teeth = 0.9,
            sclera = 0.7,
            eyeClarity = 0.8,
        )

    private companion object {
        const val SKIN_VERSION = "skin-guided-s1b-v2"
        const val DETAILS_VERSION = "details-s4-v2"
        const val WIDTH = 900
        const val HEIGHT = 1200
        const val LEFT_EYE_X = 342.0
        const val RIGHT_EYE_X = 558.0
        const val EYE_Y = 504.0
        const val MOUTH_X = 450.0
        const val MOUTH_Y = 636.0
        val CHANNELS = intArrayOf(0, 8, 16)

        val EYE_OFFSETS =
            doubleArrayOf(-30.0, 0.0, -15.0, -11.0, 6.0, -13.0, 30.0, 0.0, 6.0, 11.0, -15.0, 11.0)
        val MOUTH_OFFSETS =
            doubleArrayOf(-50.0, 0.0, -28.0, -12.0, 0.0, -14.0, 28.0, -12.0, 50.0, 0.0, 28.0, 18.0, 0.0, 20.0, -28.0, 18.0)
        val LEFT_EYE = intArrayOf(33, 160, 158, 133, 153, 144)
        val RIGHT_EYE = intArrayOf(362, 385, 387, 263, 373, 380)
        val MOUTH = intArrayOf(78, 81, 13, 311, 308, 402, 14, 178)

        val FACE_OVAL =
            intArrayOf(
                10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288,
                397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136,
                172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109,
            )
    }
}
