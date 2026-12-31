package com.photobridge.engine.gpu

import android.opengl.GLES30
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.ToneCodec
import com.photobridge.engine.color.PortraitBlemishKernel
import com.photobridge.engine.gpu.context.GpuThread
import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.reference.LegacyBlemishRepair
import com.photobridge.engine.gpu.reference.LegacyHslTable
import com.photobridge.engine.gpu.reference.LegacyToneLut
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CancellationException

@RunWith(AndroidJUnit4::class)
class NativeKernelsDeviceTest {
    @Test
    fun nativeToneAndHslTablesMatchFormerKotlinValues() {
        GpuThread.open().use { thread ->
            thread.submit { context ->
                assumeTrue(context.capabilities.supportsColorBufferFloat)
                val settings = listOf(
                    emptyMap(),
                    mapOf("exposure" to 0.75, "contrast" to 50.0),
                    mapOf("temperature" to 100.0, "tint" to -70.0),
                    mapOf("blackPoint" to 0.1, "whitePoint" to 0.9, "gamma" to 1.5, "fade" to 0.2),
                    mapOf("exposure" to -1.2, "contrast" to -20.0),
                )
                settings.forEachIndexed { index, values ->
                    var recipe = RecipeDocument.empty()
                    values.forEach { (key, value) -> recipe = ToneCodec.update(recipe, key, value) }
                    if (index != 0) recipe = ToneCodec.updateHsl(recipe, List(24) { ((it * 37 + index * 13) % 201 - 100).toDouble() })
                    val parameters = ToneCodec.read(recipe)
                    val tone = NativeGpu.createToneTable(parameters.toNative())
                    assertArrayEquals(LegacyToneLut.build(parameters).floatRgba(), readDataTexture(tone, 2048, 3), 1e-6f)
                    val hsl = NativeGpu.createHslTable(parameters.toNative())
                    val legacy = LegacyHslTable.build(parameters)
                    assertEquals(if (legacy.active) 1 else 0, hsl[1])
                    assertArrayEquals(legacy.floatRgba(), readDataTexture(hsl[0], 361, 1), 1e-6f)
                }
            }
        }
    }

    @Test
    fun nativeBlemishRepairMatchesBothFormerVersionsExactly() {
        GpuThread.open().use { thread ->
            thread.submit {
                val width = 96
                val height = 72
                val pixels = IntArray(width * height) { i ->
                    val alpha = if (i % 29 == 0) 128 else 255
                    (alpha shl 24) or (((130 + i % 57) and 255) shl 16) or
                        (((90 + i * 7 % 61) and 255) shl 8) or ((70 + i * 3 % 53) and 255)
                }
                pixels[24 * width + 25] = 0xff201810.toInt()
                pixels[45 * width + 55] = 0x80201810.toInt()
                val skin = FloatArray(pixels.size) { 0.8f + (it % 3) * 0.1f }
                val protect = BooleanArray(pixels.size) { it % 43 != 0 }
                val points = listOf(
                    PortraitBlemishKernel.Point(36, 37, 1.0), PortraitBlemishKernel.Point(66, 58, 0.8),
                    PortraitBlemishKernel.Point(36, 37, 0.7), PortraitBlemishKernel.Point(1, 1, 0.5),
                )
                val xy = points.flatMap { listOf(it.x, it.y) }.toIntArray()
                for (corrected in listOf(false, true)) {
                    val legacy = LegacyBlemishRepair.repair(
                        pixels, width, height, 11, 13, 120, 100, skin, protect, points, 0.65, 420.0, corrected,
                    ) { true }
                    val native = NativeGpu.repairBlemish(
                        pixels, width, height, 11, 13, 120, 100, skin, protect, xy, 0.65, 420.0, corrected,
                    ) { true }
                    assertArrayEquals("corrected=$corrected", legacy, native)
                }
            }
        }
    }

    @Test
    fun nativeBlemishCancellationCrossesJniWithoutGpuFailure() {
        val pixels = IntArray(32 * 32) { 0xffa08060.toInt() }
        val skin = FloatArray(pixels.size) { 1f }
        val protect = BooleanArray(pixels.size) { true }
        try {
            NativeGpu.repairBlemish(pixels, 32, 32, 0, 0, 32, 32, skin, protect, intArrayOf(16, 16), 1.0, 400.0, true) { false }
            fail("Native patch cancellation must propagate")
        } catch (_: CancellationException) {
        }
        assertArrayEquals(pixels, NativeGpu.repairBlemish(pixels, 32, 32, 0, 0, 32, 32, skin, protect, intArrayOf(16, 16), 0.0, 400.0, true) { true })
    }

    private fun readDataTexture(texture: Int, width: Int, height: Int): FloatArray {
        val framebuffer = IntArray(1)
        GLES30.glGenFramebuffers(1, framebuffer, 0)
        try {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer[0])
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, texture, 0)
            assertEquals(GLES30.GL_FRAMEBUFFER_COMPLETE, GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER))
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            return NativeGpu.readFloats(framebuffer[0], width, height) { true }
        } finally {
            NativeGpu.deleteTexture(texture, framebuffer[0])
        }
    }
}
