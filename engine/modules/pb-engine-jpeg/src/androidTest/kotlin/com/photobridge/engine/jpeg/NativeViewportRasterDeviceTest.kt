package com.photobridge.engine.jpeg

import android.graphics.Bitmap
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.ToneCodec
import com.photobridge.core.model.ViewportSpec
import com.photobridge.core.plan.ViewportGeometry
import com.photobridge.core.plan.ViewportPlanner
import com.photobridge.engine.color.CpuRenderAdapters
import com.photobridge.engine.color.NativeColor
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class NativeViewportRasterDeviceTest {
    private val tone = ToneCodec.compile(RecipeDocument.empty())

    @Test
    fun matchesGridAlignedCanvasPixelsForEveryRotationAndMirror() {
        val w = 37
        val h = 29
        for (turns in 0..3) for (flipH in listOf(false, true)) for (flipV in listOf(false, true)) {
            val rw = if (turns % 2 == 0) w else h
            val rh = if (turns % 2 == 0) h else w
            val spec = ViewportSpec(turns, flipH, flipV, 2.0 / rw - 1e-10, 3.0 / rh, (rw - 4.0) / rw + 1e-10, (rh - 1.0) / rh)
            val geometry = ViewportPlanner.plan(spec, w, h, 0)
            compare(spec, geometry, true, 0, 0.0)
        }
    }

    @Test
    fun matchesCanvasUnderScalingInPremultipliedColor() {
        for (alpha in listOf(false, true)) for (turns in 0..3) {
            val spec = ViewportSpec(turns, turns % 2 == 0, turns > 1, 0.09, 0.11, 0.84, 0.88, 1.0)
            compare(spec, ViewportPlanner.plan(spec, 97, 67, 29), alpha, 8, 1.0)
        }
        compare(ViewportSpec(turns = 3), ViewportGeometry(1, 7, 1, 7, 11, 1), true, 8, 1.0)
    }

    @Test
    fun identityKeepsOwnershipAndCancellationDuringRasterReleasesPrivateTarget() {
        val source = fixture(67, 61, true)
        try {
            val geometry = ViewportPlanner.plan(ViewportSpec(), 67, 61, 0)
            assertSame(source, render(source, ViewportSpec(), geometry))
            assertFalse(source.isRecycled)
            val spec = ViewportSpec(turns = 1)
            var checks = 0
            try {
                render(source, spec, ViewportPlanner.plan(spec, 67, 61, 0)) { ++checks < 5 }
                fail("Expected cancellation on the second viewport row batch")
            } catch (_: CancellationException) {
                assertEquals(5, checks)
                assertFalse(source.isRecycled)
            }
            val recovered = render(source, spec, ViewportPlanner.plan(spec, 67, 61, 0))
            assertEquals(61, recovered.width)
            assertEquals(67, recovered.height)
            recovered.recycle()
        } finally {
            if (!source.isRecycled) source.recycle()
        }
    }

    private fun compare(spec: ViewportSpec, geometry: ViewportGeometry, alpha: Boolean, maxError: Int, meanError: Double) {
        val source = fixture(geometry.decodeWidth, geometry.decodeHeight, alpha)
        val baseline = source.copy(Bitmap.Config.ARGB_8888, true)
        NativeColor.apply(baseline, tone)
        val expected = CanvasViewportReference.apply(baseline, spec, geometry)
        val actual = render(source, spec, geometry)
        try {
            assertEquals(expected.width, actual.width)
            assertEquals(expected.height, actual.height)
            val old = bytes(expected)
            val new = bytes(actual)
            var total = 0L
            var worst = 0
            for (y in 0 until actual.height) for (x in 0 until actual.width * 4) {
                val delta = abs((old[y * expected.rowBytes + x].toInt() and 255) - (new[y * actual.rowBytes + x].toInt() and 255))
                worst = maxOf(worst, delta)
                total += delta
            }
            val mean = total.toDouble() / (actual.width.toLong() * actual.height * 4)
            assertTrue("$spec (alpha=$alpha) max difference $worst, mean $mean", worst <= maxError && mean <= meanError)
        } finally {
            actual.recycle()
            if (expected !== baseline) expected.recycle()
            baseline.recycle()
            if (!source.isRecycled) source.recycle()
        }
    }

    private fun render(source: Bitmap, spec: ViewportSpec, g: ViewportGeometry, progress: () -> Boolean = { true }): Bitmap =
        NativeColor.runPipeline(source, tone, false, emptyList(), doubleArrayOf(), g.sourceWidth, g.sourceHeight,
            g.width, g.height, spec, object : CpuRenderAdapters {
                override fun current() = progress()
                override fun applyBase(bitmap: Bitmap) = Unit
                override fun warp(bitmap: Bitmap): Bitmap = error("Unexpected warp")
                override fun lut(index: Int): FloatArray = error("Unexpected LUT")
            })

    private fun bytes(bitmap: Bitmap): ByteArray =
        ByteBuffer.allocate(bitmap.byteCount).also { bitmap.copyPixelsToBuffer(it) }.array()

    private fun fixture(w: Int, h: Int, alpha: Boolean) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
        setPixels(IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val a = if (alpha) ((x * 97 + y * 53) and 255) else 255
            val r = if ((x + y) % 2 == 0) 250 else 13
            val g = (x * 37 + y * 119) and 255
            val b = (x * 113 + y * 57) and 255
            (a shl 24) or (r shl 16) or (g shl 8) or b
        }, 0, w, 0, 0, w, h)
    }
}
