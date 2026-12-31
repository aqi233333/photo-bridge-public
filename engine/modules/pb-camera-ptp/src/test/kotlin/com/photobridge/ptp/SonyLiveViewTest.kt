package com.photobridge.ptp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SonyLiveViewTest {
    private val xmax = 655360L
    private val ymax = 491520L

    private data class E(val type: Int, val state: Int, val x: Long, val y: Long, val w: Long, val h: Long)

    private fun block(xmax: Long, ymax: Long, vararg entries: E): ByteArray {
        val w = ByteWriter().u32(xmax).u32(ymax).u16(entries.size).bytes(ByteArray(6))
        entries.forEach { e -> w.u16(e.type).u16(e.state).u32(0).u32(e.x).u32(e.y).u32(e.h).u32(e.w) }
        return w.take()
    }

    private fun meta(vararg blocks: ByteArray, version: Int = 0x64): ByteArray {
        val w = ByteWriter().u16(version).bytes(ByteArray(0x28 - 2))
        blocks.forEach { w.bytes(it) }
        return w.take()
    }

    private fun a7r4Meta(
        focus: List<E> = emptyList(),
        face: List<E> = emptyList(),
        tracking: List<E> = emptyList(),
        extra: List<E> = emptyList(),
    ): ByteArray = meta(
        block(0, 0),
        block(xmax, ymax, *focus.toTypedArray()),
        block(xmax, ymax, *face.toTypedArray()),
        block(xmax, ymax, *tracking.toTypedArray()),
        block(xmax, ymax, *extra.toTypedArray()),
    )

    @Test
    fun phaseGridKeepsAllSmallFrames() {
        val entries = (0 until 16).map { i ->
            val col = i % 4
            val row = i / 4
            E(2, 2, 80000L + col * 120000L, 70000L + row * 100000L, 14336L, 16077L)
        }
        val rects = SonyLiveView.parseFocus(a7r4Meta(focus = entries))
        assertEquals(16, rects.size)
        assertTrue(rects.all { it.kind == SonyLiveView.FocusKind.PHASE && it.focused })
        val first = rects.first()
        assertEquals(((80000.0 - 7168.0) / xmax).toFloat(), first.left, 1e-4f)
        assertEquals(((70000.0 - 8038.5) / ymax).toFloat(), first.top, 1e-4f)
        assertEquals(((80000.0 + 7168.0) / xmax).toFloat(), first.right, 1e-4f)
        assertEquals(((70000.0 + 8038.5) / ymax).toFloat(), first.bottom, 1e-4f)
    }

    @Test
    fun phaseGridBeyondLegacyCapIsParsed() {
        val entries = (0 until 300).map { i ->
            val col = i % 20
            val row = i / 20
            E(2, 2, col * 32768L + 16384L, row * 32768L + 16384L, 4000L, 4000L)
        }
        val rects = SonyLiveView.parseFocus(a7r4Meta(focus = entries))
        assertEquals(300, rects.size)
        assertEquals(300, rects.map { it.left to it.top }.toSet().size)
        assertTrue(rects.all { it.kind == SonyLiveView.FocusKind.PHASE && it.focused })
    }

    @Test
    fun flexibleSpotSizesComeFromMetadata() {
        val x = 327680L
        val y = 245760L
        fun size(w: Long, h: Long): Pair<Float, Float> {
            val rect = SonyLiveView.parseFocus(a7r4Meta(focus = listOf(E(6, 1, x, y, w, h)))).single()
            assertEquals(SonyLiveView.FocusKind.FLEXIBLE_SPOT, rect.kind)
            assertFalse(rect.focused)
            return (rect.right - rect.left) to (rect.bottom - rect.top)
        }
        val small = size(38912, 39045)
        val medium = size(77824, 78090)
        val large = size(155648, 156180)
        assertEquals(38912f / xmax, small.first, 1e-4f)
        assertEquals(39045f / ymax, small.second, 1e-4f)
        assertEquals(small.first * 2, medium.first, 1e-4f)
        assertEquals(small.first * 4, large.first, 1e-4f)
        assertEquals(small.second * 2, medium.second, 1e-4f)
        assertEquals(small.second * 4, large.second, 1e-4f)
    }

    @Test
    fun flexibleSpotFocusedContrastEntryMergesIntoOneRect() {
        val x = 200000L
        val y = 200000L
        val rects = SonyLiveView.parseFocus(
            a7r4Meta(
                focus = listOf(
                    E(6, 1, x, y, 38912, 39045),
                    E(8, 2, x, y, 38912, 39045),
                ),
            ),
        )
        val rect = rects.single()
        assertEquals(SonyLiveView.FocusKind.FLEXIBLE_SPOT, rect.kind)
        assertTrue(rect.focused)
    }

    @Test
    fun expandFlexibleSpotKeepsAssistFrame() {
        val rects = SonyLiveView.parseFocus(
            a7r4Meta(
                focus = listOf(
                    E(6, 1, 327680, 245760, 38912, 39045),
                    E(7, 1, 360000, 245760, 24000, 24000),
                ),
            ),
        )
        assertEquals(2, rects.size)
        assertTrue(rects.all { it.kind == SonyLiveView.FocusKind.FLEXIBLE_SPOT && !it.focused })
    }

    @Test
    fun trackingOnlyDrawsTargetAf() {
        val rects = SonyLiveView.parseFocus(
            a7r4Meta(
                tracking = listOf(
                    E(1, 1, 11111, 22222, 44444, 55555),
                    E(2, 2, 327680, 245760, 131072, 98304),
                ),
            ),
        )
        val rect = rects.single()
        assertEquals(SonyLiveView.FocusKind.TRACKING, rect.kind)
        assertTrue(rect.focused)
        assertEquals(((327680.0 - 65536.0) / xmax).toFloat(), rect.left, 1e-4f)
        assertEquals(((327680.0 + 65536.0) / xmax).toFloat(), rect.right, 1e-4f)
        assertEquals(((245760.0 - 49152.0) / ymax).toFloat(), rect.top, 1e-4f)
        assertEquals(((245760.0 + 49152.0) / ymax).toFloat(), rect.bottom, 1e-4f)
    }

    @Test
    fun trackingFallsBackToFocusWhenNoTargetAf() {
        val rects = SonyLiveView.parseFocus(
            a7r4Meta(
                focus = listOf(E(2, 2, 100000, 100000, 14336, 16077)),
                tracking = listOf(
                    E(1, 1, 0xFFFFFFFFL, 0xFFFFFFFFL, 0xFFFFFFFFL, 0xFFFFFFFFL),
                    E(1, 2, 123456, 234567, 50000, 50000),
                ),
            ),
        )
        val rect = rects.single()
        assertEquals(SonyLiveView.FocusKind.PHASE, rect.kind)
        assertTrue(rect.focused)
    }

    @Test
    fun trackingBlockTakesPriorityOverFocusBlock() {
        val rects = SonyLiveView.parseFocus(
            a7r4Meta(
                focus = listOf(E(2, 2, 100000, 100000, 14336, 16077)),
                tracking = listOf(E(2, 1, 327680, 245760, 131072, 98304)),
            ),
        )
        val rect = rects.single()
        assertEquals(SonyLiveView.FocusKind.TRACKING, rect.kind)
        assertFalse(rect.focused)
    }

    @Test
    fun wideFocusFrameKeepsItsMetadataBox() {
        val rect = SonyLiveView.parseFocus(
            a7r4Meta(focus = listOf(E(3, 3, 327680, 245760, 400000, 300000))),
        ).single()
        assertEquals(SonyLiveView.FocusKind.OTHER, rect.kind)
        assertFalse(rect.focused)
    }

    @Test
    fun malformedMetadataFailsSafely() {
        assertTrue(SonyLiveView.parseFocus(ByteArray(0)).isEmpty())
        assertTrue(SonyLiveView.parseFocus(ByteArray(0x28)).isEmpty())
        assertTrue(SonyLiveView.parseFocus(a7r4Meta()).isEmpty())

        val one = E(2, 2, 100000, 100000, 14336, 16077)
        assertTrue(SonyLiveView.parseFocus(meta(block(xmax, ymax, one), version = 0x27)).isEmpty())

        val good = a7r4Meta(focus = listOf(one))
        assertTrue(SonyLiveView.parseFocus(good.copyOf(0x28 + 16 + 16 + 10)).isEmpty())

        val badCount = good.copyOf()
        java.nio.ByteBuffer.wrap(badCount).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putShort(0x28 + 16 + 8, 0xFFFF.toShort())
        assertTrue(SonyLiveView.parseFocus(badCount).isEmpty())
    }

    @Test
    fun envelopeExtractsJpegAndFocus() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        val padded = jpeg + byteArrayOf(0xFF.toByte(), 0xFF.toByte())
        val meta = a7r4Meta(tracking = listOf(E(2, 2, 327680, 245760, 131072, 98304)))
        val payload = ByteWriter()
            .u32(16)
            .u32(padded.size.toLong())
            .u32(16L + padded.size)
            .u32(meta.size.toLong())
            .bytes(padded)
            .bytes(meta)
            .take()
        val frame = SonyLiveView.parse(payload)!!
        assertTrue(frame.jpeg.contentEquals(jpeg))
        assertEquals(SonyLiveView.FocusKind.TRACKING, frame.focus.single().kind)
    }
}
