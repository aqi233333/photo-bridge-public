package com.photobridge.app.prototype.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32

class ZpposeTest {
    @Test
    fun parsesValidBundleAndValidatesHeader() {
        val mask = patternedMask()
        val bundle = Zppose.parse(buildBundle(listOf(entry("pose_a", rleEncode(mask)))))
        assertNotNull(bundle)
        bundle!!
        assertEquals(1, bundle.entries.size)
        val info = bundle.entries[0]
        assertEquals("pose_a", info.name)
        assertEquals(0, info.category)
        assertEquals(2, info.angle)
        assertTrue(info.portraitSource)
        assertTrue(bundle.decodeMask(0)!!.contentEquals(mask))

        val bytes = buildBundle(listOf(entry("pose_a", rleEncode(mask))))
        assertNull(Zppose.parse(bytes.copyOf().also { it[0] = 'X'.code.toByte() }))
        assertNull(Zppose.parse(bytes.copyOf().also { it[28] = (it[28].toInt() xor 0xFF).toByte() }))
        assertNull(Zppose.parse(bytes.copyOf().also { it[8] = 2 }))
        assertNull(Zppose.parse(bytes.copyOf(bytes.size - 1)))
        assertNull(Zppose.parse(ByteArray(31)))
        assertNull(Zppose.parse(ByteArray(64)))
    }

    @Test
    fun rejectsCorruptPayloadCrcAndInvalidRle() {
        val data = rleEncode(patternedMask())
        val bytes = buildBundle(listOf(entry("pose_a", data)))
        val tableEnd = 32 + 48
        val broken = bytes.copyOf().also { it[tableEnd + 5] = (it[tableEnd + 5].toInt() xor 0x01).toByte() }
        assertNull(Zppose.parse(broken))

        val badRle = byteArrayOf(0xC0.toByte(), 0x01)
        assertNotNull(buildBundle(listOf(entry("bad", badRle))))
        assertNull(Zppose.parse(buildBundle(listOf(entry("bad", badRle)))))
    }

    @Test
    fun rleDecodeHandlesZeroRepeatLiteralAndRejectsOverflow() {
        val mask = patternedMask()
        val decoded = Zppose.decodeMask(rleEncode(mask), 0, rleEncode(mask).size)
        assertNotNull(decoded)
        assertTrue(decoded!!.contentEquals(mask))

        val zeros = ByteArray(Zppose.MASK_BYTES)
        val zeroRle = rleEncode(zeros)
        assertTrue(Zppose.decodeMask(zeroRle, 0, zeroRle.size)!!.contentEquals(zeros))

        val overflow = byteArrayOf(0x40, 0xFF.toByte(), 0x40, 0xFF.toByte(), 0x40, 0xFF.toByte(), 0x40, 0xFF.toByte(), 0x40, 0xFF.toByte())
        assertNull(Zppose.decodeMask(overflow, 0, overflow.size))

        val missingValue = byteArrayOf(0x80.toByte())
        assertNull(Zppose.decodeMask(missingValue, 0, missingValue.size))
        val shortLiteral = byteArrayOf(0xC3.toByte(), 0x01)
        assertNull(Zppose.decodeMask(shortLiteral, 0, shortLiteral.size))
        val shortZeroRun = byteArrayOf(0x40)
        assertNull(Zppose.decodeMask(shortZeroRun, 0, shortZeroRun.size))
    }

    @Test
    fun rendersPortraitMaskRotatedUpright() {
        val mask = ByteArray(Zppose.MASK_BYTES)
        val sourceIndex = 240 * Zppose.WIDTH + 639
        mask[sourceIndex shr 2] = (2 shl ((sourceIndex and 3) * 2)).toByte()
        val portrait = Zppose.renderArgb(mask, portraitSrc = true, maxSide = 64)!!
        assertEquals(48, portrait.width)
        assertEquals(64, portrait.height)
        assertEquals(0x99FFAA00.toInt(), portrait.pixels[0 * portrait.width + 24])
        assertEquals(0, portrait.pixels[63 * portrait.width + 0])
        assertTrue(portrait.pixels.count { it != 0 } in 1..3)

        val landscape = Zppose.renderArgb(mask, portraitSrc = false, maxSide = 64)!!
        assertEquals(64, landscape.width)
        assertEquals(48, landscape.height)
        val landscapeFull = Zppose.renderArgb(mask, portraitSrc = false, maxSide = 640)!!
        assertEquals(0x99FFAA00.toInt(), landscapeFull.pixels[240 * landscapeFull.width + 639])
    }

    @Test
    fun rendersMaskValuesToAmberHierarchy() {
        val mask = ByteArray(Zppose.MASK_BYTES)
        mask[0] = 0x39
        val rendered = Zppose.renderArgb(mask, portraitSrc = false, maxSide = 640)!!
        assertEquals(640, rendered.width)
        assertEquals(480, rendered.height)
        assertEquals(0x66000000, rendered.pixels[0])
        assertEquals(0x99FFAA00.toInt(), rendered.pixels[1])
        assertEquals(0x44FFAA00, rendered.pixels[2])
        assertEquals(0, rendered.pixels[3])
    }

    @Test
    fun rendersSelectedColorAndAlphaLevel() {
        val mask = ByteArray(Zppose.MASK_BYTES)
        mask[0] = 0x39
        val green = Zppose.renderArgb(mask, portraitSrc = false, maxSide = 640, PoseColor.GREEN, PoseAlphaLevel.A85)!!
        assertEquals(0x99000000.toInt(), green.pixels[0])
        assertEquals(0xDD44DD88.toInt(), green.pixels[1])
        assertEquals(0x6644DD88, green.pixels[2])
        assertEquals(0, green.pixels[3])

        val low = Zppose.renderArgb(mask, portraitSrc = false, maxSide = 640, PoseColor.CYAN, PoseAlphaLevel.A25)!!
        assertEquals(0x33000000, low.pixels[0])
        assertEquals(0x4444CCFF, low.pixels[1])
        assertEquals(0x1144CCFF, low.pixels[2])
    }

    @Test
    fun downscaleMergesLayersByPriority() {
        val mask = ByteArray(Zppose.MASK_BYTES)
        setMaskPixel(mask, 0, 0, 1)
        setMaskPixel(mask, 1, 0, 3)
        setMaskPixel(mask, 2, 0, 2)
        setMaskPixel(mask, 40, 0, 1)
        setMaskPixel(mask, 41, 0, 3)
        setMaskPixel(mask, 80, 0, 1)
        val rendered = Zppose.renderArgb(mask, portraitSrc = false, maxSide = 16)!!
        assertEquals(16, rendered.width)
        assertEquals(12, rendered.height)
        assertEquals(0x99FFAA00.toInt(), rendered.pixels[0])
        assertEquals(0x44FFAA00, rendered.pixels[1])
        assertEquals(0x66000000, rendered.pixels[2])
        assertEquals(0, rendered.pixels[3])
    }

    private fun setMaskPixel(mask: ByteArray, sx: Int, sy: Int, value: Int) {
        val index = sy * Zppose.WIDTH + sx
        val byteIndex = index shr 2
        val shift = (index and 3) * 2
        val current = mask[byteIndex].toInt() and 0xFF
        mask[byteIndex] = ((current and (3 shl shift).inv()) or (value shl shift)).toByte()
    }

    @Test
    fun renderRejectsInvalidInputs() {
        assertNull(Zppose.renderArgb(ByteArray(16), false, 64))
        val bundle = Zppose.parse(buildBundle(listOf(entry("only", rleEncode(ByteArray(Zppose.MASK_BYTES))))))!!
        assertNull(Zppose.render(bundle, 1, 64))
        assertNull(Zppose.render(bundle, -1, 64))
    }

    @Test
    fun realDownloadedSampleIfProvided() {
        val path = System.getenv("ZPPOSE_SAMPLE") ?: return
        val file = File(path)
        assumeTrue(file.isFile)
        val bundle = Zppose.parse(file.readBytes())
        assertNotNull(bundle)
        bundle!!
        assertEquals(237, bundle.entries.size)
        assertTrue(bundle.entries.all { it.portraitSource && it.angle == 0 })
        val rendered = Zppose.render(bundle, 0, 480)
        assertNotNull(rendered)
        assertEquals(360, rendered!!.width)
        assertEquals(480, rendered.height)
        assertTrue(rendered.pixels.any { it != 0 })
    }

    private data class TestEntry(
        val name: String,
        val data: ByteArray,
        val category: Int = 0,
        val flags: Int = 1,
        val angle: Int = 2,
    )

    private fun entry(name: String, data: ByteArray): TestEntry = TestEntry(name, data)

    private fun patternedMask(): ByteArray {
        val mask = ByteArray(Zppose.MASK_BYTES)
        mask[0] = 0x39
        mask[1] = 0xE4.toByte()
        mask[100] = 0xAA.toByte()
        mask[101] = 0xAA.toByte()
        mask[102] = 0xAA.toByte()
        mask[Zppose.MASK_BYTES - 1] = 0xFF.toByte()
        return mask
    }

    private fun rleEncode(mask: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var i = 0
        while (i < mask.size) {
            val value = mask[i].toInt() and 0xFF
            if (value == 0) {
                var run = 0
                while (i + run < mask.size && mask[i + run].toInt() == 0 && run < 16384) run++
                val n = run - 1
                if (n <= 0x3F) {
                    out.write(n)
                } else {
                    out.write(0x40 or (n shr 8))
                    out.write(n and 0xFF)
                }
                i += run
            } else {
                var run = 1
                while (i + run < mask.size && (mask[i + run].toInt() and 0xFF) == value && run < 65) run++
                if (run >= 2) {
                    out.write(0x80 or (run - 2))
                    out.write(value)
                    i += run
                } else {
                    var len = 1
                    while (i + len < mask.size && len < 64) {
                        val next = mask[i + len].toInt() and 0xFF
                        if (next == 0) break
                        if (i + len + 1 < mask.size && (mask[i + len + 1].toInt() and 0xFF) == next) break
                        len++
                    }
                    out.write(0xC0 or (len - 1))
                    out.write(mask, i, len)
                    i += len
                }
            }
        }
        return out.toByteArray()
    }

    private fun buildBundle(entries: List<TestEntry>): ByteArray {
        val count = entries.size
        val header = ByteArray(Zppose.HEADER_SIZE)
        val magic = byteArrayOf('Z'.code.toByte(), 'P'.code.toByte(), 'P'.code.toByte(), 'O'.code.toByte(), 'S'.code.toByte(), '0'.code.toByte(), '1'.code.toByte(), 0)
        System.arraycopy(magic, 0, header, 0, magic.size)
        putU32(header, 8, 1)
        putU16(header, 12, count)
        putU16(header, 14, Zppose.WIDTH)
        putU16(header, 16, Zppose.HEIGHT)
        putU32(header, 28, crc32(header, 0, 28))

        val tableEnd = Zppose.HEADER_SIZE + count * Zppose.ENTRY_SIZE
        val out = ByteArrayOutputStream()
        out.write(header)
        var offset = tableEnd
        val payloads = ArrayList<ByteArray>()
        entries.forEach { item ->
            val entry = ByteArray(Zppose.ENTRY_SIZE)
            val nameBytes = item.name.toByteArray(Charsets.UTF_8)
            System.arraycopy(nameBytes, 0, entry, 0, minOf(nameBytes.size, 31))
            entry[32] = item.category.toByte()
            entry[33] = item.flags.toByte()
            entry[34] = item.angle.toByte()
            putU32(entry, 36, offset)
            putU32(entry, 40, item.data.size)
            putU32(entry, 44, crc32(item.data, 0, item.data.size))
            out.write(entry)
            payloads += item.data
            offset += item.data.size
        }
        payloads.forEach { out.write(it) }
        return out.toByteArray()
    }

    private fun crc32(bytes: ByteArray, offset: Int, length: Int): Long {
        val crc = CRC32()
        crc.update(bytes, offset, length)
        return crc.value
    }

    private fun putU16(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = value.toByte()
        bytes[offset + 1] = (value shr 8).toByte()
    }

    private fun putU32(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = value.toByte()
        bytes[offset + 1] = (value shr 8).toByte()
        bytes[offset + 2] = (value shr 16).toByte()
        bytes[offset + 3] = (value shr 24).toByte()
    }

    private fun putU32(bytes: ByteArray, offset: Int, value: Long) {
        bytes[offset] = value.toByte()
        bytes[offset + 1] = (value shr 8).toByte()
        bytes[offset + 2] = (value shr 16).toByte()
        bytes[offset + 3] = (value shr 24).toByte()
    }
}
