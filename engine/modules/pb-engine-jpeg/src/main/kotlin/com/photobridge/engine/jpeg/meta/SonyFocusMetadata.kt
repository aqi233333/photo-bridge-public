package com.photobridge.engine.jpeg.meta

import java.io.File
import kotlin.math.roundToInt

data class FocusFrame(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
)

data class SonyFocusPoint(
    val frame: FocusFrame,
    val orientation: Int,
    val referenceWidth: Int,
    val referenceHeight: Int,
    val usedDefaultSize: Boolean,
    val kind: SonyFocusKind = SonyFocusKind.SINGLE,
    val frames: List<FocusFrame> = listOf(frame),
)

enum class SonyFocusKind { TRACKING, FLEXIBLE_SPOT, PHASE, SINGLE }

object SonyFocusMetadata {
    private const val TAG_ORIENTATION = 0x0112
    private const val TAG_IMAGE_WIDTH = 0x0100
    private const val TAG_IMAGE_LENGTH = 0x0101
    private const val TAG_EXIF_IFD = 0x8769
    private const val TAG_MAKER_NOTE = 0x927C
    private const val TAG_PIXEL_X = 0xA002
    private const val TAG_PIXEL_Y = 0xA003
    private const val SONY_TAG_FOCUS_MODE = 0x201B
    private const val SONY_TAG_AF_AREA_MODE = 0x201C
    private const val SONY_TAG_AF_TRACKING = 0x2021
    private const val SONY_TAG_FOCUS_POINT = 0x2027
    private const val SONY_TAG_FOCUS_SIZE = 0x2037
    private const val DEFAULT_FOCUS_SIZE_RATIO = 0.12f
    private const val FLEXIBLE_SPOT_WIDTH_RATIO = 0.059375f
    private const val FLEXIBLE_SPOT_HEIGHT_RATIO = 0.079437f
    private const val PHASE_CELL_SIZE_RATIO = 0.0327f
    private const val PHASE_GRID_STEP_RATIO = 0.042f
    private const val PHASE_GRID_ROWS = 4
    private const val PHASE_GRID_COLUMNS = 4
    private const val FOCUS_SIZE_VALID = 257

    fun parse(jpeg: ByteArray): SonyFocusPoint? =
        runCatching { parseInternal(jpeg) }.getOrNull()

    fun parse(file: File): SonyFocusPoint? =
        runCatching { if (file.isFile) parseInternal(file.readBytes()) else null }.getOrNull()

    private data class Entry(val tag: Int, val type: Int, val count: Int, val valueFieldAbs: Int)

    private data class MakerCandidate(
        val ifdAbs: Int,
        val valueBase: Int,
        val limitEnd: Int,
        val little: Boolean,
    )

    private data class FocusValues(
        val referenceWidth: Int,
        val referenceHeight: Int,
        val centerX: Int,
        val centerY: Int,
        val width: Int?,
        val height: Int?,
        val areaMode: Int?,
        val afTracking: Int?,
    )

    private fun parseInternal(jpeg: ByteArray): SonyFocusPoint? {
        if (jpeg.size < 4 || u8(jpeg, 0) != 0xFF || u8(jpeg, 1) != 0xD8) return null
        var exifStart = -1
        var exifEnd = -1
        var sofWidth = 0
        var sofHeight = 0
        var pos = 2
        while (pos + 1 < jpeg.size) {
            if (u8(jpeg, pos) != 0xFF) break
            var markerPos = pos
            while (markerPos < jpeg.size && u8(jpeg, markerPos) == 0xFF) markerPos++
            if (markerPos >= jpeg.size) break
            val marker = u8(jpeg, markerPos)
            pos = markerPos + 1
            if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7) continue
            if (marker == 0xD9 || marker == 0xDA) break
            if (pos + 2 > jpeg.size) break
            val length = u16be(jpeg, pos)
            if (length < 2 || pos + length > jpeg.size) break
            val payload = pos + 2
            val payloadLength = length - 2
            if (marker == 0xE1 && exifStart < 0 && payloadLength >= 6 && isExif(jpeg, payload)) {
                exifStart = payload + 6
                exifEnd = payload + payloadLength
            } else if (marker in SOF_MARKERS && sofWidth == 0 && payloadLength >= 5) {
                sofHeight = u16be(jpeg, payload + 1)
                sofWidth = u16be(jpeg, payload + 3)
            }
            pos += length
        }
        if (exifStart < 0 || exifStart + 8 > exifEnd) return null

        val little = when {
            jpeg[exifStart] == 'I'.code.toByte() && jpeg[exifStart + 1] == 'I'.code.toByte() -> true
            jpeg[exifStart] == 'M'.code.toByte() && jpeg[exifStart + 1] == 'M'.code.toByte() -> false
            else -> return null
        }
        if (u16(jpeg, exifStart + 2, little) != 42) return null
        val ifd0Relative = u32(jpeg, exifStart + 4, little)
        if (ifd0Relative <= 0 || exifStart + ifd0Relative >= exifEnd) return null
        val ifd0Abs = exifStart + ifd0Relative.toInt()
        val ifd0 = readIfd(jpeg, ifd0Abs, exifEnd, little) ?: return null

        var orientation = 1
        var imageWidth = 0
        var imageHeight = 0
        var makerStart = -1
        var makerEnd = -1
        var exifIfdRelative = -1L
        for (entry in ifd0) {
            when (entry.tag) {
                TAG_ORIENTATION -> readScalar(jpeg, entry, exifStart, exifEnd, little)?.let {
                    if (it in 1..8) orientation = it
                }
                TAG_IMAGE_WIDTH -> readScalar(jpeg, entry, exifStart, exifEnd, little)?.let { if (it > 0) imageWidth = it }
                TAG_IMAGE_LENGTH -> readScalar(jpeg, entry, exifStart, exifEnd, little)?.let { if (it > 0) imageHeight = it }
                TAG_EXIF_IFD -> readScalar(jpeg, entry, exifStart, exifEnd, little)?.let { exifIfdRelative = it.toLong() }
                TAG_MAKER_NOTE -> entryDataSpan(jpeg, entry, exifStart, exifEnd, little)?.let { (start, end) ->
                    makerStart = start
                    makerEnd = end
                }
            }
        }
        if (exifIfdRelative > 0 && exifStart + exifIfdRelative < exifEnd) {
            val exifIfdAbs = exifStart + exifIfdRelative.toInt()
            val exifEntries = readIfd(jpeg, exifIfdAbs, exifEnd, little).orEmpty()
            for (entry in exifEntries) {
                when (entry.tag) {
                    TAG_PIXEL_X -> readScalar(jpeg, entry, exifStart, exifEnd, little)?.let { if (it > 0) imageWidth = it }
                    TAG_PIXEL_Y -> readScalar(jpeg, entry, exifStart, exifEnd, little)?.let { if (it > 0) imageHeight = it }
                    TAG_MAKER_NOTE -> if (makerStart < 0) {
                        entryDataSpan(jpeg, entry, exifStart, exifEnd, little)?.let { (start, end) ->
                            makerStart = start
                            makerEnd = end
                        }
                    }
                }
            }
        }
        if (makerStart < 0 || makerEnd <= makerStart) return null
        if (imageWidth <= 0) imageWidth = sofWidth
        if (imageHeight <= 0) imageHeight = sofHeight

        val candidates = makerCandidates(jpeg, makerStart, makerEnd, exifStart, exifEnd, little)
        val best = candidates.mapNotNull { candidate ->
            readFocusValues(jpeg, candidate, imageWidth, imageHeight)?.let { it to scoreFocusValues(it, imageWidth, imageHeight) }
        }.maxByOrNull { it.second }
        if (best == null || best.second < 0) return null
        val values = best.first
        if (values.centerX <= 0 && values.centerY <= 0) return null

        val referenceWidth = if (values.referenceWidth > 0) values.referenceWidth else imageWidth
        val referenceHeight = if (values.referenceHeight > 0) values.referenceHeight else imageHeight
        if (referenceWidth <= 0 || referenceHeight <= 0) return null

        val kind = classifyFocusKind(values.areaMode, values.afTracking)
        val frames = if (values.width != null && values.height != null) {
            listOfNotNull(
                makeFrame(values.centerX.toDouble(), values.centerY.toDouble(), values.width.toDouble(), values.height.toDouble(), referenceWidth, referenceHeight, orientation),
            )
        } else {
            defaultFrames(kind, values.centerX, values.centerY, referenceWidth, referenceHeight, orientation)
        }
        if (frames.isEmpty()) return null
        val primary = frames.first()
        return SonyFocusPoint(
            frame = primary,
            orientation = orientation,
            referenceWidth = referenceWidth,
            referenceHeight = referenceHeight,
            usedDefaultSize = values.width == null || values.height == null,
            kind = kind,
            frames = frames,
        )
    }

    private fun classifyFocusKind(areaMode: Int?, afTracking: Int?): SonyFocusKind = when {
        afTracking == 1 || afTracking == 2 -> SonyFocusKind.TRACKING
        areaMode == 3 || areaMode == 4 || areaMode == 12 -> SonyFocusKind.FLEXIBLE_SPOT
        areaMode == 0 || areaMode == 11 -> SonyFocusKind.PHASE
        else -> SonyFocusKind.SINGLE
    }

    private fun defaultFrames(
        kind: SonyFocusKind,
        centerX: Int,
        centerY: Int,
        referenceWidth: Int,
        referenceHeight: Int,
        orientation: Int,
    ): List<FocusFrame> {
        val shortSide = minOf(referenceWidth, referenceHeight).toDouble()
        return when (kind) {
            SonyFocusKind.PHASE -> {
                val cell = (shortSide * PHASE_CELL_SIZE_RATIO).roundToInt().coerceAtLeast(1).toDouble()
                val step = shortSide * PHASE_GRID_STEP_RATIO
                val frames = ArrayList<FocusFrame>(PHASE_GRID_ROWS * PHASE_GRID_COLUMNS)
                for (row in 0 until PHASE_GRID_ROWS) {
                    for (col in 0 until PHASE_GRID_COLUMNS) {
                        val cx = centerX + (col - (PHASE_GRID_COLUMNS - 1) / 2.0) * step
                        val cy = centerY + (row - (PHASE_GRID_ROWS - 1) / 2.0) * step
                        makeFrame(cx, cy, cell, cell, referenceWidth, referenceHeight, orientation)?.let(frames::add)
                    }
                }
                frames
            }
            SonyFocusKind.FLEXIBLE_SPOT -> {
                val boxWidth = (referenceWidth * FLEXIBLE_SPOT_WIDTH_RATIO).roundToInt().coerceAtLeast(1).toDouble()
                val boxHeight = (referenceHeight * FLEXIBLE_SPOT_HEIGHT_RATIO).roundToInt().coerceAtLeast(1).toDouble()
                listOfNotNull(makeFrame(centerX.toDouble(), centerY.toDouble(), boxWidth, boxHeight, referenceWidth, referenceHeight, orientation))
            }
            SonyFocusKind.TRACKING, SonyFocusKind.SINGLE -> {
                val side = (shortSide * DEFAULT_FOCUS_SIZE_RATIO).roundToInt().coerceAtLeast(1).toDouble()
                listOfNotNull(makeFrame(centerX.toDouble(), centerY.toDouble(), side, side, referenceWidth, referenceHeight, orientation))
            }
        }
    }

    private fun makeFrame(
        centerX: Double,
        centerY: Double,
        boxWidth: Double,
        boxHeight: Double,
        referenceWidth: Int,
        referenceHeight: Int,
        orientation: Int,
    ): FocusFrame? {
        val corners = listOf(
            (centerX - boxWidth / 2.0) / referenceWidth to (centerY - boxHeight / 2.0) / referenceHeight,
            (centerX + boxWidth / 2.0) / referenceWidth to (centerY - boxHeight / 2.0) / referenceHeight,
            (centerX - boxWidth / 2.0) / referenceWidth to (centerY + boxHeight / 2.0) / referenceHeight,
            (centerX + boxWidth / 2.0) / referenceWidth to (centerY + boxHeight / 2.0) / referenceHeight,
        ).map { (u, v) -> mapOrientation(u, v, orientation) }
        val left = corners.minOf { it.first }.coerceIn(0.0, 1.0)
        val right = corners.maxOf { it.first }.coerceIn(0.0, 1.0)
        val top = corners.minOf { it.second }.coerceIn(0.0, 1.0)
        val bottom = corners.maxOf { it.second }.coerceIn(0.0, 1.0)
        if (right <= left || bottom <= top) return null
        return FocusFrame(
            left = left.toFloat(),
            top = top.toFloat(),
            width = (right - left).toFloat(),
            height = (bottom - top).toFloat(),
        )
    }

    private fun isExif(jpeg: ByteArray, offset: Int): Boolean =
        jpeg[offset] == 'E'.code.toByte() && jpeg[offset + 1] == 'x'.code.toByte() &&
            jpeg[offset + 2] == 'i'.code.toByte() && jpeg[offset + 3] == 'f'.code.toByte() &&
            jpeg[offset + 4] == 0.toByte() && jpeg[offset + 5] == 0.toByte()

    private fun makerCandidates(
        jpeg: ByteArray,
        makerStart: Int,
        makerEnd: Int,
        tiffStart: Int,
        tiffEnd: Int,
        outerLittle: Boolean,
    ): List<MakerCandidate> {
        val result = ArrayList<MakerCandidate>()
        val length = makerEnd - makerStart
        val scanLimit = minOf(64, length - 8)
        for (offset in 0..scanLimit) {
            val p = makerStart + offset
            val innerLittle = when {
                jpeg[p] == 'I'.code.toByte() && jpeg[p + 1] == 'I'.code.toByte() &&
                    jpeg[p + 2] == 42.toByte() && jpeg[p + 3] == 0.toByte() -> true
                jpeg[p] == 'M'.code.toByte() && jpeg[p + 1] == 'M'.code.toByte() &&
                    jpeg[p + 2] == 0.toByte() && jpeg[p + 3] == 42.toByte() -> false
                else -> continue
            }
            val ifdRelative = u32(jpeg, p + 4, innerLittle)
            if (ifdRelative <= 0 || p + ifdRelative >= makerEnd) continue
            val ifdAbs = p + ifdRelative.toInt()
            val entries = readIfd(jpeg, ifdAbs, makerEnd, innerLittle) ?: continue
            if (entries.none { it.tag == SONY_TAG_FOCUS_POINT }) continue
            result += MakerCandidate(ifdAbs, p, makerEnd, innerLittle)
            if (p != makerStart) result += MakerCandidate(ifdAbs, makerStart, makerEnd, innerLittle)
            result += MakerCandidate(ifdAbs, tiffStart, tiffEnd, innerLittle)
            if (ifdAbs != p) result += MakerCandidate(ifdAbs, ifdAbs, makerEnd, innerLittle)
        }

        val rawLimit = minOf(64, length - 2)
        for (offset in 0..rawLimit) {
            val ifdAbs = makerStart + offset
            val entries = readIfd(jpeg, ifdAbs, makerEnd, outerLittle) ?: continue
            if (entries.none { it.tag == SONY_TAG_FOCUS_POINT }) continue
            result += MakerCandidate(ifdAbs, makerStart, makerEnd, outerLittle)
            if (offset != 0) result += MakerCandidate(ifdAbs, ifdAbs, makerEnd, outerLittle)
            result += MakerCandidate(ifdAbs, tiffStart, tiffEnd, outerLittle)
        }
        return result
    }

    private fun readFocusValues(
        jpeg: ByteArray,
        candidate: MakerCandidate,
        imageWidth: Int,
        imageHeight: Int,
    ): FocusValues? {
        val entries = readIfd(jpeg, candidate.ifdAbs, candidate.limitEnd, candidate.little) ?: return null
        val modeEntry = entries.firstOrNull { it.tag == SONY_TAG_FOCUS_MODE } ?: return null
        val focusMode = readScalar(jpeg, modeEntry, candidate.valueBase, candidate.limitEnd, candidate.little) ?: return null
        if (!isAutoFocusMode(focusMode)) return null
        val pointEntry = entries.firstOrNull { it.tag == SONY_TAG_FOCUS_POINT } ?: return null
        val point = readU16Array(jpeg, pointEntry, candidate.valueBase, candidate.limitEnd, candidate.little, 4) ?: return null
        val refWidth = point[0]
        val refHeight = point[1]
        val centerX = point[2]
        val centerY = point[3]
        if (!plausible(refWidth, refHeight, centerX, centerY, imageWidth, imageHeight)) return null
        val sizeEntry = entries.firstOrNull { it.tag == SONY_TAG_FOCUS_SIZE }
        val size = sizeEntry?.let { readU16Array(jpeg, it, candidate.valueBase, candidate.limitEnd, candidate.little, 3) }
        val validSize = size != null && size[2] == FOCUS_SIZE_VALID && size[0] > 0 && size[1] > 0
        val areaMode = entries.firstOrNull { it.tag == SONY_TAG_AF_AREA_MODE }
            ?.let { readScalar(jpeg, it, candidate.valueBase, candidate.limitEnd, candidate.little) }
        val afTracking = entries.firstOrNull { it.tag == SONY_TAG_AF_TRACKING }
            ?.let { readScalar(jpeg, it, candidate.valueBase, candidate.limitEnd, candidate.little) }
        return FocusValues(
            referenceWidth = refWidth,
            referenceHeight = refHeight,
            centerX = centerX,
            centerY = centerY,
            width = if (validSize) size!![0] else null,
            height = if (validSize) size!![1] else null,
            areaMode = areaMode,
            afTracking = afTracking,
        )
    }

    private fun isAutoFocusMode(mode: Int): Boolean = mode == 2 || mode == 3 || mode == 4 || mode == 7

    private fun plausible(refWidth: Int, refHeight: Int, cx: Int, cy: Int, imageWidth: Int, imageHeight: Int): Boolean {
        if (refWidth > 0 && refWidth < 16) return false
        if (refHeight > 0 && refHeight < 16) return false
        val limitW = if (refWidth > 0) refWidth else if (imageWidth > 0) imageWidth else 65535
        val limitH = if (refHeight > 0) refHeight else if (imageHeight > 0) imageHeight else 65535
        return cx <= limitW && cy <= limitH
    }

    private fun scoreFocusValues(values: FocusValues, imageWidth: Int, imageHeight: Int): Int {
        var score = 0
        val refWidth = values.referenceWidth
        val refHeight = values.referenceHeight
        if (refWidth == 0 && refHeight == 0) {
            score += 10
        } else if (refWidth > 0 && refHeight > 0) {
            if (imageWidth > 0 && imageHeight > 0) {
                val dw = kotlin.math.abs(refWidth - imageWidth)
                val dh = kotlin.math.abs(refHeight - imageHeight)
                score += when {
                    dw <= 1 && dh <= 1 -> 100
                    dw * 50 <= imageWidth && dh * 50 <= imageHeight -> 60
                    dw * 4 <= imageWidth && dh * 4 <= imageHeight -> 20
                    else -> -60
                }
            }
        } else {
            return Int.MIN_VALUE
        }
        if (values.width != null) score += 5
        return score
    }

    private fun readIfd(jpeg: ByteArray, ifdAbs: Int, limitEnd: Int, little: Boolean): List<Entry>? {
        if (ifdAbs < 0 || ifdAbs + 2 > limitEnd) return null
        val count = u16(jpeg, ifdAbs, little)
        if (count !in 1..256) return null
        val tableEnd = ifdAbs + 2 + count * 12
        if (tableEnd > limitEnd) return null
        val entries = ArrayList<Entry>(count)
        for (i in 0 until count) {
            val p = ifdAbs + 2 + i * 12
            val tag = u16(jpeg, p, little)
            val type = u16(jpeg, p + 2, little)
            val size = typeSize(type)
            val valueCount = u32(jpeg, p + 4, little)
            if (size == null || valueCount == 0L || valueCount > 0x7FFF_FFFFL) continue
            if (valueCount * size > 16L * 1024 * 1024) return null
            entries += Entry(tag, type, valueCount.toInt(), p + 8)
        }
        return entries
    }

    private fun readScalar(jpeg: ByteArray, entry: Entry, base: Int, limitEnd: Int, little: Boolean): Int? {
        val offset = entryDataOffset(jpeg, entry, base, limitEnd, little) ?: return null
        return when (entry.type) {
            1, 7 -> u8(jpeg, offset)
            3, 8 -> u16(jpeg, offset, little)
            4, 9 -> {
                val value = u32(jpeg, offset, little)
                if (value > Int.MAX_VALUE) null else value.toInt()
            }
            else -> null
        }
    }

    private fun readU16Array(
        jpeg: ByteArray,
        entry: Entry,
        valueBase: Int,
        limitEnd: Int,
        little: Boolean,
        count: Int,
    ): IntArray? {
        val size = typeSize(entry.type) ?: return null
        val total = size.toLong() * entry.count
        if (total < count.toLong() * 2L) return null
        val offset = entryDataOffset(jpeg, entry, valueBase, limitEnd, little) ?: return null
        if (offset + count * 2 > limitEnd) return null
        return IntArray(count) { u16(jpeg, offset + it * 2, little) }
    }

    private fun entryDataSpan(
        jpeg: ByteArray,
        entry: Entry,
        base: Int,
        limitEnd: Int,
        little: Boolean,
    ): Pair<Int, Int>? {
        val size = typeSize(entry.type) ?: return null
        val total = size.toLong() * entry.count
        if (total <= 0 || total > 16L * 1024 * 1024) return null
        val offset = entryDataOffset(jpeg, entry, base, limitEnd, little) ?: return null
        val end = offset.toLong() + total
        if (end > limitEnd) return null
        return offset to end.toInt()
    }

    private fun entryDataOffset(
        jpeg: ByteArray,
        entry: Entry,
        valueBase: Int,
        limitEnd: Int,
        little: Boolean,
    ): Int? {
        val size = typeSize(entry.type) ?: return null
        val total = size.toLong() * entry.count
        if (total <= 0 || total > 16L * 1024 * 1024) return null
        val offset: Long = if (total <= 4L) {
            entry.valueFieldAbs.toLong()
        } else {
            val relative = u32(jpeg, entry.valueFieldAbs, little)
            valueBase.toLong() + relative
        }
        if (offset < 0 || offset + total > limitEnd) return null
        return offset.toInt()
    }

    private fun typeSize(type: Int): Int? = when (type) {
        1, 2, 6, 7 -> 1
        3, 8 -> 2
        4, 9, 11 -> 4
        5, 10, 12 -> 8
        else -> null
    }

    private fun mapOrientation(u: Double, v: Double, orientation: Int): Pair<Double, Double> = when (orientation) {
        2 -> (1.0 - u) to v
        3 -> (1.0 - u) to (1.0 - v)
        4 -> u to (1.0 - v)
        5 -> v to u
        6 -> (1.0 - v) to u
        7 -> (1.0 - v) to (1.0 - u)
        8 -> v to (1.0 - u)
        else -> u to v
    }

    private fun u8(bytes: ByteArray, offset: Int): Int = bytes[offset].toInt() and 0xFF

    private fun u16be(bytes: ByteArray, offset: Int): Int =
        (u8(bytes, offset) shl 8) or u8(bytes, offset + 1)

    private fun u16(bytes: ByteArray, offset: Int, little: Boolean): Int =
        if (little) u8(bytes, offset) or (u8(bytes, offset + 1) shl 8)
        else (u8(bytes, offset) shl 8) or u8(bytes, offset + 1)

    private fun u32(bytes: ByteArray, offset: Int, little: Boolean): Long =
        if (little) {
            u8(bytes, offset).toLong() or
                (u8(bytes, offset + 1).toLong() shl 8) or
                (u8(bytes, offset + 2).toLong() shl 16) or
                (u8(bytes, offset + 3).toLong() shl 24)
        } else {
            (u8(bytes, offset).toLong() shl 24) or
                (u8(bytes, offset + 1).toLong() shl 16) or
                (u8(bytes, offset + 2).toLong() shl 8) or
                u8(bytes, offset + 3).toLong()
        }

    private val SOF_MARKERS = setOf(
        0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF,
    )
}
