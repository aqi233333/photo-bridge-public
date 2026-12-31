package com.photobridge.app.prototype.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CurvePreviewQueueTest {
    @Test
    fun slowRenderCoalescesMotionAndStopsWhenUnchanged() {
        val queue = CurvePreviewQueue()
        queue.changed()
        assertEquals(0L, queue.poll(0, false))
        repeat(200) {
            queue.changed()
            assertNull(queue.poll(it.toLong(), true))
        }
        assertEquals(0L, queue.poll(200, false))
        assertNull(queue.poll(400, false))
    }

    @Test
    fun fastRenderWaitsUnlessFingerReleased() {
        val queue = CurvePreviewQueue()
        queue.changed()
        assertEquals(0L, queue.poll(0, false))
        queue.changed()
        assertEquals(60L, queue.poll(20, false))
        assertEquals(0L, queue.poll(80, false))
        queue.changed()
        queue.finish()
        assertNull(queue.poll(85, true))
        assertEquals(0L, queue.poll(90, false))
        assertNull(queue.poll(160, false))
    }

    @Test
    fun switchingPhotoDropsPendingWork() {
        val queue = CurvePreviewQueue()
        queue.changed()
        queue.finish()
        queue.reset()
        assertNull(queue.poll(10, false))
    }
}
