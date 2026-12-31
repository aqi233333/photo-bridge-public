package com.photobridge.app.prototype.data

import java.util.zip.CRC32

data class ZpposeEntryInfo(
    val index: Int,
    val name: String,
    val category: Int,
    val flags: Int,
    val angle: Int,
    val dataOffset: Int,
    val dataLength: Int,
) {
    val portraitSource: Boolean get() = (flags and 1) != 0
}

class ZpposeBundle internal constructor(
    internal val bytes: ByteArray,
    val entries: List<ZpposeEntryInfo>,
) {
    fun decodeMask(index: Int): ByteArray? {
        val entry = entries.getOrNull(index) ?: return null
        return Zppose.decodeMask(bytes, entry.dataOffset, entry.dataLength)
    }
}

data class PoseRendered(
    val width: Int,
    val height: Int,
    val pixels: IntArray,
)

object Zppose {
    const val WIDTH = 640
    const val HEIGHT = 480
    const val MASK_BYTES = WIDTH * HEIGHT / 4
    const val HEADER_SIZE = 32
    const val ENTRY_SIZE = 48
    const val MAX_ENTRIES = 255
    const val MAX_BYTES = 2 * 1024 * 1024
    const val VERSION = 1
    private const val CATEGORY_MAX = 5
    private const val ANGLE_MAX = 6
    private val MAGIC = byteArrayOf('Z'.code.toByte(), 'P'.code.toByte(), 'P'.code.toByte(), 'O'.code.toByte(), 'S'.code.toByte(), '0'.code.toByte(), '1'.code.toByte(), 0)

    fun parse(bytes: ByteArray): ZpposeBundle? {
        if (bytes.size < HEADER_SIZE || bytes.size > MAX_BYTES) return null
        for (i in MAGIC.indices) if (bytes[i] != MAGIC[i]) return null
        if (u32(bytes, 8) != VERSION.toLong()) return null
        val count = u16(bytes, 12)
        val width = u16(bytes, 14)
        val height = u16(bytes, 16)
        if (count !in 1..MAX_ENTRIES || width != WIDTH || height != HEIGHT) return null
        if (u32(bytes, 28) != crc32(bytes, 0, 28)) return null
        val tableEnd = HEADER_SIZE.toLong() + count.toLong() * ENTRY_SIZE
        if (tableEnd > bytes.size) return null

        val entries = ArrayList<ZpposeEntryInfo>(count)
        for (i in 0 until count) {
            val base = HEADER_SIZE + i * ENTRY_SIZE
            var nameLength = 0
            while (nameLength < 32 && bytes[base + nameLength].toInt() != 0) nameLength++
            val name = String(bytes, base, nameLength, Charsets.UTF_8).trim()
            val category = u8(bytes, base + 32)
            val flags = u8(bytes, base + 33)
            val angle = u8(bytes, base + 34)
            if (category > CATEGORY_MAX || angle > ANGLE_MAX) return null
            val offset = u32(bytes, base + 36)
            val length = u32(bytes, base + 40)
            val expectedCrc = u32(bytes, base + 44)
            if (length <= 0 || offset < tableEnd || offset + length > bytes.size) return null
            val offsetInt = offset.toInt()
            val lengthInt = length.toInt()
            if (crc32(bytes, offsetInt, lengthInt) != expectedCrc) return null
            if (decodeMask(bytes, offsetInt, lengthInt) == null) return null
            entries += ZpposeEntryInfo(
                index = i,
                name = name,
                category = category,
                flags = flags,
                angle = angle,
                dataOffset = offsetInt,
                dataLength = lengthInt,
            )
        }
        return ZpposeBundle(bytes, entries)
    }

    fun decodeMask(data: ByteArray, offset: Int, length: Int): ByteArray? {
        if (offset < 0 || length <= 0 || offset.toLong() + length > data.size) return null
        val out = ByteArray(MASK_BYTES)
        val end = offset + length
        var pos = offset
        var outPos = 0
        while (pos < end) {
            val op = data[pos++].toInt() and 0xFF
            val tag = op ushr 6
            val arg = op and 0x3F
            when (tag) {
                0 -> {
                    val run = arg + 1
                    if (outPos + run > MASK_BYTES) return null
                    outPos += run
                }
                1 -> {
                    if (pos >= end) return null
                    val low = data[pos++].toInt() and 0xFF
                    val run = ((arg shl 8) or low) + 1
                    if (outPos + run > MASK_BYTES) return null
                    outPos += run
                }
                2 -> {
                    if (pos >= end) return null
                    val value = data[pos++]
                    val run = arg + 2
                    if (outPos + run > MASK_BYTES) return null
                    out.fill(value, outPos, outPos + run)
                    outPos += run
                }
                3 -> {
                    val run = arg + 1
                    if (pos + run > end || outPos + run > MASK_BYTES) return null
                    System.arraycopy(data, pos, out, outPos, run)
                    pos += run
                    outPos += run
                }
            }
        }
        return if (outPos == MASK_BYTES) out else null
    }

    fun render(
        bundle: ZpposeBundle,
        index: Int,
        maxSide: Int,
        color: PoseColor = PoseColor.AMBER,
        alpha: PoseAlphaLevel = PoseAlphaLevel.A60,
    ): PoseRendered? {
        val entry = bundle.entries.getOrNull(index) ?: return null
        val mask = bundle.decodeMask(index) ?: return null
        return renderArgb(mask, entry.portraitSource, maxSide, color, alpha)
    }

    fun renderArgb(
        mask: ByteArray,
        portraitSrc: Boolean,
        maxSide: Int,
        color: PoseColor = PoseColor.AMBER,
        alpha: PoseAlphaLevel = PoseAlphaLevel.A60,
    ): PoseRendered? {
        if (mask.size < MASK_BYTES) return null
        val side = maxSide.coerceIn(16, 2048)
        val outWidth: Int
        val outHeight: Int
        if (portraitSrc) {
            outWidth = (side * HEIGHT / WIDTH).coerceAtLeast(1)
            outHeight = side
        } else {
            outWidth = side
            outHeight = (side * HEIGHT / WIDTH).coerceAtLeast(1)
        }
        val rgb = color.rgb and 0xFFFFFF
        val lut = intArrayOf(
            0,
            alpha.outlineAlpha shl 24,
            (alpha.mainAlpha shl 24) or rgb,
            (alpha.detailAlpha shl 24) or rgb,
        )
        val pixels = IntArray(outWidth * outHeight)
        for (dy in 0 until outHeight) {
            for (dx in 0 until outWidth) {
                val sxRange: IntRange
                val syRange: IntRange
                if (portraitSrc) {
                    val uprightX = sourceRange(dx, outWidth, HEIGHT)
                    val uprightY = sourceRange(dy, outHeight, WIDTH)
                    sxRange = (WIDTH - 1 - uprightY.last)..(WIDTH - 1 - uprightY.first)
                    syRange = uprightX
                } else {
                    sxRange = sourceRange(dx, outWidth, WIDTH)
                    syRange = sourceRange(dy, outHeight, HEIGHT)
                }
                var value = 0
                scan@ for (sy in syRange) {
                    for (sx in sxRange) {
                        value = mergePoseValue(value, maskValue(mask, sx, sy))
                        if (value == 2) break@scan
                    }
                }
                pixels[dy * outWidth + dx] = lut[value]
            }
        }
        return PoseRendered(outWidth, outHeight, pixels)
    }

    private fun sourceRange(dest: Int, destSize: Int, srcSize: Int): IntRange {
        val lo = (dest.toLong() * srcSize / destSize).toInt().coerceIn(0, srcSize - 1)
        val hi = (((dest + 1).toLong() * srcSize - 1) / destSize).toInt().coerceIn(lo, srcSize - 1)
        return lo..hi
    }

    private fun maskValue(mask: ByteArray, sx: Int, sy: Int): Int {
        val index = sy * WIDTH + sx
        return (mask[index shr 2].toInt() ushr ((index and 3) * 2)) and 3
    }

    private fun mergePoseValue(a: Int, b: Int): Int = when {
        a == 2 || b == 2 -> 2
        a == 3 || b == 3 -> 3
        a == 1 || b == 1 -> 1
        else -> 0
    }

    private fun crc32(bytes: ByteArray, offset: Int, length: Int): Long {
        val crc = CRC32()
        crc.update(bytes, offset, length)
        return crc.value
    }

    private fun u8(bytes: ByteArray, offset: Int): Int = bytes[offset].toInt() and 0xFF

    private fun u16(bytes: ByteArray, offset: Int): Int = u8(bytes, offset) or (u8(bytes, offset + 1) shl 8)

    private fun u32(bytes: ByteArray, offset: Int): Long =
        u8(bytes, offset).toLong() or
            (u8(bytes, offset + 1).toLong() shl 8) or
            (u8(bytes, offset + 2).toLong() shl 16) or
            (u8(bytes, offset + 3).toLong() shl 24)
}
