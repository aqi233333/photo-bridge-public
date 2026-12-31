package com.photobridge.app.prototype.data

import com.photobridge.core.model.CubeLut
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CubeLutSamplerTest {
    private fun identity(size: Int): CubeLut {
        val samples = FloatArray(size * size * size * 3)
        var index = 0
        for (b in 0 until size) {
            for (g in 0 until size) {
                for (r in 0 until size) {
                    samples[index++] = r.toFloat() / (size - 1)
                    samples[index++] = g.toFloat() / (size - 1)
                    samples[index++] = b.toFloat() / (size - 1)
                }
            }
        }
        return CubeLut.fromSamples(size, samples)
    }

    private fun invert(size: Int): CubeLut {
        val samples = FloatArray(size * size * size * 3)
        var index = 0
        for (b in 0 until size) {
            for (g in 0 until size) {
                for (r in 0 until size) {
                    samples[index++] = 1f - r.toFloat() / (size - 1)
                    samples[index++] = 1f - g.toFloat() / (size - 1)
                    samples[index++] = 1f - b.toFloat() / (size - 1)
                }
            }
        }
        return CubeLut.fromSamples(size, samples)
    }

    @Test
    fun identityLutPreservesRgbAndAlpha() {
        val input = intArrayOf(0xFF336699.toInt(), 0x80402010.toInt())
        val out = CubeLutSampler.applyPixels(input, identity(2), 1f)
        assertEquals(0xFF336699.toInt(), out[0])
        assertEquals(0x80402010.toInt(), out[1])
    }

    @Test
    fun invertLutFlipsChannels() {
        val out = CubeLutSampler.applyPixels(
            intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF336699.toInt()),
            invert(2),
            1f,
        )
        assertEquals(0xFFFFFFFF.toInt(), out[0])
        assertEquals(0xFF000000.toInt(), out[1])
        assertEquals(0xFFCC9966.toInt(), out[2])
    }

    @Test
    fun zeroAmountReturnsCopyWithoutChanges() {
        val input = intArrayOf(0xFF123456.toInt())
        val out = CubeLutSampler.applyPixels(input, invert(2), 0f)
        assertNotSame(input, out)
        assertEquals(input[0], out[0])
    }

    @Test
    fun amountBlendsBetweenOriginalAndLut() {
        val out = CubeLutSampler.applyPixels(intArrayOf(0xFF000000.toInt()), invert(2), 0.5f)
        val red = (out[0] shr 16) and 0xFF
        val green = (out[0] shr 8) and 0xFF
        val blue = out[0] and 0xFF
        assertTrue(red in 126..129)
        assertTrue(green in 126..129)
        assertTrue(blue in 126..129)
        assertEquals(0xFF, (out[0] ushr 24) and 0xFF)
    }
}
