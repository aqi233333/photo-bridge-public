package com.photobridge.stitch

import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RealMultiframeDeviceTest {
    @Test
    fun rendersPublicFramesToPng() {
        val args = InstrumentationRegistry.getArguments()
        val case = args.getString("pb_case")
        assumeTrue("Pass -e pb_case <fixture directory> for an external dataset", case != null)
        requireNotNull(case)
        require(case.matches(Regex("[A-Za-z0-9_-]+")))
        val mode = StitchMode.valueOf(requireNotNull(args.getString("pb_mode")))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.filesDir, "real-multiframe")
        val files = File(root, case).listFiles().orEmpty().filter {
            it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp")
        }.sortedBy { it.name }
        require(files.size in 2..if (mode.isAstronomy) 64 else 8) {
            "Expected a prepared bracket or burst in ${File(root, case)}"
        }
        val config = StitchConfig(
            mode = mode,
            maxFrames = files.size,
            maxOutputPixels = 150_000_000L,
            exposureBlend = args.getString("pb_exposure")?.let(ExposureBlend::valueOf) ?: ExposureBlend.AVERAGE,
            requireGpu = true,
        )
        val output = File(root, "results/${case}_${config.exposureBlend.name}.png")
        check(output.parentFile!!.isDirectory || output.parentFile!!.mkdirs())
        val start = SystemClock.elapsedRealtime()
        try {
            val diagnostics = StitchFileSession(context.cacheDir, config).use { session ->
                files.forEach { image ->
                    val bitmap = requireNotNull(BitmapFactory.decodeFile(image.path)) { "Could not decode ${image.name}" }
                    try {
                        Log.i("PBRealStitch", "INPUT case=$case image=${image.name} size=${bitmap.width}x${bitmap.height}")
                        session.addBitmap(bitmap)
                    } finally {
                        bitmap.recycle()
                    }
                }
                session.finishToPng(output)
            }
            assertEquals("gpu", diagnostics.backend)
            val header = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(output.path, header)
            assertEquals(diagnostics.canvas.width, header.outWidth)
            assertEquals(diagnostics.canvas.height, header.outHeight)
            assertTrue(output.length() > 32)
            Log.i("PBRealStitch", "PASS case=$case backend=${diagnostics.backend} " +
                "size=${header.outWidth}x${header.outHeight} bytes=${output.length()} " +
                "elapsed_ms=${SystemClock.elapsedRealtime() - start} rejected=${diagnostics.rejectedFrameIndices}")
            Log.i("PBRealStitch", "GEOMETRY case=$case reference=${diagnostics.canvas.referenceIndex} " +
                "transforms=${diagnostics.transforms} rms=${diagnostics.pairs.map { it.refinementRms }}")
        } catch (error: StitchException) {
            Log.e("PBRealStitch", "REFUSED case=$case code=${error.code} reason=${error.message}")
            throw error
        }
    }
}
