package com.photobridge.engine.gpu

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.ToneCodec
import com.photobridge.engine.gpu.context.GpuThread
import com.photobridge.engine.gpu.readback.Readback
import com.photobridge.engine.gpu.reference.tone.LegacyToneChain
import com.photobridge.engine.gpu.reference.LegacyUsmStage
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TexturePool
import com.photobridge.engine.gpu.session.GpuSession
import com.photobridge.engine.gpu.source.SourceUpload
import com.photobridge.engine.gpu.stage.tone.ToneChain
import com.photobridge.engine.gpu.stage.usm.UsmStage
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assume.assumeTrue
import java.util.concurrent.CancellationException

@RunWith(AndroidJUnit4::class)
class NativePipelineDeviceTest {
    @Test fun fullNativeChainMatchesKotlinPassesExactly() = compare(317, 239, true, true)
    @Test fun halfFloatSmallChainMatchesKotlinPassesExactly() = compare(317, 239, false, true)
    @Test fun tinyTransparentChainMatchesKotlinPassesExactly() = compare(27, 19, false, false)

    @Test fun nativeUsmMatchesAllLegacyKernelSizesExactly() = onGpu { session ->
        val bitmap = fixture(137, 91, false)
        val source = SourceUpload.upload(session, bitmap)
        try {
            for (strength in listOf(0.0, .01, 18.0, 55.0, 100.0)) {
                val expected = LegacyUsmStage.apply(session, session.programs, "usm-native-parity", source, strength)
                val actual = UsmStage.apply(session, session.programs, "usm-native-parity", source, strength)
                val a = Readback.toImmutableBitmap(session, expected) { true }
                val b = Readback.toImmutableBitmap(session, actual) { true }
                try { assertArrayEquals("USM strength=$strength", pixels(a), pixels(b)) }
                finally { a.recycle(); b.recycle(); session.release(expected); session.release(actual) }
            }
        } finally { session.release(source); session.pool.clear(); bitmap.recycle() }
    }

    @Test fun cancellationAtEachEarlyCheckpointReleasesScratchLeases() {
        onGpu { session ->
            val bitmap = fixture(128, 96, true)
            val source = SourceUpload.upload(session, bitmap)
            try {
                val chain = ToneChain(session.programs, "executor-cancel", false)
                for (stop in 1..24) {
                    var calls = 0
                    try { chain.render(session, source, parameters(true)) { ++calls < stop }; fail("Missing cancellation $stop") }
                    catch (_: CancellationException) { }
                    session.pool.trimTo(0)
                    assertEquals(128L * 96 * 4, session.pool.bytes)
                    assertTrue(source.inUse)
                }
                val output = chain.render(session, source, parameters(true)) { true }
                session.release(output)
            } finally { session.release(source); session.pool.clear(); bitmap.recycle() }
        }
    }

    @Test fun midChainPoolFailureReleasesAllTemporaryLeases() {
        onGpu(128L * 96 * 4 * 2) { session ->
            val bitmap = fixture(128, 96, false)
            val source = SourceUpload.upload(session, bitmap)
            try {
                var recipe = RecipeDocument.empty()
                recipe = ToneCodec.update(recipe, "denoise", 80.0)
                try { ToneChain(session.programs, "executor-budget", false).render(session, source, ToneCodec.read(recipe)) { true }; fail("Missing allocation failure") }
                catch (error: GpuFailure) { assertEquals(GpuFailure.Code.RESOURCE_BUDGET, error.code) }
                session.pool.trimTo(0)
                assertEquals(128L * 96 * 4, session.pool.bytes)
                assertTrue(source.inUse)
            } finally { session.release(source); session.pool.clear(); bitmap.recycle() }
        }
    }

    private fun compare(width: Int, height: Int, floatSmall: Boolean, hazy: Boolean) = onGpu { session ->
        if (floatSmall) assumeTrue(session.context.capabilities.supportsColorBufferFloat)
        val bitmap = fixture(width, height, hazy)
        val source = SourceUpload.upload(session, bitmap)
        try {
            for (full in listOf(false, true)) {
                val tone = parameters(full)
                val expected = LegacyToneChain(session.programs, "executor-parity", floatSmall).render(session, source, tone) { true }
                val expectedBitmap = try { Readback.toImmutableBitmap(session, expected) { true } } finally { session.release(expected) }
                val actual = ToneChain(session.programs, "executor-parity", floatSmall).render(session, source, tone) { true }
                val actualBitmap = try { Readback.toImmutableBitmap(session, actual) { true } } finally { session.release(actual) }
                try {
                    val a = IntArray(width * height); val b = IntArray(a.size)
                    expectedBitmap.getPixels(a, 0, width, 0, 0, width, height)
                    actualBitmap.getPixels(b, 0, width, 0, 0, width, height)
                    assertArrayEquals("full=$full floatSmall=$floatSmall", a, b)
                } finally { expectedBitmap.recycle(); actualBitmap.recycle() }
            }
        } finally { session.release(source); session.pool.clear(); bitmap.recycle() }
    }

    private fun pixels(bitmap: Bitmap) = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }

    private fun parameters(full: Boolean) = run {
        var recipe = RecipeDocument.empty()
        if (full) {
            for ((key, value) in mapOf("denoise" to 75.0, "dehaze" to 65.0, "shadows" to 40.0,
                "highlights" to -30.0, "clarity" to 45.0, "lightLift" to 55.0, "temperature" to 25.0,
                "exposure" to .5, "vibrance" to 30.0, "vignette" to 20.0)) recipe = ToneCodec.update(recipe, key, value)
            recipe = ToneCodec.updateHsl(recipe, List(24) { (it * 29 % 201 - 100).toDouble() })
        }
        ToneCodec.read(recipe)
    }

    private fun fixture(w: Int, h: Int, hazy: Boolean) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
        val pixels = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val alpha = if (!hazy && (x + y) % 9 == 0) 96 else 255
            val base = if (hazy) 160 else 20
            (alpha shl 24) or ((base + x % 60) shl 16) or ((base + y % 60) shl 8) or (base + (x + y) % 60)
        }
        setPixels(pixels, 0, w, 0, 0, w, h)
    }

    private fun onGpu(budget: Long = 64L * 1024 * 1024, block: (GpuSession) -> Unit) {
        GpuThread.open().use { gpu -> gpu.submit { context ->
            val programs = ProgramCache.assets(InstrumentationRegistry.getInstrumentation().context.assets)
            block(GpuSession(context, TexturePool(budget), programs))
        } }
    }
}
