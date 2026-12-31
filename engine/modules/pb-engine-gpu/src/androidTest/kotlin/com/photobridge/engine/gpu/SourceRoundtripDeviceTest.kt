package com.photobridge.engine.gpu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.photobridge.engine.gpu.context.GpuContext
import com.photobridge.engine.gpu.context.GpuThread
import com.photobridge.engine.gpu.readback.Readback
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TexturePool
import com.photobridge.engine.gpu.session.GpuSession
import com.photobridge.engine.gpu.source.ImageDecoderSource
import com.photobridge.engine.gpu.source.SourceUpload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class SourceRoundtripDeviceTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun twoKJpegRoundtripIsBitIdentical() {
        val source = writeGradient("roundtrip-opaque.jpg", alpha = false, Bitmap.CompressFormat.JPEG)
        val maxDiff = roundtrip(source, expectedTolerance = 0)
        assertTrue("JPEG 往返应逐位一致，实测最大通道差 $maxDiff", maxDiff == 0)
    }

    @Test
    fun twoKPngWithAlphaRoundtripWithinQuantization() {
        val source = writeGradient("roundtrip-alpha.png", alpha = true, Bitmap.CompressFormat.PNG)
        val maxDiff = roundtrip(source, expectedTolerance = 2)
        assertTrue("PNG 直通 alpha 往返最大通道差 $maxDiff 超过 2", maxDiff <= 2)
    }

    private fun roundtrip(
        source: File,
        expectedTolerance: Int,
    ): Int {
        val decoded =
            ImageDecoderSource.decode(source, { width, height -> width to height }, { true })
        assertEquals(2048, decoded.width)
        assertEquals(1152, decoded.height)
        assertTrue("decoder must return immutable bitmap", !decoded.isMutable)

        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val readback =
            GpuThread.open().use { thread ->
                thread.submit { gpu -> roundtripOnGpu(gpu, assets, decoded) }
            }
        assertTrue("readback must be immutable", !readback.isMutable)

        val expected = IntArray(decoded.width * decoded.height)
        val actual = IntArray(readback.width * readback.height)
        decoded.getPixels(expected, 0, decoded.width, 0, 0, decoded.width, decoded.height)
        readback.getPixels(actual, 0, readback.width, 0, 0, readback.width, readback.height)
        var maxDiff = 0
        for (i in expected.indices) {
            val a = expected[i]
            val b = actual[i]
            maxDiff = maxOf(maxDiff, abs(((a ushr 24) and 0xFF) - ((b ushr 24) and 0xFF)))
            maxDiff = maxOf(maxDiff, abs(((a ushr 16) and 0xFF) - ((b ushr 16) and 0xFF)))
            maxDiff = maxOf(maxDiff, abs(((a ushr 8) and 0xFF) - ((b ushr 8) and 0xFF)))
            maxDiff = maxOf(maxDiff, abs((a and 0xFF) - (b and 0xFF)))
            if (maxDiff > expectedTolerance) break
        }
        return maxDiff
    }

    private fun roundtripOnGpu(
        context: GpuContext,
        assets: android.content.res.AssetManager,
        decoded: Bitmap,
    ): Bitmap {
        val session = GpuSession(context, TexturePool(96L * 1024 * 1024), ProgramCache.assets(assets))
        val texture: GlTexture = SourceUpload.upload(session, decoded)
        return try {
            Readback.toImmutableBitmap(session, texture, { true })
        } finally {
            session.release(texture)
        }
    }

    private fun writeGradient(
        name: String,
        alpha: Boolean,
        format: Bitmap.CompressFormat,
    ): File {
        val width = 2048
        val height = 1152
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawRect(
            0f,
            0f,
            width.toFloat(),
            height.toFloat(),
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader =
                    LinearGradient(
                        0f, 0f, width.toFloat(), height.toFloat(),
                        intArrayOf(Color.rgb(12, 40, 120), Color.rgb(200, 90, 30), Color.rgb(240, 235, 220)),
                        null,
                        Shader.TileMode.CLAMP,
                    )
            },
        )
        if (alpha) {
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val i = y * width + x
                    val alphaValue = if (x < 8 || y < 8) 255 else (255 - x * 224 / width).coerceIn(31, 255)
                    pixels[i] = (alphaValue shl 24) or (pixels[i] and 0x00FFFFFF)
                }
            }
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        }
        val file = File(context.cacheDir, name)
        file.outputStream().use { bitmap.compress(format, 95, it) }
        bitmap.recycle()
        return file
    }
}
