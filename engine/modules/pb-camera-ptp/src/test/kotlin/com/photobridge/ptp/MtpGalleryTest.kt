package com.photobridge.ptp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class MtpGalleryTest {
    private fun u16(v: Int) = byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())

    private fun u32(v: Long) = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(),
        ((v shr 24) and 0xFF).toByte(),
    )

    private fun strRecord(handle: Long, prop: Int, text: String): ByteArray {
        val utf16 = text.flatMap { listOf((it.code and 0xFF).toByte(), ((it.code shr 8) and 0xFF).toByte()) }
        return u32(handle) + u16(prop) + u16(0xFFFF) + byteArrayOf(text.length.toByte()) + utf16.toByteArray()
    }

    private fun u32Record(handle: Long, prop: Int, dataType: Int, value: Long): ByteArray =
        u32(handle) + u16(prop) + u16(dataType) + u32(value)

    private fun propList(vararg records: ByteArray): ByteArray =
        u32(records.size.toLong()) + records.reduce { a, b -> a + b }

    @Test fun parseMtpPropListSkipsPrefixAndDecodesMixedRecords() {
        val data = propList(
            strRecord(0x10001, 0xDC07, "DSC_0001.JPG"),
            u32Record(0x10001, 0xDC04, 0x0006, 123456),
            strRecord(0x10002, 0xDC08, "2026:12:15 10:00:00"),
            u32Record(0x10002, 0xDC87, 0x0006, 6000),
        )
        val records = parseMtpPropList(data)
        assertEquals(4, records.size)
        assertEquals(0x10001L, records[0].handle)
        assertEquals(0xDC07, records[0].propCode)
        assertEquals(0xFFFF, records[0].dataType)
        assertEquals("DSC_0001.JPG", decodeMtpString(records[0].raw))
        assertEquals(0xDC04, records[1].propCode)
        assertEquals(123456L, decodeMtpU32(records[1].raw))
        assertEquals("2026:12:15 10:00:00", decodeMtpString(records[2].raw))
        assertEquals(0xDC87, records[3].propCode)
        assertEquals(6000L, decodeMtpU32(records[3].raw))
    }

    @Test fun parseMtpPropListStopsOnTruncatedOrUnknownRecord() {
        val valid = strRecord(0x10, 0xDC07, "A.JPG")
        val unknown = u32(0x11) + u16(0xDC04) + u16(0x1234)
        val parsed = parseMtpPropList(propList(valid, unknown))
        assertEquals(1, parsed.size)
        assertEquals("A.JPG", decodeMtpString(parsed[0].raw))

        val truncated = propList(valid).copyOf(4 + 10)
        assertEquals(0, parseMtpPropList(truncated).size)
        assertTrue(parseMtpPropList(byteArrayOf(1, 2, 3)).isEmpty())
    }

    @Test fun decodeMtpStringStopsAtNulAndHandlesTruncation() {
        val raw = byteArrayOf(4, 'A'.code.toByte(), 0, 'B'.code.toByte(), 0, 0, 0, 'C'.code.toByte(), 0)
        assertEquals("AB", decodeMtpString(raw))
        val truncated = byteArrayOf(5, 'X'.code.toByte(), 0, 'Y'.code.toByte(), 0)
        assertEquals("XY", decodeMtpString(truncated))
        assertEquals("", decodeMtpString(null))
        assertEquals("", decodeMtpString(byteArrayOf()))
        assertEquals(42L, decodeMtpU32(u32(42)))
        assertEquals(null, decodeMtpU32(byteArrayOf(1, 2)))
    }

    @Test fun sanitizeMtpFileNameKeepsImageExtensionAndFallsBack() {
        assertEquals("DSC00001.ARW", sanitizeMtpFileName("DSC00001.ARW", 0x10))
        assertEquals("a_b.jpg", sanitizeMtpFileName("a/b.jpg", 0x10))
        assertEquals("_evil.jpg", sanitizeMtpFileName("..\\evil", 0x10))
        assertEquals("IMG_0000000A.jpg", sanitizeMtpFileName("...", 0xA))
        assertEquals("name.txt.jpg", sanitizeMtpFileName("name.txt", 0x10))
    }

    @Test fun captureTargetStaysInsideStagingAndKeepsRawSuffix() {
        val dir = Files.createTempDirectory("capture-target").toFile()
        try {
            val target = cameraTarget(dir, "../folder/file.ARW", 7L)
            assertEquals(dir.canonicalFile, target.canonicalFile.parentFile)
            assertEquals("ARW", target.extension)
            target.writeText("first")
            val next = cameraTarget(dir, "../folder/file.ARW", 7L)
            assertEquals(false, next.exists())
            assertEquals("first", target.readText())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun uniqueMtpTargetAvoidsOverwrite() {
        val dir = Files.createTempDirectory("mtp-target").toFile()
        try {
            assertEquals("a.jpg", uniqueMtpTarget(dir, "a.jpg").name)
            File(dir, "a.jpg").writeBytes(byteArrayOf(1))
            assertEquals("a (1).jpg", uniqueMtpTarget(dir, "a.jpg").name)
            File(dir, "a (1).jpg").writeBytes(byteArrayOf(1))
            assertEquals("a (2).jpg", uniqueMtpTarget(dir, "a.jpg").name)
            assertFalse(File(dir, "a (2).jpg").exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
