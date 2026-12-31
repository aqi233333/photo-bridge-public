package com.photobridge.engine.gpu

import androidx.test.ext.junit.runners.AndroidJUnit4
import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.model.FaceMesh
import com.photobridge.core.model.PortraitSkinParameters
import com.photobridge.engine.color.PortraitSkinMaskWeights
import com.photobridge.engine.gpu.context.GpuThread
import com.photobridge.engine.gpu.readback.Readback
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TexturePool
import com.photobridge.engine.gpu.session.GpuSession
import com.photobridge.engine.gpu.session.StageCache
import com.photobridge.engine.gpu.source.SourceUpload
import com.photobridge.engine.gpu.stage.portrait.mask.SkinMaskStage
import com.photobridge.engine.gpu.stage.portrait.wrinkle.WrinkleStage
import com.photobridge.engine.gpu.reference.LegacyWrinkleStage
import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.reference.LegacyWrinkleRepair
import com.photobridge.engine.gpu.reference.LegacyWrinkleRoi
import com.photobridge.engine.gpu.stage.portrait.wrinkle.WrinkleRepairCpu
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CancellationException
import kotlin.math.cos
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class NativeWrinkleDeviceTest {
    private fun masks() = SkinMaskStage(build = { _, _, _, _, _ ->
        PortraitSkinMaskWeights(32, 32, FloatArray(32 * 32) { .85f })
    })

    @Test
    fun nativeStageKeepsPixelsAcrossEvictionAndReleasesCancelledWork() = onGpu { session ->
        val source = Bitmap.createBitmap(pixels(64, 48), 64, 48, Bitmap.Config.ARGB_8888)
        val input = SourceUpload.upload(session, source)
        val stage = WrinkleStage(masks())
        val mesh = FaceMesh(coordinates())
        val seg = ColorMatchSegmentation("wrinkle-small", 2, 2, ByteArray(4) { 3 })
        val p = PortraitSkinParameters(forehead = .8, glabella = .7, nasolabial = .6, eyeWrinkle = .5, faceAmount = .9)
        val cache = StageCache(session.pool, 32L * 1024 * 1024)
        fun render(target: StageCache, current: () -> Boolean = { true }) = stage.apply(session, session.programs,
            target, "wrinkle-v2", 3000, source, "eviction", input, "source", mesh, seg, p, 2, 128L * 1024 * 1024, current)
        fun pixels(target: StageCache): IntArray {
            val out = render(target)
            val bitmap = try { Readback.toImmutableBitmap(session, out) { true } } finally { session.release(out) }
            return IntArray(64 * 48).also { bitmap.getPixels(it, 0, 64, 0, 0, 64, 48); bitmap.recycle() }
        }
        try {
            val expected = pixels(cache)
            cache.clear()
            for (limit in listOf(0L, 128L)) {
                val small = StageCache(session.pool, limit)
                try { assertArrayEquals("budget $limit", expected, pixels(small)) } finally { small.clear() }
            }
            var completed = false
            for (stop in 1..2048) {
                var count = 0
                try { session.release(render(cache) { ++count < stop }); completed = true }
                catch (_: CancellationException) { }
                finally { cache.clear(); session.pool.trimTo(0) }
                org.junit.Assert.assertEquals(64L * 48 * 4, session.pool.bytes)
                if (completed) break
            }
            org.junit.Assert.assertTrue("all wrinkle checkpoints covered", completed)
            val failure = IllegalStateException("wrinkle mask failure")
            val broken = WrinkleStage(SkinMaskStage(build = { _, _, _, _, _ -> throw failure }))
            try {
                broken.apply(session, session.programs, cache, "wrinkle-v2", 3000, source, "broken", input,
                    "source", mesh, seg, p, 2, 128L * 1024 * 1024) { true }
                fail("missing mask exception")
            } catch (actual: IllegalStateException) { assertSame(failure, actual) }
            finally { cache.clear(); session.pool.trimTo(0) }
            org.junit.Assert.assertEquals(64L * 48 * 4, session.pool.bytes)
        } finally { cache.clear(); session.release(input); source.recycle() }
    }

    @Test
    fun nativeStageMatchesFormerPixelsAlphaAndCacheKeys() = onGpu { session ->
        val stage = WrinkleStage(masks())
        val legacy = LegacyWrinkleStage(masks())
        val xyz = coordinates()
        fun polygon(indices: IntArray, cx: Double, cy: Double, rx: Double, ry: Double) {
            indices.forEachIndexed { k, i ->
                val angle = 2.0 * Math.PI * k / indices.size
                xyz[i * 3] = (cx + rx * cos(angle)).toFloat()
                xyz[i * 3 + 1] = (cy + ry * sin(angle)).toFloat()
            }
        }
        polygon(intArrayOf(33,160,158,133,153,144), .3,.36,.10,.035)
        polygon(intArrayOf(362,385,387,263,373,380), .7,.36,.10,.035)
        polygon(intArrayOf(70,63,105,66,107,55,65,52,53,46), .3,.28,.12,.025)
        polygon(intArrayOf(336,296,334,293,300,276,283,282,295,285), .7,.28,.12,.025)
        polygon(intArrayOf(61,40,37,0,267,270,291,321,314,17,84,91), .5,.7,.12,.05)
        val mesh = FaceMesh(xyz)
        val seg = ColorMatchSegmentation("wrinkle-fixture", 2, 2, ByteArray(4) { 3 })
        val full = PortraitSkinParameters(forehead = .81, glabella = .73, nasolabial = .67, eyeWrinkle = .59, faceAmount = .9)
        val none = full.copy(forehead = 0.0, glabella = 0.0, nasolabial = 0.0, eyeWrinkle = 0.0)
        for (alphaMode in 0..2) {
            val data = pixels(137, 91).mapIndexed { i, p -> (p and 0xffffff) or ((if (alphaMode > 0) i % 256 else 255) shl 24) }.toIntArray()
            val source = if (alphaMode == 2) Bitmap.createBitmap(137, 91, Bitmap.Config.ARGB_8888).apply {
                setPremultiplied(false)
                setPixels(data, 0, 137, 0, 0, 137, 91)
            } else Bitmap.createBitmap(data, 137, 91, Bitmap.Config.ARGB_8888)
            val input = SourceUpload.upload(session, source)
            val cache = StageCache(session.pool, 32L * 1024 * 1024)
            try {
                for ((version, p) in listOf(1 to full, 2 to full, 2 to none.copy(forehead = .71),
                    2 to none.copy(glabella = .67), 2 to none.copy(nasolabial = .81), 2 to none.copy(eyeWrinkle = .74),
                    1 to none.copy(nasolabial = .81), 2 to none, 2 to full.copy(faceAmount = 0.0))) {
                    cache.clear()
                    val old = legacy.apply(session, session.programs, cache, "wrinkle-v2", 3000, source,
                        "皱纹😀\u0000", input, "上游😀", mesh, seg, p, version, 128L * 1024 * 1024) { true }
                    val expected = try { Readback.toImmutableBitmap(session, old) { true } }
                        finally { if (old !== input) session.release(old) }
                    val keys = cache.keys().toSet()
                    cache.clear()
                    val out = stage.apply(session, session.programs, cache, "wrinkle-v2", 3000, source,
                        "皱纹😀\u0000", input, "上游😀", mesh, seg, p, version, 128L * 1024 * 1024) { true }
                    val actual = try { Readback.toImmutableBitmap(session, out) { true } }
                        finally { if (out !== input) session.release(out) }
                    org.junit.Assert.assertEquals("wrinkle keys", keys, cache.keys().toSet())
                    val a = IntArray(data.size)
                    val b = IntArray(data.size)
                    expected.getPixels(a, 0, 137, 0, 0, 137, 91)
                    actual.getPixels(b, 0, 137, 0, 0, 137, 91)
                    assertArrayEquals("alphaMode=$alphaMode version=$version", a, b)
                    expected.recycle()
                    actual.recycle()
                }
            } finally { cache.clear(); session.release(input); source.recycle() }
        }
    }

    private fun onGpu(block: (GpuSession) -> Unit) {
        GpuThread.open().use { gpu -> gpu.submit { context ->
            val session = GpuSession(context, TexturePool(64L * 1024 * 1024),
                ProgramCache.assets(InstrumentationRegistry.getInstrumentation().context.assets))
            try { block(session) } finally { session.pool.clear() }
        } }
    }

    @Test
    fun nativeRegionsAndOrderedCompositionMatchFormerKotlinExactly() {
        val xyz = coordinates()
        val width = 192
        val height = 154
        val source = pixels(width, height)
        val skin = FloatArray(source.size) { 0.8f + (it % 7) * 0.03f }
        val protect = FloatArray(source.size) { (it % 5) * 0.1f }
        val all = List(6) { WrinkleRepairCpu.Request(it, 0.4 + it * 0.07) }
        val cases = all.map { listOf(it) } + listOf(all)
        for (requests in cases) {
            val legacy = LegacyWrinkleRepair.repair(
                source.copyOf(), width, height, 4, 3, 200, 160, skin, protect, xyz,
                requests.map { LegacyWrinkleRepair.Request(it.region, it.amount) }, 0.8,
            ) { true }
            val native = source.copyOf()
            assertSame(native, WrinkleRepairCpu.repair(native, width, height, 4, 3, 200, 160, skin, protect, xyz, requests, 0.8) { true })
            assertArrayEquals("regions=${requests.map { it.region }}", legacy, native)
        }
    }

    @Test
    fun nativeRoiGeometryMatchesFormerVersionGatesAndRounding() {
        val xyz = coordinates()
        val regions = listOf(listOf(0), listOf(1), listOf(2, 3), listOf(4, 5), (0..5).toList())
        for (version in 1..2) for (items in regions) {
            val requests = items.map { WrinkleRepairCpu.Request(it, 1.0) }
            val legacy = LegacyWrinkleRoi.compute(xyz, 200, 160, requests, version) { true }
            val native = NativeGpu.wrinkleRoi(xyz, 200, 160, items.toIntArray(), version) { true }
            if (legacy == null) assertNull(native) else assertArrayEquals("version=$version regions=$items", legacy, native)
        }
    }

    @Test
    fun nativeMaskSamplingAndLandmarkShiftPreserveFloatOperations() {
        val weights = FloatArray(8 * 6) { 0.6f + (it % 5) * 0.07f }
        val expected = FloatArray(192 * 154)
        for (y in 0 until 154) for (x in 0 until 192) expected[y * 192 + x] = weights[((3 + y) * 6 / 160) * 8 + (4 + x) * 8 / 200]
        assertArrayEquals(expected, NativeGpu.resampleSkinMask(weights, 8, 6, 4, 3, 192, 154, 200, 160), 0f)
        val xyz = coordinates()
        val shifted = xyz.copyOf()
        for (i in xyz.indices step 3) {
            shifted[i] = (xyz[i] * 200 - 4) / 192
            shifted[i + 1] = (xyz[i + 1] * 160 - 3) / 154
        }
        assertArrayEquals(shifted, NativeGpu.roiLandmarks(xyz, 4, 3, 192, 154, 200, 160), 0f)
    }

    @Test
    fun nativeWrinkleCancellationDoesNotCommitPartialPixelsAcrossJni() {
        val source = pixels(200, 160)
        val copy = source.copyOf()
        try {
            NativeGpu.repairWrinkle(copy, 200, 160, 0, 0, 200, 160, FloatArray(copy.size) { 1f }, FloatArray(copy.size),
                coordinates(), intArrayOf(0), doubleArrayOf(0.8), 1.0) { false }
            fail("Native wrinkle cancellation must propagate")
        } catch (_: CancellationException) {
            assertArrayEquals(source, copy)
        }
    }

    private fun pixels(width: Int, height: Int): IntArray = IntArray(width * height) { i ->
        val x = i % width
        val y = i / width
        val dark = if ((y % 17) in 4..6 && x in 20 until width - 20) 55 else 0
        val alpha = if (i % 47 == 0) 128 else 255
        (alpha shl 24) or ((170 + x % 19 - dark) shl 16) or ((150 + y % 13 - dark) shl 8) or (130 + (x + y) % 11 - dark)
    }

    private fun coordinates(): FloatArray {
        val xyz = FloatArray(1434)
        for (i in xyz.indices step 3) { xyz[i] = 0.5f; xyz[i + 1] = 0.5f }
        val oval = intArrayOf(10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288, 397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136, 172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109)
        oval.forEachIndexed { k, index ->
            val angle = 2.0 * Math.PI * k / oval.size
            xyz[index * 3] = (0.5 + 0.35 * cos(angle)).toFloat()
            xyz[index * 3 + 1] = (0.5 + 0.35 * sin(angle)).toFloat()
        }
        fun put(index: Int, x: Float, y: Float) { xyz[index * 3] = x; xyz[index * 3 + 1] = y }
        put(10, 0.5f, 0.15f); put(152, 0.5f, 0.85f); put(105, 0.35f, 0.32f); put(334, 0.65f, 0.32f)
        put(107, 0.45f, 0.30f); put(336, 0.55f, 0.30f); put(159, 0.30f, 0.35f); put(386, 0.70f, 0.35f)
        put(129, 0.45f, 0.55f); put(61, 0.40f, 0.70f); put(358, 0.55f, 0.55f); put(291, 0.60f, 0.70f)
        return xyz
    }
}
