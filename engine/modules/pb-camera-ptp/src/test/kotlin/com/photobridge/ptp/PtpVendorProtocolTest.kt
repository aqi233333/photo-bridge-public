package com.photobridge.ptp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PtpVendorProtocolTest {

    private fun bytes(vararg v: Int): ByteArray = ByteArray(v.size) { v[it].toByte() }

    private fun u16(v: Int): ByteArray =
        byteArrayOf((v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())

    private fun u32(v: Long): ByteArray {
        val b = ByteArray(4)
        for (i in 0..3) b[i] = ((v shr (8 * i)) and 0xFF).toByte()
        return b
    }

    private fun putU16(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte()
        b[off + 1] = ((v shr 8) and 0xFF).toByte()
    }

    private fun putU32(b: ByteArray, off: Int, v: Long) {
        for (i in 0..3) b[off + i] = ((v shr (8 * i)) and 0xFF).toByte()
    }

    private fun record(type: Int, payload: ByteArray): ByteArray {
        val out = ByteArray(8 + payload.size)
        putU32(out, 0, out.size.toLong())
        putU32(out, 4, type.toLong())
        System.arraycopy(payload, 0, out, 8, payload.size)
        return out
    }

    private val jpeg = bytes(0xFF, 0xD8, 0x01, 0x02, 0x03, 0xFF, 0xD9)


    @Test
    fun jpegExtractFindsBoundedStreamAndRejectsMissingEoi() {
        val wrapped = bytes(0x00, 0x11) + jpeg + bytes(0x22, 0x33)
        assertArrayEquals(jpeg, JpegExtract.find(wrapped))
        assertNull(JpegExtract.find(bytes(0x00, 0xFF, 0xD8, 0x01, 0x02)))
        assertNull(JpegExtract.find(bytes(1, 2, 3)))
        assertArrayEquals(bytes(0xFF, 0xD8, 0xFF, 0xD9), JpegExtract.find(bytes(0xFF, 0xD8, 0xFF, 0xD9)))
    }

    @Test
    fun jpegExtractToEndKeepsTrailingBytes() {
        val data = bytes(0x00, 0xFF, 0xD8, 1, 2, 3)
        val out = JpegExtract.findToEnd(data)
        assertArrayEquals(bytes(0xFF, 0xD8, 1, 2, 3), out)
        assertNull(JpegExtract.findToEnd(bytes(1, 2, 3)))
        assertNull(JpegExtract.findToEnd(bytes(0xFF, 0xD8, 1)))
    }


    @Test
    fun canonEventsParsePropertyObjectAndStopAtSentinel() {
        val prop1 = record(PtpConstants.EVENT_CANON_PROPERTY_CHANGED, u32(0xD1B1) + u32(1))
        val prop2 = record(PtpConstants.EVENT_CANON_PROPERTY_CHANGED, u32(0xD1B0) + u32(3))
        val name = "IMG_0001.CR3".toByteArray(Charsets.US_ASCII)
        val len = 0x28 + name.size + 1
        val obj = ByteArray(len)
        putU32(obj, 0, len.toLong())
        putU32(obj, 4, PtpConstants.EVENT_CANON_OBJECT_ADDED_EX.toLong())
        putU32(obj, 0x08, 0x1234L)
        putU32(obj, 0x0C, 0x10000001L)
        putU16(obj, 0x10, 0x3801)
        putU32(obj, 0x1C, 12345L)
        putU32(obj, 0x20, 0xFFFFFFFFL)
        System.arraycopy(name, 0, obj, 0x28, name.size)
        val terminator = record(0, ByteArray(0))

        val parsed = CanonProtocol.parseEvents(prop1 + obj + terminator + prop2)
        assertEquals(1, parsed.properties.size)
        assertEquals(0xD1B1, parsed.properties[0].code)
        assertArrayEquals(u32(1), parsed.properties[0].value)
        assertEquals(1, parsed.objects.size)
        val added = parsed.objects[0]
        assertEquals(0x1234L, added.handle)
        assertEquals(0x10000001L, added.storageId)
        assertEquals(0x3801, added.format)
        assertEquals(12345L, added.size)
        assertEquals(0xFFFFFFFFL, added.parent)
        assertEquals("IMG_0001.CR3", added.filename)
        assertFalse(parsed.isEmpty)
    }

    @Test
    fun canonEventsParseLongFilenameObjectAdded() {
        val name = "_K8A0597.JPG"
        val strLen = name.length + 1
        val buf = ByteArray(0x30 + 1 + strLen * 2)
        putU32(buf, 0, buf.size.toLong())
        putU32(buf, 4, PtpConstants.EVENT_CANON_OBJECT_ADDED_EX64_LFN.toLong())
        putU32(buf, 0x08, 0xA3384AA2L)
        putU32(buf, 0x0C, 0x00020001L)
        putU16(buf, 0x10, 0x3801)
        for (i in 0..7) buf[0x1C + i] = ((0x012D6863L shr (8 * i)) and 0xFF).toByte()
        putU32(buf, 0x24, 0xA3380000L)
        buf[0x30] = strLen.toByte()
        for (i in 0 until strLen) {
            val u = if (i < name.length) name[i].code else 0
            putU16(buf, 0x31 + i * 2, u)
        }

        val parsed = CanonProtocol.parseEvents(buf)
        assertEquals(1, parsed.objects.size)
        val added = parsed.objects[0]
        assertEquals(0xA3384AA2L, added.handle)
        assertEquals(0x00020001L, added.storageId)
        assertEquals(0x3801, added.format)
        assertEquals(0x012D6863L, added.size)
        assertEquals(0xA3380000L, added.parent)
        assertEquals(name, added.filename)
    }

    @Test
    fun canonEventsIgnoreShortOrTruncatedRecords() {
        assertTrue(CanonProtocol.parseEvents(bytes(1, 2, 3)).isEmpty)
        val huge = u32(1000) + u32(PtpConstants.EVENT_CANON_PROPERTY_CHANGED.toLong())
        assertTrue(CanonProtocol.parseEvents(huge).isEmpty)

        val shortObj = record(PtpConstants.EVENT_CANON_OBJECT_ADDED_EX, ByteArray(0x18))
        val prop = record(PtpConstants.EVENT_CANON_PROPERTY_CHANGED, u32(0xD1B1) + u32(1))
        val parsed = CanonProtocol.parseEvents(shortObj + prop)
        assertEquals(1, parsed.properties.size)
        assertEquals(0xD1B1, parsed.properties[0].code)
        assertTrue(parsed.objects.isEmpty())
    }

    @Test
    fun canonViewfinderExtractsJpegFromEnvelopeOrRaw() {
        val meta = record(3, bytes(1, 2, 3))
        val frame = record(11, bytes(0xAA, 0xBB) + jpeg)
        assertArrayEquals(jpeg, CanonProtocol.parseViewfinderJpeg(meta + frame))
        assertArrayEquals(jpeg, CanonProtocol.parseViewfinderJpeg(record(1, bytes(0) + jpeg)))
        assertArrayEquals(jpeg, CanonProtocol.parseViewfinderJpeg(record(9, jpeg + bytes(0x55))))
        assertArrayEquals(jpeg, CanonProtocol.parseViewfinderJpeg(jpeg))
        assertNull(CanonProtocol.parseViewfinderJpeg(record(9, bytes(1, 2, 3, 4))))
        assertNull(CanonProtocol.parseViewfinderJpeg(u32(0xFFFFFFFFL) + u32(11)))
    }

    @Test
    fun canonFolderEntriesParseOffsetsAndRejectBadSizes() {
        val content = ByteArray(52)
        val name = "IMG_0001.CR3".toByteArray(Charsets.US_ASCII)
        putU32(content, 0, 0x55L)
        putU32(content, 4, 0x10000001L)
        putU16(content, 8, 0x3801)
        putU32(content, 20, 200000L)
        System.arraycopy(name, 0, content, 32, name.size)
        putU32(content, 48, 1_767_225_600L)

        val entries = CanonProtocol.parseFolderEntries(u32(1) + u32(56) + content)
        assertEquals(1, entries.size)
        val e = entries[0]
        assertEquals(0x55L, e.handle)
        assertEquals(0x10000001L, e.storageId)
        assertEquals(0x3801, e.format)
        assertEquals(200000L, e.size)
        assertEquals("IMG_0001.CR3", e.filename)
        assertEquals(1_767_225_600L, e.timeSeconds)

        assertTrue(CanonProtocol.parseFolderEntries(u32(1) + u32(55) + ByteArray(60)).isEmpty())
        assertTrue(CanonProtocol.parseFolderEntries(u32(0) + u32(56) + content).isEmpty())
        assertTrue(CanonProtocol.parseFolderEntries(u32(1_000_001L) + u32(56) + content).isEmpty())
        assertTrue(CanonProtocol.parseFolderEntries(u32(1) + u32(1000) + content).isEmpty())
        assertEquals("", CanonProtocol.formatCaptureTime(0))
        assertEquals(15, CanonProtocol.formatCaptureTime(1_767_225_600L).length)
    }

    @Test
    fun canonEvfOutputMaskUsesExpectedBits() {
        assertTrue(CanonEvfOutput.sendsToHost(CanonEvfOutput.PC))
        assertTrue(CanonEvfOutput.sendsToHost(CanonEvfOutput.PC_SMALL))
        assertTrue(CanonEvfOutput.sendsToHost(0x80000000L or CanonEvfOutput.PC))
        assertFalse(CanonEvfOutput.sendsToHost(CanonEvfOutput.TFT))
        assertEquals(3L, CanonEvfOutput.settled(0x80000003L))
        assertEquals(2L, CanonEvfOutput.startValue(0L))
        assertEquals(3L, CanonEvfOutput.startValue(1L))
        assertEquals(3L, CanonEvfOutput.startValue(0x80000001L))

        assertEquals(1L, CanonEvfOutput.remember(1L, null))
        assertEquals(1L, CanonEvfOutput.stopValue(1L, 3L))
        assertNull(CanonEvfOutput.remember(3L, null))
        assertEquals(1L, CanonEvfOutput.remember(3L, 1L))
        assertEquals(1L, CanonEvfOutput.stopValue(null, 3L))
        assertNull(CanonEvfOutput.stopValue(null, 1L))
        assertEquals(1L, CanonEvfOutput.stopValue(null, null))
    }


    @Test
    fun panasonicPropertyPayloadsRoundTrip() {
        val value = u32(0x800003E8L)
        val resp = PanasonicProtocol.parseGetPropertyResponse(
            u32(PtpConstants.PANASONIC_PROP_SHUTTER_SPEED) + u32(value.size.toLong()) + value)
        assertEquals(PtpConstants.PANASONIC_PROP_SHUTTER_SPEED, resp?.code)
        assertArrayEquals(value, resp?.value)

        assertNull(PanasonicProtocol.parseGetPropertyResponse(bytes(1, 2, 3)))
        assertNull(PanasonicProtocol.parseGetPropertyResponse(
            u32(1) + u32(100) + ByteArray(4)))

        val set = PanasonicProtocol.buildSetPropertyData(0x02000030L, bytes(1, 2, 3))
        val expected = u32(0x02000030L) + u16(3) + u16(0) + bytes(1, 2, 3)
        assertArrayEquals(expected, set)
    }

    @Test
    fun panasonicShutterWaitUsesHighBitAndCapsRunawayValues() {
        assertEquals(1000L, PanasonicProtocol.shutterWaitMs(0xFFFFFFFFL))
        assertEquals(1000L, PanasonicProtocol.shutterWaitMs(0x000003E8L))
        assertEquals(2000L, PanasonicProtocol.shutterWaitMs(0x800003E8L))
        assertEquals(1000L, PanasonicProtocol.shutterWaitMs(0x80000000L))
        assertEquals(1000L, PanasonicProtocol.shutterWaitMs(0x8001FFFFL))
        assertEquals(121000L, PanasonicProtocol.shutterWaitMs(0x8001D4C0L))
    }


    @Test
    fun nikonLiveViewProhibitReasonPriorityAndUnknownBits() {
        assertNull(NikonProtocol.liveViewProhibitReason(0L))
        assertNull(NikonProtocol.liveViewProhibitReason(1L shl 24))
        assertEquals("电池电量耗尽", NikonProtocol.liveViewProhibitReason((1L shl 8) or (1L shl 17)))
        assertEquals("相机温度过高", NikonProtocol.liveViewProhibitReason(1L shl 17))
        assertEquals("TTL 测光错误", NikonProtocol.liveViewProhibitReason(1L shl 9))
        assertEquals("正在反光板预升", NikonProtocol.liveViewProhibitReason(1L shl 22))
        assertEquals("镜头光圈未到最小", NikonProtocol.liveViewProhibitReason(1L shl 5))
        assertEquals("正在处理拍摄操作", NikonProtocol.liveViewProhibitReason(1L shl 15))
        assertEquals("序列错误", NikonProtocol.liveViewProhibitReason(1L shl 2))
        assertEquals("曝光模式不是 P/A/S/M", NikonProtocol.liveViewProhibitReason(1L shl 31))
        assertEquals("B 门警告", NikonProtocol.liveViewProhibitReason(1L shl 21))
        assertEquals("存储卡未格式化", NikonProtocol.liveViewProhibitReason(1L shl 20))
        assertEquals("存储卡错误", NikonProtocol.liveViewProhibitReason(1L shl 19))
        assertEquals("存储卡受保护", NikonProtocol.liveViewProhibitReason(1L shl 18))
        assertEquals("记录目标卡不可写", NikonProtocol.liveViewProhibitReason(1L shl 14))
        assertEquals("SDRAM 中有未取出的图像", NikonProtocol.liveViewProhibitReason(1L shl 12))
        assertEquals("快门已全按", NikonProtocol.liveViewProhibitReason(1L shl 4))
        assertEquals("原因码 0x00000001", NikonProtocol.liveViewProhibitReason(1L))
        assertEquals("相机温度过高", NikonProtocol.liveViewProhibitReason((1L shl 24) or (1L shl 17)))
    }


    @Test
    fun vendorsTableMapsAllFourNewVendors() {
        val expected = mapOf(
            1193 to (VendorKind.CANON to "Canon"),
            1200 to (VendorKind.NIKON to "Nikon"),
            1227 to (VendorKind.FUJIFILM to "Fujifilm"),
            1242 to (VendorKind.PANASONIC to "Panasonic"),
            1356 to (VendorKind.SONY to "Sony"),
        )
        for ((vid, pair) in expected) {
            val entry = Vendors.forUsbVid(vid)
            assertEquals(pair.first, entry?.kind)
            assertEquals(pair.second, entry?.name)
            assertTrue(entry?.implemented == true)
        }
        val olympus = Vendors.forUsbVid(1972)
        assertEquals(VendorKind.OTHER, olympus?.kind)
        assertFalse(olympus?.implemented == true)

        val transport = object : PtpTransport {
            override fun write(bytes: ByteArray, timeoutMs: Int): Int = -1
            override fun read(max: Int, timeoutMs: Int): ByteArray? = null
            override fun readInterrupt(max: Int, timeoutMs: Int): ByteArray? = null
            override fun close() {}
        }
        val session = PtpSession(transport)
        assertTrue(Vendors.makeCamera(VendorKind.CANON, session) is CanonCamera)
        assertTrue(Vendors.makeCamera(VendorKind.FUJIFILM, session) is FujifilmCamera)
        assertTrue(Vendors.makeCamera(VendorKind.PANASONIC, session) is PanasonicCamera)
        assertTrue(Vendors.makeCamera(VendorKind.NIKON, session) is NikonCamera)
        assertTrue(Vendors.makeCamera(VendorKind.SONY, session) is SonyCamera)
        assertNull(Vendors.makeCamera(VendorKind.OTHER, session))
    }
}
