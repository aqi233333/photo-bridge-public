package com.photobridge.engine.jpeg

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import com.photobridge.core.model.CubeLut
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.ToneCodec
import com.photobridge.core.model.ToneParameters
import com.photobridge.core.model.ViewportSpec
import com.photobridge.engine.color.CpuRenderAdapters
import com.photobridge.engine.color.NativeColor
import java.util.concurrent.CancellationException

class NativeCpuPipelineDeviceTest {
    @Test
    fun appliesViewportLastWithAndWithoutWarp() {
        val recipe = ToneCodec.update(ToneCodec.update(RecipeDocument.empty(), "exposure", 0.2), "sharpen", 35.0)
        val parameters = ToneCodec.compile(recipe)
        val amounts = doubleArrayOf(0.6, 0.3, 0.2, 0.5, 0.1, 0.4, 0.25, 0.35)
        val tables = amounts.indices.map { index ->
            CubeLut.fromSamples(2, FloatArray(24) { sample ->
                val rgbBit = (sample / 3) shr (sample % 3) and 1
                if (rgbBit == 0) index * 0.013f else 1f - index * 0.019f
            })
        }
        for (hasWarp in listOf(false, true)) {
            val source = fixture()
            val adapter = TestAdapter(tables)
            var reference = fixture()
            var actual: Bitmap? = null
            try {
                adapter.applyBase(reference)
                NativeColor.apply(reference, parameters, deferSharpen = hasWarp)
                if (hasWarp) reference = reference.warped().also { reference.recycle() }
                amounts.forEachIndexed { index, amount -> NativeColor.applyLut(reference, tables[index], amount) }
                if (hasWarp) NativeColor.finishSharpen(reference, 35.0)
                reference = reference.transformed().also { reference.recycle() }

                actual = render(source, parameters, hasWarp, tables, amounts, adapter)
                assertTrue(reference.sameAs(actual))
                assertEquals(
                    listOf("base") + (if (hasWarp) listOf("warp") else emptyList()) +
                        amounts.indices.map { "lut$it" },
                    adapter.events.drop(1),
                )
                assertTrue(source.isRecycled)
                assertTrue(adapter.replacements.all { it.isRecycled })
                assertFalse(actual.isRecycled)
            } finally {
                actual?.recycle()
                reference.recycle()
                if (!source.isRecycled) source.recycle()
            }
        }
    }

    @Test
    fun preservesCallbackFailureAndRecyclesReplacementsBeforeRecovery() {
        val parameters = ToneCodec.compile(RecipeDocument.empty())
        val source = fixture()
        val failure = IllegalStateException("LUT adapter failure")
        val throwing = object : TestAdapter() {
            override fun lut(index: Int): FloatArray = throw failure
        }
        val lut = CubeLut.fromSamples(2, FloatArray(24))
        try {
            render(source, parameters, true, listOf(lut), doubleArrayOf(1.0), throwing)
            fail("Expected LUT callback failure")
        } catch (actual: IllegalStateException) {
            assertSame(failure, actual)
            assertTrue(source.isRecycled)
            assertTrue(throwing.replacements.single().isRecycled)
        } finally {
            if (!source.isRecycled) source.recycle()
        }

        val cancelled = fixture()
        val cancelling = object : TestAdapter() {
            private var checks = 0
            override fun current() = ++checks < 6
        }
        try {
            render(cancelled, parameters, true, emptyList(), doubleArrayOf(), cancelling)
            fail("Expected cancellation after viewport")
        } catch (_: CancellationException) {
            assertTrue(cancelled.isRecycled)
            assertTrue(cancelling.replacements.single().isRecycled)
        } finally {
            if (!cancelled.isRecycled) cancelled.recycle()
        }

        val next = fixture()
        try {
            val output = render(next, parameters, false, emptyList(), doubleArrayOf(), TestAdapter())
            assertEquals(13, output.width)
            assertTrue(next.isRecycled)
            output.recycle()
        } finally {
            if (!next.isRecycled) next.recycle()
        }
    }

    private open class TestAdapter(private val tables: List<CubeLut> = emptyList()) : CpuRenderAdapters {
        val events = mutableListOf<String>()
        val replacements = mutableListOf<Bitmap>()
        override fun current() = true
        override fun applyBase(bitmap: Bitmap) {
            events += "base"
            bitmap.setPixel(2, 0, 0xff514683.toInt())
        }
        override fun warp(bitmap: Bitmap): Bitmap {
            events += "warp"
            return bitmap.warped().also { replacements += it }
        }
        override fun lut(index: Int): FloatArray {
            events += "lut$index"
            return tables[index].copySamples()
        }
    }

    private fun render(
        source: Bitmap,
        parameters: ToneParameters,
        warp: Boolean,
        tables: List<CubeLut>,
        amounts: DoubleArray,
        adapter: CpuRenderAdapters,
    ): Bitmap = NativeColor.runPipeline(
        source, parameters, warp, tables, amounts, 17, 12, 13, 9,
        ViewportSpec(left = 2.0 / 17, top = 1.0 / 12, right = 15.0 / 17, bottom = 10.0 / 12), adapter,
    )

    private fun fixture() = Bitmap.createBitmap(17, 12, Bitmap.Config.ARGB_8888).apply {
        for (y in 0 until height) for (x in 0 until width) {
            val argb = (255 shl 24) or (((x * 19 + y * 23) % 256) shl 16) or (((x * 31 + y * 3) % 256) shl 8) or (y * 17)
            setPixel(x, y, argb)
        }
    }

    companion object {
        private fun Bitmap.warped(): Bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { out ->
            for (y in 0 until height) for (x in 0 until width) out.setPixel(x, y, getPixel(width - 1 - x, y))
        }

        private fun Bitmap.transformed(): Bitmap = Bitmap.createBitmap(13, 9, Bitmap.Config.ARGB_8888).also { out ->
            for (y in 0 until out.height) for (x in 0 until out.width) out.setPixel(x, y, getPixel(x + 2, y + 1))
        }
    }
}
