package com.photobridge.engine.jpeg.meta

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

class SonyFocusMetadataTest {
    @Test
    fun defaultBoxAndOrientationMapping() {
        val point = SonyFocusMetadata.parse(jpeg(orientation = 1, maker = { abs -> rawMaker(abs) }))
        assertNotNull(point)
        point!!
        assertEquals(1, point.orientation)
        assertEquals(6000, point.referenceWidth)
        assertEquals(4000, point.referenceHeight)
        assertTrue(point.usedDefaultSize)
        assertNe(0.21f, point.frame.left)
        assertNe(0.19f, point.frame.top)
        assertNe(480f / 6000f, point.frame.width)
        assertNe(480f / 4000f, point.frame.height)

        val r180 = SonyFocusMetadata.parse(jpeg(orientation = 3, maker = { abs -> rawMaker(abs) }))!!
        assertNe(0.71f, r180.frame.left)
        assertNe(0.69f, r180.frame.top)
        assertNe(480f / 6000f, r180.frame.width)
        assertNe(480f / 4000f, r180.frame.height)

        val r90 = SonyFocusMetadata.parse(jpeg(orientation = 6, maker = { abs -> rawMaker(abs) }))!!
        assertNe(0.69f, r90.frame.left)
        assertNe(0.21f, r90.frame.top)
        assertNe(480f / 4000f, r90.frame.width)
        assertNe(480f / 6000f, r90.frame.height)

        val r270 = SonyFocusMetadata.parse(jpeg(orientation = 8, maker = { abs -> rawMaker(abs) }))!!
        assertNe(0.19f, r270.frame.left)
        assertNe(0.71f, r270.frame.top)
        assertNe(480f / 4000f, r270.frame.width)
        assertNe(480f / 6000f, r270.frame.height)
    }

    @Test
    fun focusKindDecidesDefaultShape() {
        val tracking = SonyFocusMetadata.parse(
            jpeg(orientation = 1, maker = { abs -> rawMaker(abs, areaMode = 0, afTracking = 2) }),
        )!!
        assertEquals(SonyFocusKind.TRACKING, tracking.kind)
        assertEquals(1, tracking.frames.size)
        assertNe(480f / 6000f, tracking.frame.width)

        val flexible = SonyFocusMetadata.parse(
            jpeg(orientation = 1, maker = { abs -> rawMaker(abs, areaMode = 3, afTracking = 0) }),
        )!!
        assertEquals(SonyFocusKind.FLEXIBLE_SPOT, flexible.kind)
        assertEquals(1, flexible.frames.size)
        assertNe(0.059375f, flexible.frame.width)
        assertNe(0.079437f, flexible.frame.height)
        assertNe((1500f - 6000f * 0.059375f / 2f) / 6000f, flexible.frame.left)
        assertNe((1000f - 4000f * 0.079437f / 2f) / 4000f, flexible.frame.top)

        val phase = SonyFocusMetadata.parse(
            jpeg(orientation = 1, maker = { abs -> rawMaker(abs, areaMode = 0, afTracking = 0) }),
        )!!
        assertEquals(SonyFocusKind.PHASE, phase.kind)
        assertEquals(16, phase.frames.size)
        val cellPx = (4000 * 0.0327f).roundToInt()
        assertNe(cellPx / 6000f, phase.frames.first().width)
        assertNe(cellPx / 4000f, phase.frames.first().height)
        val centerXs = phase.frames.map { it.left + it.width / 2f }.distinct()
        assertEquals(4, centerXs.size)
        assertNe(1500f / 6000f, centerXs.average().toFloat())
        assertNe(1000f / 4000f, phase.frames.map { it.top + it.height / 2f }.average().toFloat())
        val xs = centerXs.sorted()
        val step = 4000 * 0.042f / 6000f
        assertTrue(kotlin.math.abs((xs[1] - xs[0]) - step) < 1e-3f)

        val rotated = SonyFocusMetadata.parse(
            jpeg(orientation = 6, maker = { abs -> rawMaker(abs, areaMode = 0, afTracking = 0) }),
        )!!
        assertEquals(SonyFocusKind.PHASE, rotated.kind)
        assertEquals(16, rotated.frames.size)
        assertNe(cellPx / 6000f, rotated.frames.first().height)
        assertNe(cellPx / 4000f, rotated.frames.first().width)
    }

    @Test
    fun explicitFocusSizeWinsOverModeShape() {
        val explicit = SonyFocusMetadata.parse(
            jpeg(orientation = 1, maker = { abs -> rawMaker(abs, areaMode = 3, afTracking = 0, size = intArrayOf(120, 60, 257)) }),
        )!!
        assertEquals(SonyFocusKind.FLEXIBLE_SPOT, explicit.kind)
        assertTrue(!explicit.usedDefaultSize)
        assertEquals(1, explicit.frames.size)
        assertNe(120f / 6000f, explicit.frame.width)
    }

    @Test
    fun explicitFocusSizeIsUsedOnlyWhenValid() {
        val valid = SonyFocusMetadata.parse(
            jpeg(orientation = 6, maker = { abs -> rawMaker(abs, size = intArrayOf(120, 60, 257)) }),
        )!!
        assertTrue(!valid.usedDefaultSize)
        assertNe(60f / 4000f, valid.frame.width)
        assertNe(120f / 6000f, valid.frame.height)

        val invalid = SonyFocusMetadata.parse(
            jpeg(orientation = 1, maker = { abs -> rawMaker(abs, size = intArrayOf(120, 60, 1)) }),
        )!!
        assertTrue(invalid.usedDefaultSize)
        assertNe(480f / 6000f, invalid.frame.width)
    }

    @Test
    fun bigEndianAndMakerNoteVariants() {
        val bigEndian = SonyFocusMetadata.parse(
            jpeg(orientation = 6, little = false, maker = { abs -> rawMaker(abs, little = false) }),
        )!!
        assertNe(0.69f, bigEndian.frame.left)
        assertNe(0.21f, bigEndian.frame.top)

        val sonyPrefix = SonyFocusMetadata.parse(
            jpeg(
                orientation = 1,
                maker = { abs -> rawMaker(abs, prefix = "SONY DSC \u0000\u0000\u0000".toByteArray(Charsets.US_ASCII)) },
            ),
        )!!
        assertNe(0.21f, sonyPrefix.frame.left)

        val innerTiff = SonyFocusMetadata.parse(
            jpeg(orientation = 1, maker = { abs -> rawMaker(abs, innerTiff = true) }),
        )!!
        assertNe(0.21f, innerTiff.frame.left)

        val innerTiffBig = SonyFocusMetadata.parse(
            jpeg(
                orientation = 1,
                little = false,
                maker = { abs -> rawMaker(abs, little = false, innerTiff = true, offsetBase = "inner") },
            ),
        )!!
        assertNe(0.21f, innerTiffBig.frame.left)

        val outerTiffBase = SonyFocusMetadata.parse(
            jpeg(
                orientation = 1,
                maker = { abs -> rawMaker(abs, innerTiff = true, offsetBase = "tiff") },
            ),
        )!!
        assertNe(0.21f, outerTiffBase.frame.left)

        val ifdRelative = SonyFocusMetadata.parse(
            jpeg(
                orientation = 1,
                maker = { abs -> rawMaker(abs, prefix = ByteArray(12), offsetBase = "ifd") },
            ),
        )!!
        assertNe(0.21f, ifdRelative.frame.left)
    }

    @Test
    fun makerNoteInIfd0AndReferenceFallback() {
        val inIfd0 = SonyFocusMetadata.parse(
            jpeg(orientation = 1, makerInExif = false, maker = { abs -> rawMaker(abs) }),
        )!!
        assertNe(0.21f, inIfd0.frame.left)

        val zeroRef = SonyFocusMetadata.parse(
            jpeg(
                orientation = 1,
                includeDimensions = false,
                maker = { abs -> rawMaker(abs, point = intArrayOf(0, 0, 1500, 1000)) },
            ),
        )!!
        assertEquals(6000, zeroRef.referenceWidth)
        assertEquals(4000, zeroRef.referenceHeight)
        assertNe(480f / 6000f, zeroRef.frame.width)
        assertNe(480f / 4000f, zeroRef.frame.height)
        assertNe(0.21f, zeroRef.frame.left)
    }

    @Test
    fun zeroCountMakerEntryAndOuterTiffRelativeFocusLocation() {
        val prefix = "SONY DSC \u0000\u0000\u0000".toByteArray(Charsets.US_ASCII)
        val point = SonyFocusMetadata.parse(
            jpeg(
                orientation = 1,
                maker = { abs ->
                    rawMaker(
                        abs,
                        prefix = prefix,
                        offsetBase = "tiff",
                        zeroCountTag = 0x2001,
                        size = intArrayOf(120, 60, 257),
                    )
                },
            ),
        )
        assertNotNull(point)
        point!!
        assertEquals(6000, point.referenceWidth)
        assertEquals(4000, point.referenceHeight)
        assertTrue(!point.usedDefaultSize)
        assertNe(0.24f, point.frame.left)
        assertNe(0.2425f, point.frame.top)
        assertNe(120f / 6000f, point.frame.width)
        assertNe(60f / 4000f, point.frame.height)
    }

    @Test
    fun manualAndDmfFocusModesAreRejected() {
        assertNull(SonyFocusMetadata.parse(jpeg(orientation = 1, maker = { abs -> rawMaker(abs, focusMode = 0) })))
        assertNull(SonyFocusMetadata.parse(jpeg(orientation = 1, maker = { abs -> rawMaker(abs, focusMode = 6) })))
        assertNull(SonyFocusMetadata.parse(jpeg(orientation = 1, maker = { abs -> rawMaker(abs, focusMode = null) })))
        assertNull(SonyFocusMetadata.parse(jpeg(orientation = 1, maker = { abs -> rawMaker(abs, focusMode = 1) })))
        for (mode in intArrayOf(2, 3, 4, 7)) {
            assertNotNull(
                SonyFocusMetadata.parse(jpeg(orientation = 1, maker = { abs -> rawMaker(abs, focusMode = mode) })),
            )
        }
    }

    @Test
    fun invalidOrMissingMetadataReturnsNull() {
        assertNull(SonyFocusMetadata.parse(ByteArray(0)))
        assertNull(SonyFocusMetadata.parse(ByteArray(1024)))
        assertNull(SonyFocusMetadata.parse(jpeg(orientation = 1, maker = null)))
        assertNull(
            SonyFocusMetadata.parse(
                jpeg(orientation = 1, maker = { abs -> rawMaker(abs, point = intArrayOf(6000, 4000, 0, 0)) }),
            ),
        )
        assertNull(
            SonyFocusMetadata.parse(
                jpeg(orientation = 1, maker = { abs -> rawMaker(abs, point = intArrayOf(6000, 4000, 7000, 1000)) }),
            ),
        )
        assertNull(
            SonyFocusMetadata.parse(
                jpeg(orientation = 1, maker = { abs -> rawMaker(abs).copyOf(20) }),
            ),
        )
    }

    private fun assertNe(expected: Float, actual: Float) {
        assertEquals(expected, actual, 1e-4f)
    }

    private data class RawTag(
        val tag: Int,
        val type: Int = 3,
        val count: Int,
        val values: IntArray,
    )

    private fun rawMaker(
        makerAbs: Int,
        little: Boolean = true,
        prefix: ByteArray = ByteArray(0),
        innerTiff: Boolean = false,
        offsetBase: String = "maker",
        point: IntArray? = intArrayOf(6000, 4000, 1500, 1000),
        size: IntArray? = null,
        focusMode: Int? = 2,
        areaMode: Int? = null,
        afTracking: Int? = null,
        zeroCountTag: Int? = null,
    ): ByteArray {
        val tags = buildList {
            if (zeroCountTag != null) add(RawTag(zeroCountTag, 7, 0, IntArray(0)))
            focusMode?.let { add(RawTag(0x201B, 1, 1, intArrayOf(it))) }
            areaMode?.let { add(RawTag(0x201C, 1, 1, intArrayOf(it))) }
            afTracking?.let { add(RawTag(0x2021, 1, 1, intArrayOf(it))) }
            point?.let { add(RawTag(0x2027, 3, it.size, it)) }
            size?.let { add(RawTag(0x2037, 3, it.size, it)) }
        }
        val encoded = tags.map { tag ->
            val itemSize = when (tag.type) {
                1, 6, 7 -> 1
                3, 8 -> 2
                4, 9, 11 -> 4
                else -> error("unsupported type ${tag.type}")
            }
            val bytes = ByteArray(tag.count * itemSize)
            for (i in 0 until tag.count) {
                val value = tag.values.getOrElse(i) { 0 }
                if (itemSize == 1) {
                    bytes[i] = value.toByte()
                } else if (itemSize == 2) {
                    val lo = (value and 0xFF).toByte()
                    val hi = ((value shr 8) and 0xFF).toByte()
                    bytes[i * 2] = if (little) lo else hi
                    bytes[i * 2 + 1] = if (little) hi else lo
                } else {
                    for (b in 0 until 4) {
                        val shift = if (little) b * 8 else (3 - b) * 8
                        bytes[i * 4 + b] = ((value shr shift) and 0xFF).toByte()
                    }
                }
            }
            bytes
        }
        val headerLen = prefix.size + if (innerTiff) 8 else 0
        val dataStart = headerLen + 2 + tags.size * 12 + 4
        val out = ByteArrayOutputStream()
        out.write(prefix)
        if (innerTiff) {
            out.write(if (little) byteArrayOf(0x49, 0x49, 0x2A, 0x00) else byteArrayOf(0x4D, 0x4D, 0x00, 0x2A))
            writeU32(out, 8, little)
        }
        writeU16(out, tags.size, little)
        var cursor = dataStart
        for ((index, tag) in tags.withIndex()) {
            val bytes = encoded[index]
            writeU16(out, tag.tag, little)
            writeU16(out, tag.type, little)
            writeU32(out, tag.count, little)
            if (bytes.size <= 4) {
                out.write(bytes)
                out.write(ByteArray(4 - bytes.size))
            } else {
                val baseAbs = when (offsetBase) {
                    "maker" -> makerAbs
                    "ifd" -> makerAbs + headerLen
                    "inner" -> makerAbs + prefix.size
                    "tiff" -> 0
                    else -> error("unknown base $offsetBase")
                }
                writeU32(out, (makerAbs + cursor) - baseAbs, little)
                cursor += bytes.size
            }
        }
        writeU32(out, 0, little)
        for (bytes in encoded) {
            if (bytes.size > 4) out.write(bytes)
        }
        return out.toByteArray()
    }

    private fun jpeg(
        orientation: Int,
        little: Boolean = true,
        includeDimensions: Boolean = true,
        makerInExif: Boolean = true,
        maker: ((Int) -> ByteArray)?,
    ): ByteArray {
        val tiff = buildTiff(orientation, little, includeDimensions, makerInExif, maker)
        val exifPayload = ByteArrayOutputStream().apply {
            write("Exif\u0000\u0000".toByteArray(Charsets.US_ASCII))
            write(tiff)
        }.toByteArray()
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0xFF.toByte(), 0xD8.toByte()))
        out.write(0xFF)
        out.write(0xE1)
        writeU16(out, exifPayload.size + 2, false)
        out.write(exifPayload)
        out.write(0xFF)
        out.write(0xC0)
        writeU16(out, 17, false)
        out.write(8)
        writeU16(out, 4000, false)
        writeU16(out, 6000, false)
        out.write(3)
        out.write(ByteArray(9))
        out.write(byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
        return out.toByteArray()
    }

    private fun buildTiff(
        orientation: Int,
        little: Boolean,
        includeDimensions: Boolean,
        makerInExif: Boolean,
        makerFactory: ((Int) -> ByteArray)?,
    ): ByteArray {
        val makerProbe = makerFactory?.invoke(0)
        val ifd0Count = 2 + (if (includeDimensions) 2 else 0) + (if (!makerInExif && makerProbe != null) 1 else 0)
        val exifCount = (if (includeDimensions) 2 else 0) + (if (makerInExif && makerProbe != null) 1 else 0)
        val ifd0TableLen = 2 + ifd0Count * 12 + 4
        val exifTableLen = if (exifCount > 0) 2 + exifCount * 12 + 4 else 0
        val exifAbs = 8 + ifd0TableLen
        val makerAbs = exifAbs + exifTableLen
        val maker = makerFactory?.invoke(makerAbs) ?: ByteArray(0)
        check(maker.size == (makerProbe?.size ?: 0))
        val out = ByteArrayOutputStream()
        out.write(if (little) byteArrayOf(0x49, 0x49, 0x2A, 0x00) else byteArrayOf(0x4D, 0x4D, 0x00, 0x2A))
        writeU32(out, 8, little)
        writeU16(out, ifd0Count, little)
        writeEntry(out, little, 0x0112, 3, 1, byteArrayOf(orientation.toByte(), 0), inlineShort = orientation)
        if (includeDimensions) {
            writeEntry(out, little, 0x0100, 4, 1, u32Bytes(6000, little))
            writeEntry(out, little, 0x0101, 4, 1, u32Bytes(4000, little))
        }
        if (exifCount > 0) writeEntry(out, little, 0x8769, 4, 1, u32Bytes(exifAbs, little))
        if (!makerInExif && makerProbe != null) {
            writeEntry(out, little, 0x927C, 7, maker.size, u32Bytes(makerAbs, little))
            out.write(ByteArray(4))
        } else {
            out.write(ByteArray(4))
        }
        if (exifCount > 0) {
            writeU16(out, exifCount, little)
            if (includeDimensions) {
                writeEntry(out, little, 0xA002, 4, 1, u32Bytes(6000, little))
                writeEntry(out, little, 0xA003, 4, 1, u32Bytes(4000, little))
            }
            if (makerInExif && makerProbe != null) {
                writeEntry(out, little, 0x927C, 7, maker.size, u32Bytes(makerAbs, little))
            }
            out.write(ByteArray(4))
        }
        out.write(maker)
        return out.toByteArray()
    }

    private fun writeEntry(
        out: ByteArrayOutputStream,
        little: Boolean,
        tag: Int,
        type: Int,
        count: Int,
        value: ByteArray,
        inlineShort: Int? = null,
    ) {
        writeU16(out, tag, little)
        writeU16(out, type, little)
        writeU32(out, count, little)
        if (inlineShort != null) {
            out.write(if (little) byteArrayOf(inlineShort.toByte(), (inlineShort shr 8).toByte()) else byteArrayOf((inlineShort shr 8).toByte(), inlineShort.toByte()))
            out.write(ByteArray(2))
        } else {
            out.write(value.copyOf(4))
        }
    }

    private fun u32Bytes(value: Int, little: Boolean): ByteArray =
        if (little) {
            byteArrayOf(value.toByte(), (value shr 8).toByte(), (value shr 16).toByte(), (value shr 24).toByte())
        } else {
            byteArrayOf((value shr 24).toByte(), (value shr 16).toByte(), (value shr 8).toByte(), value.toByte())
        }

    private fun writeU16(out: ByteArrayOutputStream, value: Int, little: Boolean) {
        if (little) {
            out.write(value and 0xFF)
            out.write((value shr 8) and 0xFF)
        } else {
            out.write((value shr 8) and 0xFF)
            out.write(value and 0xFF)
        }
    }

    private fun writeU32(out: ByteArrayOutputStream, value: Int, little: Boolean) {
        if (little) {
            out.write(value and 0xFF)
            out.write((value shr 8) and 0xFF)
            out.write((value shr 16) and 0xFF)
            out.write((value shr 24) and 0xFF)
        } else {
            out.write((value shr 24) and 0xFF)
            out.write((value shr 16) and 0xFF)
            out.write((value shr 8) and 0xFF)
            out.write(value and 0xFF)
        }
    }
}
