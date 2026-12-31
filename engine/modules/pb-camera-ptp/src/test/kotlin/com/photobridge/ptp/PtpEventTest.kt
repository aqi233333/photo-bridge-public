package com.photobridge.ptp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PtpEventTest {
    @Test
    fun decodesInterruptEventParams() {
        val raw = ByteWriter()
            .u32(16)
            .u16(PtpConstants.CONTAINER_EVENT)
            .u16(0xC202)
            .u32(0xFFFFFFFFL)
            .u32(0xFFFFC001L)
            .take()
        val event = decodeEventContainer(raw)!!
        assertEquals(0xC202, event.code)
        assertEquals(0xFFFFFFFFL, event.txn)
        assertArrayEquals(longArrayOf(0xFFFFC001L), event.params)
    }

    @Test
    fun rejectsNonEventContainer() {
        val raw = ByteWriter()
            .u32(12)
            .u16(PtpConstants.CONTAINER_RESP)
            .u16(0x2001)
            .u32(1)
            .take()
        assertNull(decodeEventContainer(raw))
    }
}
