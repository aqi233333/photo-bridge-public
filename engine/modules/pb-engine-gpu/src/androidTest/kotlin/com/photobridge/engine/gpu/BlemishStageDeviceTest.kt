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
import com.photobridge.engine.color.PortraitAutoHeal
import com.photobridge.engine.color.PortraitBlemishKernel
import com.photobridge.engine.color.PortraitSkinMaskSource
import com.photobridge.engine.gpu.context.GpuThread
import com.photobridge.engine.gpu.readback.Readback
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TexturePool
import com.photobridge.engine.gpu.session.GpuSession
import com.photobridge.engine.gpu.session.StageCache
import com.photobridge.engine.gpu.source.SourceUpload
import com.photobridge.engine.gpu.stage.portrait.blemish.BlemishStage
import com.photobridge.engine.gpu.stage.portrait.mask.SkinMaskStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class BlemishStageDeviceTest {
    private val budget = 512L * 1024 * 1024
    private val faceId = UUID.randomUUID().toString()

    @Test
    fun nativeExecutionKeepsInputsAcrossEvictionAndCancellation() {
        val source = Bitmap.createBitmap(137, 91, Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.rgb(185, 150, 130))
        val canvas = Canvas(source)
        val paint = Paint().apply { color = Color.rgb(65, 40, 30) }
        for (x in listOf(35f, 55f, 75f, 95f)) canvas.drawCircle(x, 50f, 1.6f, paint)
        val mesh = faceMesh()
        val seg = segmentation()
        val masks = SkinMaskStage(build = { _, _, _, _, _ ->
            com.photobridge.engine.color.PortraitSkinMaskWeights(32, 32, FloatArray(32 * 32) { .95f })
        })
        onGpu { session, _, cache ->
            val stage = BlemishStage(masks)
            val input = SourceUpload.upload(session, source)
            fun render(target: StageCache, current: () -> Boolean = { true }) = stage.apply(session, session.programs,
                target, BLEMISH_VERSION, 2000, source, "eviction-blemish", input, "source", faceId,
                mesh, seg, parameters(), 3, true, budget, current)
            fun pixels(target: StageCache): IntArray {
                val out = render(target)
                val bitmap = try { Readback.toImmutableBitmap(session, out) { true } }
                    finally { if (out !== input) session.release(out) }
                return IntArray(137 * 91).also { bitmap.getPixels(it, 0, 137, 0, 0, 137, 91); bitmap.recycle() }
            }
            try {
                val expected = pixels(cache)
                assertTrue("fixture must exercise patch repair", stage.lastCandidates.isNotEmpty())
                cache.clear()
                for (limit in listOf(0L, 128L)) {
                    val small = StageCache(session.pool, limit)
                    try { org.junit.Assert.assertArrayEquals("budget $limit", expected, pixels(small)) }
                    finally { small.clear() }
                }
                var completed = false
                for (stop in 1..2048) {
                    var count = 0
                    try {
                        val out = render(cache) { ++count < stop }
                        if (out !== input) session.release(out)
                        completed = true
                    } catch (_: java.util.concurrent.CancellationException) { }
                    finally { cache.clear(); session.pool.trimTo(0) }
                    assertEquals(137L * 91 * 4, session.pool.bytes)
                    if (completed) break
                }
                assertTrue("all checkpoints covered", completed)
                val failure = IllegalStateException("blemish mask failure")
                val broken = BlemishStage(SkinMaskStage(build = { _, _, _, _, _ -> throw failure }))
                try {
                    broken.apply(session, session.programs, cache, BLEMISH_VERSION, 2000, source, "broken-blemish",
                        input, "source", faceId, mesh, seg, parameters(), 3, true, budget) { true }
                    org.junit.Assert.fail("missing mask exception")
                } catch (actual: IllegalStateException) { org.junit.Assert.assertSame(failure, actual) }
                finally { cache.clear(); session.pool.trimTo(0) }
                assertEquals(137L * 91 * 4, session.pool.bytes)
            } finally { cache.clear(); session.release(input); session.pool.trimTo(0) }
        }
        source.recycle()
    }

    @Test
    fun nativeExecutionMatchesFormerPixelsCandidatesAndCacheKeys() {
        val source = sourceBitmap()
        val mesh = faceMesh()
        val seg = segmentation()
        onGpu { session, stage, cache ->
            val legacy = com.photobridge.engine.gpu.reference.LegacyBlemishStage()
            val input = SourceUpload.upload(session, source)
            val full = parameters()
            try {
                for (precise in listOf(true, false)) for ((version, p) in listOf(
                    3 to full, 3 to full.copy(heal = .61), 3 to full.copy(heal = 0.0),
                    3 to full.copy(healTone = 0.0), 3 to full.copy(faceAmount = 1.0, neckAmount = 1.0),
                    2 to full, 2 to full.copy(heal = 0.0), 3 to full.copy(heal = 0.0, healTone = 0.0))) {
                    val identity = "去瑕😀\u0000$precise-$version"
                    cache.clear()
                    val old = legacy.apply(session, session.programs, cache, BLEMISH_VERSION, 2000, source,
                        identity, input, "上游😀", faceId, mesh, seg, p, version, precise, budget) { true }
                    val expected = try { Readback.toImmutableBitmap(session, old) { true } }
                        finally { if (old !== input) session.release(old) }
                    val keys = cache.keys().toSet()
                    val candidates = legacy.lastCandidates.toList()
                    cache.clear()
                    val out = stage.apply(session, session.programs, cache, BLEMISH_VERSION, 2000, source,
                        identity, input, "上游😀", faceId, mesh, seg, p, version, precise, budget) { true }
                    val actual = try { Readback.toImmutableBitmap(session, out) { true } }
                        finally { if (out !== input) session.release(out) }
                    assertEquals("native blemish cache keys", keys, cache.keys().toSet())
                    assertEquals("native candidates", candidates, stage.lastCandidates)
                    val a = IntArray(WIDTH * HEIGHT)
                    val b = IntArray(a.size)
                    expected.getPixels(a, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
                    actual.getPixels(b, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
                    org.junit.Assert.assertArrayEquals("precise=$precise version=$version", a, b)
                    expected.recycle()
                    actual.recycle()
                }
            } finally { cache.clear(); session.release(input) }
        }
        source.recycle()
    }

    @Test
    fun blemishCandidatesAndParityMatchCpu() {
        val source = sourceBitmap()
        val mesh = faceMesh()
        val segmentation = segmentation()
        val parameters = parameters()

        val skinned = NativePortraitSkin.render(source, mesh, segmentation, parameters, budget)
        val width = skinned.width
        val height = skinned.height
        val pixels = IntArray(width * height)
        skinned.getPixels(pixels, 0, width, 0, 0, width, height)
        val skin = nearestSkin(skinned, mesh, segmentation)
        val xyz = mesh.copyCoordinates()
        val protect = NativePortraitSkin.skinProtection(xyz, width, height)
        var minX = Double.MAX_VALUE
        var maxX = -Double.MAX_VALUE
        for (index in OVAL) {
            val x = xyz[index * 3].toDouble() * width
            minX = min(minX, x)
            maxX = maxOf(maxX, x)
        }
        val faceWidth = maxOf(8.0, maxX - minX)
        val cpuCandidates =
            PortraitBlemishKernel.detect(pixels, width, height, skin, protect, parameters.heal, faceWidth)

        val expected = checkNotNull(skinned.copy(Bitmap.Config.ARGB_8888, true))
        PortraitAutoHeal.applyToPrivate(
            expected, mesh, segmentation,
            parameters.heal, parameters.healTone, true,
            parameters.faceAmount, parameters.neckAmount,
            budget, null, { true },
        )

        val gpu = renderOnGpu(skinned, mesh, segmentation, parameters, autoHealVersion = 3)

        val gpuCandidates = gpu.first
        assertEquals("candidate count differs", cpuCandidates.size, gpuCandidates.size)
        for (i in cpuCandidates.indices) {
            val a = cpuCandidates[i]
            val b = gpuCandidates[i]
            assertEquals("candidate #$i x", a.x, b.x)
            assertEquals("candidate #$i y", a.y, b.y)
            assertEquals("candidate #$i score", a.score, b.score, 1e-4)
        }
        println("blemish candidates: ${cpuCandidates.size} (cpu == gpu)")

        val actual = gpu.second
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
        assertTrue("heal must visibly change the face ($changed px)", changed > 200)
        println("blemish parity: max=$maxDiff mean=${sumDiff.toDouble() / (a.size * 3)} changed=$changed")
    }

    @Test
    fun legacyBlemishParityMatchesCpu() {
        val source = sourceBitmap()
        val mesh = faceMesh()
        val segmentation = segmentation()
        val parameters = parameters().copy(healTone = 0.0, faceAmount = 1.0, neckAmount = 1.0)

        val skinned = NativePortraitSkin.render(source, mesh, segmentation, parameters, budget)
        val expected = checkNotNull(skinned.copy(Bitmap.Config.ARGB_8888, true))
        PortraitAutoHeal.applyToPrivate(
            expected, mesh, segmentation,
            parameters.heal, 0.0, false, 1.0, 1.0,
            budget, null, { true },
        )

        val actual = renderOnGpu(skinned, mesh, segmentation, parameters, autoHealVersion = 2).second

        val width = skinned.width
        val height = skinned.height
        val a = IntArray(width * height)
        val b = IntArray(width * height)
        expected.getPixels(a, 0, width, 0, 0, width, height)
        actual.getPixels(b, 0, width, 0, 0, width, height)
        var maxDiff = 0
        var overTwo = 0
        for (i in a.indices) {
            for (shift in CHANNELS) {
                val d = abs(((a[i] ushr shift) and 255) - ((b[i] ushr shift) and 255))
                maxDiff = maxOf(maxDiff, d)
                if (d > 2) overTwo += 1
            }
        }
        assertTrue("max channel diff $maxDiff exceeds ±2", maxDiff <= 2)
        assertEquals("pixels outside ±2 tolerance", 0, overTwo)
        println("blemish legacy parity: max=$maxDiff")
    }


    @Test
    fun blemishLatencyAndIncrementalMisses() {
        val source = sourceBitmap()
        val mesh = faceMesh()
        val segmentation = segmentation()
        val full = parameters()

        val result =
            onGpu { session, stage, cache ->
                val identity = stage.identity("dev:blemish:3", source.width, source.height, faceId, mesh, segmentation)
                val skinned = SourceUpload.upload(session, source)
                try {

                    fun render(parameters: PortraitSkinParameters): Long {
                        val start = System.nanoTime()
                        val out =
                            stage.apply(
                                session, session.programs, cache, BLEMISH_VERSION, 2000, source, identity,
                                skinned, "dev:skin", faceId, mesh, segmentation, parameters, 3, true, budget, { true },
                            )
                        GLES30.glFinish()
                        val nanos = System.nanoTime() - start
                        if (out !== skinned) session.release(out)
                        return nanos
                    }

                    render(full)
                    cache.clear()
                    val fresh = render(full)
                    cache.resetStats()
                    render(full)
                    val freshMisses = cache.stats().misses.keys

                    val healed = full.copy(heal = 0.9)
                    render(healed)
                    cache.resetStats()
                    val healChange = render(full.copy(heal = 0.85))
                    val healMisses = cache.stats().misses.keys

                    render(healed)
                    cache.resetStats()
                    val toneChange = render(healed.copy(healTone = 0.6))
                    val toneMisses = cache.stats().misses.keys

                    Timing(fresh, freshMisses, healChange, healMisses, toneChange, toneMisses)
                } finally {
                    session.release(skinned)
                }
            }

        println(
            "blemish timings: fresh=${result.fresh / 1e6}ms healChange=${result.healChange / 1e6}ms " +
                "toneChange=${result.toneChange / 1e6}ms",
        )
        assertEquals(
            "heal change must rebuild repair + softTone chain; ${result.healMisses}",
            setOf(
                "blemish.repaired",
                "blemish.planes",
                "blemish.ref",
                "blemish.refs",
                "blemish.blur.rep",
                "blemish.edges",
                "blemish.compose",
            ),
            result.healMisses,
        )
        assertEquals("healTone change may only rebuild the compose pass", setOf("blemish.compose"), result.toneMisses)
        assertTrue("fresh ${result.fresh / 1e6}ms exceeds 70ms", result.fresh <= 70_000_000L)
        assertTrue("heal change ${result.healChange / 1e6}ms exceeds 25ms", result.healChange <= 25_000_000L)
        assertTrue("healTone change ${result.toneChange / 1e6}ms exceeds 25ms", result.toneChange <= 25_000_000L)
    }

    private data class Timing(
        val fresh: Long,
        val freshMisses: Set<String>,
        val healChange: Long,
        val healMisses: Set<String>,
        val toneChange: Long,
        val toneMisses: Set<String>,
    )

    private fun nearestSkin(
        bitmap: Bitmap,
        mesh: FaceMesh,
        segmentation: ColorMatchSegmentation,
    ): FloatArray {
        val weights = PortraitSkinMaskSource.build(bitmap, mesh, segmentation, budget) { true }
        val width = bitmap.width
        val height = bitmap.height
        val skin = FloatArray(width * height)
        for (y in 0 until height) {
            val my = min(weights.height - 1, y * weights.height / height)
            for (x in 0 until width) {
                val mx = min(weights.width - 1, x * weights.width / width)
                skin[y * width + x] = weights.weights[my * weights.width + mx]
            }
        }
        return skin
    }

    private fun renderOnGpu(
        source: Bitmap,
        mesh: FaceMesh,
        segmentation: ColorMatchSegmentation,
        parameters: PortraitSkinParameters,
        autoHealVersion: Int,
    ): Pair<List<PortraitBlemishKernel.Point>, Bitmap> =
        onGpu { session, stage, cache ->
            val identity = stage.identity("dev:blemish:parity", source.width, source.height, faceId, mesh, segmentation)
            val input = SourceUpload.upload(session, source)
            var output: GlTexture? = null
            try {
                output =
                    stage.apply(
                        session, session.programs, cache, BLEMISH_VERSION, 2000, source, identity,
                        input, "dev:skin", faceId, mesh, segmentation, parameters, autoHealVersion,
                        true, budget, { true },
                    )
                val bitmap = Readback.toImmutableBitmap(session, output, { true })
                stage.lastCandidates.toList() to bitmap
            } finally {
                output?.let(session::release)
                session.release(input)
            }
        }

    private fun <T> onGpu(block: (GpuSession, BlemishStage, StageCache) -> T): T =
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
                    block(session, BlemishStage(), cache)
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
                        intArrayOf(Color.rgb(238, 198, 168), Color.rgb(150, 112, 88), Color.rgb(88, 62, 48)),
                        floatArrayOf(0f, 0.65f, 1f),
                        Shader.TileMode.CLAMP,
                    )
            }
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), paint)
        val blemish = Paint(Paint.ANTI_ALIAS_FLAG)
        var seed = 777
        repeat(46) {
            seed = seed * 1103515245 + 12345
            val x = 300 + (seed ushr 9) % 300
            seed = seed * 1103515245 + 12345
            val y = 360 + (seed ushr 9) % 460
            seed = seed * 1103515245 + 12345
            val radius = 5f + ((seed ushr 8) % 5)
            blemish.color = if ((seed ushr 4) and 1 == 0) Color.rgb(122, 78, 62) else Color.rgb(140, 96, 76)
            canvas.drawCircle(x.toFloat(), y.toFloat(), radius, blemish)
        }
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
        return FaceMesh(c)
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
        return ColorMatchSegmentation("dev-blemish-seg-v1", width, height, classes)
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
            heal = 0.8,
            healTone = 0.5,
        )

    private companion object {
        const val BLEMISH_VERSION = "blemish-s2-v2"
        const val WIDTH = 900
        const val HEIGHT = 1200
        val CHANNELS = intArrayOf(0, 8, 16)

        val OVAL =
            intArrayOf(
                10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288,
                397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136,
                172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109,
            )

        val FACE_OVAL = OVAL
    }
}
