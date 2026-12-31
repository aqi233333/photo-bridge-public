package com.photobridge.ptp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SonyPropertyDataTest {
    @Test
    fun extendedDescriptorsSkipStringsAndConsumeSecondaryEnums() {
        val data = ByteWriter()
            .u32(3).u32(0)
            .u16(0xD22C).u16(4).u8(1).u8(1).u16(0).u16(0x101)
            .u8(2).u16(2).u16(1).u16(0x101).u16(3).u16(1).u16(0x101).u16(0x204)
            .u16(0xD223).u16(0xFFFF).u8(0).u8(1).u8(0).u8(2).u16(65).u16(0).u8(0)
            .u16(0xD25A).u16(2).u8(1).u8(1).u8(0).u8(1).u8(2).u16(2).u8(0).u8(1)
            .take()
        val props = parseSonyPropertyData(data, extended = true)
        val area = props.getValue(0xD22C)
        assertEquals(0x101L, area.current)
        assertEquals(listOf(1L, 0x101L), area.values)
        assertFalse(props.containsKey(0xD223))
        assertEquals(1L, props.getValue(0xD25A).current)
    }

    @Test
    fun legacyDescriptorsKeepEnumAndSignedRange() {
        val data = ByteWriter()
            .u32(2).u32(0)
            .u16(0x5004).u16(2).u8(1).u8(1).u8(0).u8(2).u8(2).u16(2).u8(2).u8(16)
            .u16(0xD2D1).u16(3).u8(1).u8(1).u16(0).u16(0xFFFF)
            .u8(1).u16(0xFFF9).u16(7).u16(1)
            .take()
        val props = parseSonyPropertyData(data, extended = false)
        assertEquals(listOf(2L, 16L), props.getValue(0x5004).values)
        assertEquals(-1L, props.getValue(0xD2D1).current)
        assertEquals(listOf(-7L, 7L, 1L), props.getValue(0xD2D1).range)
    }
}
