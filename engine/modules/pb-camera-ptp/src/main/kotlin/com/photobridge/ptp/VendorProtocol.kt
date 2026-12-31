package com.photobridge.ptp

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object JpegExtract {
    fun find(data: ByteArray): ByteArray? {
        var start = -1
        for (i in 0 until data.size - 1) {
            if (data[i] == 0xFF.toByte() && data[i + 1] == 0xD8.toByte()) {
                start = i
                break
            }
        }
        if (start < 0) return null
        for (i in data.size - 2 downTo start + 2) {
            if (data[i] == 0xFF.toByte() && data[i + 1] == 0xD9.toByte()) {
                return data.copyOfRange(start, i + 2)
            }
        }
        return null
    }

    fun findToEnd(data: ByteArray): ByteArray? {
        var start = -1
        for (i in 0 until data.size - 1) {
            if (data[i] == 0xFF.toByte() && data[i + 1] == 0xD8.toByte()) {
                start = i
                break
            }
        }
        if (start < 0 || data.size - start < 4) return null
        return data.copyOfRange(start, data.size)
    }
}

private fun le16(b: ByteArray, off: Int): Int =
    (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

private fun le32(b: ByteArray, off: Int): Long {
    var v = 0L
    for (i in 3 downTo 0) v = (v shl 8) or (b[off + i].toLong() and 0xFF)
    return v
}

private fun le64(b: ByteArray, off: Int): Long {
    var v = 0L
    for (i in 7 downTo 0) v = (v shl 8) or (b[off + i].toLong() and 0xFF)
    return v
}

object CanonProtocol {
    data class PropertyChange(val code: Int, val value: ByteArray)
    data class ObjectAdded(
        val handle: Long,
        val storageId: Long,
        val format: Int,
        val size: Long,
        val parent: Long,
        val filename: String,
    )
    data class Events(val properties: List<PropertyChange>, val objects: List<ObjectAdded>) {
        val isEmpty: Boolean get() = properties.isEmpty() && objects.isEmpty()
    }
    data class FolderEntry(
        val handle: Long,
        val storageId: Long,
        val format: Int,
        val size: Long,
        val filename: String,
        val timeSeconds: Long,
    )

    fun buildSetPropertyData(propCode: Int, payload: ByteArray): ByteArray =
        ByteWriter().u32(8L + payload.size).u32(propCode.toLong()).bytes(payload).take()

    fun parseEvents(data: ByteArray): Events {
        val props = ArrayList<PropertyChange>()
        val objects = ArrayList<ObjectAdded>()
        var pos = 0
        while (pos + 8 <= data.size) {
            val len = le32(data, pos)
            val type = le32(data, pos + 4).toInt()
            if (len < 8 || len > data.size - pos) break
            val end = pos + len.toInt()
            if (len == 8L && type == 0) break
            when (type) {
                PtpConstants.EVENT_CANON_PROPERTY_CHANGED -> {
                    if (len >= 12) {
                        val prop = le32(data, pos + 0x08).toInt()
                        val value = data.copyOfRange(pos + 0x0C, end)
                        props.add(PropertyChange(prop, value))
                    }
                }
                PtpConstants.EVENT_CANON_OBJECT_ADDED_EX -> {
                    if (len >= 0x29) {
                        objects.add(ObjectAdded(
                            handle = le32(data, pos + 0x08),
                            storageId = le32(data, pos + 0x0C),
                            format = le16(data, pos + 0x10),
                            size = le32(data, pos + 0x1C),
                            parent = le32(data, pos + 0x20),
                            filename = cString(data, pos + 0x28, end),
                        ))
                    }
                }
                PtpConstants.EVENT_CANON_OBJECT_ADDED_EX64 -> {
                    if (len >= 0x2D) {
                        objects.add(ObjectAdded(
                            handle = le32(data, pos + 0x08),
                            storageId = le32(data, pos + 0x0C),
                            format = le16(data, pos + 0x10),
                            size = le32(data, pos + 0x1C),
                            parent = le32(data, pos + 0x24),
                            filename = cString(data, pos + 0x2C, end),
                        ))
                    }
                }
                PtpConstants.EVENT_CANON_OBJECT_ADDED_EX64_LFN -> {
                    if (len >= 0x31) {
                        objects.add(ObjectAdded(
                            handle = le32(data, pos + 0x08),
                            storageId = le32(data, pos + 0x0C),
                            format = le16(data, pos + 0x10),
                            size = le64(data, pos + 0x1C),
                            parent = le32(data, pos + 0x24),
                            filename = ptpStringAt(data, pos + 0x30, end),
                        ))
                    }
                }
            }
            pos = end
        }
        return Events(props, objects)
    }

    fun parseViewfinderJpeg(data: ByteArray): ByteArray? {
        if (data.size >= 2 && data[0] == 0xFF.toByte() && data[1] == 0xD8.toByte()) {
            JpegExtract.find(data)?.let { return it }
        }
        var pos = 0
        while (pos + 8 <= data.size) {
            val len = le32(data, pos)
            val type = le32(data, pos + 4).toInt()
            if (len < 8 || len > data.size - pos) break
            val payloadStart = pos + 8
            val payloadEnd = pos + len.toInt()
            if (type == 1 || type == 9 || type == 11) {
                val jpeg = if (type == 9) {
                    if (payloadEnd - payloadStart >= 2 &&
                        data[payloadStart] == 0xFF.toByte() &&
                        data[payloadStart + 1] == 0xD8.toByte()
                    ) {
                        JpegExtract.find(data.copyOfRange(payloadStart, payloadEnd))
                    } else null
                } else {
                    JpegExtract.find(data.copyOfRange(payloadStart, payloadEnd))
                }
                if (jpeg != null) return jpeg
            }
            pos = payloadEnd
        }
        return JpegExtract.find(data)
    }

    fun parseFolderEntries(data: ByteArray): List<FolderEntry> {
        if (data.size < 4) return emptyList()
        val count = le32(data, 0)
        if (count <= 0 || count > 1_000_000L) return emptyList()
        val out = ArrayList<FolderEntry>(minOf(count, 4096L).toInt())
        var pos = 4
        var parsed = 0L
        while (parsed < count && pos + 4 <= data.size) {
            val entrySize = le32(data, pos)
            if (entrySize < 56 || entrySize > data.size - pos) break
            val c = pos + 4
            val handle = le32(data, c)
            val storageId = le32(data, c + 4)
            val format = le16(data, c + 8)
            val size = le32(data, c + 20)
            val filename = cString(data, c + 32, c + 45)
            val time = le32(data, c + 48)
            out.add(FolderEntry(handle, storageId, format, size, filename, time))
            pos += entrySize.toInt()
            parsed++
        }
        return out
    }

    fun formatCaptureTime(seconds: Long): String {
        if (seconds <= 0L) return ""
        return try {
            SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US).format(Date(seconds * 1000L))
        } catch (e: Exception) {
            ""
        }
    }

    private fun cString(data: ByteArray, start: Int, end: Int): String {
        if (start >= end) return ""
        var e = start
        while (e < end && data[e].toInt() != 0) e++
        return String(data, start, e - start, Charsets.US_ASCII).trim()
    }

    private fun ptpStringAt(data: ByteArray, at: Int, end: Int): String {
        if (at >= end) return ""
        val n = data[at].toInt() and 0xFF
        if (n <= 0) return ""
        val start = at + 1
        if (start + n * 2 > end) return cString(data, start, end)
        val sb = StringBuilder(n)
        for (i in 0 until n) {
            val u = le16(data, start + i * 2)
            if (u == 0) break
            sb.append(u.toChar())
        }
        return sb.toString()
    }
}

object CanonEvfOutput {
    const val TFT = 0x01L
    const val PC = 0x02L
    const val PC_SMALL = 0x08L
    const val TRANSITION_FLAG = 0x80000000L
    private const val SETTLED_MASK = 0x7FFFFFFFL

    fun settled(reading: Long): Long = reading and SETTLED_MASK
    fun sendsToHost(reading: Long): Boolean = (settled(reading) and (PC or PC_SMALL)) != 0L
    fun startValue(current: Long?): Long = settled(current ?: 0L) or PC

    fun remember(current: Long?, remembered: Long?): Long? =
        if (current != null && !sendsToHost(current)) settled(current) else remembered

    fun stopValue(remembered: Long?, current: Long?): Long? = when {
        remembered != null -> remembered
        current != null && !sendsToHost(current) -> null
        else -> TFT
    }
}

object PanasonicProtocol {
    data class Property(val code: Long, val value: ByteArray)

    fun parseGetPropertyResponse(data: ByteArray): Property? {
        if (data.size < 8) return null
        val code = le32(data, 0)
        val size = le32(data, 4)
        if (size < 0 || size > data.size - 8) return null
        return Property(code, data.copyOfRange(8, 8 + size.toInt()))
    }

    fun buildSetPropertyData(code: Long, value: ByteArray): ByteArray {
        require(value.size <= 0xFFFF) { "松下属性值过长: ${value.size}" }
        return ByteWriter().u32(code).u16(value.size).u16(0).bytes(value).take()
    }

    fun shutterWaitMs(raw: Long): Long {
        if (raw == 0xFFFFFFFFL || (raw and 0x80000000L) == 0L) return 1000L
        val ms = raw and 0x7FFFFFFFL
        return if (ms <= 120_000L) ms + 1000L else 1000L
    }
}

object NikonProtocol {
    private const val LENS_RETRACTING = 24
    private const val KNOWN_MASK =
        (1L shl 8) or (1L shl 17) or (1L shl 9) or (1L shl 22) or (1L shl 5) or
            (1L shl 15) or (1L shl 2) or (1L shl 31) or (1L shl 21) or (1L shl 20) or
            (1L shl 19) or (1L shl 18) or (1L shl 14) or (1L shl 12) or (1L shl 4)

    fun liveViewProhibitReason(condition: Long): String? {
        fun bit(n: Int) = (condition and (1L shl n)) != 0L
        return when {
            bit(8) -> "电池电量耗尽"
            bit(17) -> "相机温度过高"
            bit(9) -> "TTL 测光错误"
            bit(22) -> "正在反光板预升"
            bit(5) -> "镜头光圈未到最小"
            bit(15) -> "正在处理拍摄操作"
            bit(2) -> "序列错误"
            bit(31) -> "曝光模式不是 P/A/S/M"
            bit(21) -> "B 门警告"
            bit(20) -> "存储卡未格式化"
            bit(19) -> "存储卡错误"
            bit(18) -> "存储卡受保护"
            bit(14) -> "记录目标卡不可写"
            bit(12) -> "SDRAM 中有未取出的图像"
            bit(4) -> "快门已全按"
            else -> {
                val unknown = condition and KNOWN_MASK.inv() and (1L shl LENS_RETRACTING).inv()
                if (unknown != 0L) String.format(Locale.US, "原因码 0x%08X", condition) else null
            }
        }
    }
}
