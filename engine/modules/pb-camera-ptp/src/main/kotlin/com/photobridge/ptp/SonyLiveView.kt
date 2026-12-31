package com.photobridge.ptp

object SonyLiveView {
    enum class FocusKind { PHASE, FLEXIBLE_SPOT, TRACKING, OTHER }

    data class FocusRect(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val kind: FocusKind = FocusKind.OTHER,
        val focused: Boolean = false,
    )
    data class Frame(val jpeg: ByteArray, val focus: List<FocusRect> = emptyList())

    private data class RawFrame(val type: Int, val state: Int, val x: Long, val y: Long, val w: Long, val h: Long)
    private class Block(val xmax: Long, val ymax: Long, val frames: List<RawFrame>)
    private data class RectKey(val x: Long, val y: Long, val w: Long, val h: Long)

    private const val META_HEADER = 0x28
    private const val BLOCK_HEADER = 16
    private const val ENTRY_SIZE = 24
    private const val MAX_BLOCKS = 8
    private const val BLOCK_FOCUS = 1
    private const val BLOCK_TRACKING = 3
    private const val STATE_FOCUSED = 2
    private const val TRACKING_TARGET_AF = 2

    fun parse(payload: ByteArray): Frame? {
        val jpeg = extractJpeg(payload) ?: return null
        if (payload.size < 16) return Frame(jpeg)
        val b = java.nio.ByteBuffer.wrap(payload).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        fun u32(at: Int) = b.getInt(at).toLong() and 0xFFFFFFFFL
        val imageAt = u32(0); val imageSize = u32(4)
        val metaAt = u32(8); val metaSize = u32(12)
        fun valid(at: Long, size: Long) = at >= 16 && size > 0 && at + size <= payload.size
        if (!valid(imageAt, imageSize) || !valid(metaAt, metaSize) || metaSize > 1024 * 1024 ||
            !(imageAt + imageSize <= metaAt || metaAt + metaSize <= imageAt)) return Frame(jpeg)
        val start = imageAt.toInt(); val end = (imageAt + imageSize).toInt()
        if (payload[start] != (-1).toByte() || payload.getOrNull(start + 1) != 0xD8.toByte() || imageSize < 4)
            return Frame(jpeg)
        val boundedJpeg = extractJpeg(payload.copyOfRange(start, end)) ?: return Frame(jpeg)
        return Frame(boundedJpeg, parseFocus(payload.copyOfRange(metaAt.toInt(), (metaAt + metaSize).toInt())))
    }

    fun parseFocus(meta: ByteArray): List<FocusRect> {
        val blocks = parseBlocks(meta)
        val tracking = blocks.getOrNull(BLOCK_TRACKING)?.let(::trackingRects).orEmpty()
        if (tracking.isNotEmpty()) return tracking
        val focus = blocks.getOrNull(BLOCK_FOCUS)?.let(::focusRects).orEmpty()
        if (focus.isNotEmpty()) return focus
        for (i in 2 until blocks.size) {
            if (i == BLOCK_TRACKING) continue
            val rects = otherRects(blocks[i])
            if (rects.isNotEmpty()) return rects
        }
        return blocks.getOrNull(0)?.let(::otherRects).orEmpty()
    }

    private fun trackingRects(block: Block): List<FocusRect> = block.frames.mapNotNull { f ->
        if (f.type != TRACKING_TARGET_AF) return@mapNotNull null
        toRect(block, f, FocusKind.TRACKING)
    }

    private fun focusRects(block: Block): List<FocusRect> {
        val merged = LinkedHashMap<RectKey, FocusRect>()
        for (f in block.frames) {
            val kind = when (f.type) {
                1, 2 -> FocusKind.PHASE
                6, 7, 8 -> FocusKind.FLEXIBLE_SPOT
                else -> FocusKind.OTHER
            }
            val rect = toRect(block, f, kind) ?: continue
            val key = RectKey(f.x, f.y, f.w, f.h)
            val prev = merged[key]
            merged[key] = if (prev == null) rect else prev.copy(
                kind = if (prev.kind == FocusKind.OTHER) rect.kind else prev.kind,
                focused = prev.focused || rect.focused,
            )
        }
        return merged.values.toList()
    }

    private fun otherRects(block: Block): List<FocusRect> =
        block.frames.mapNotNull { toRect(block, it, FocusKind.OTHER) }

    private fun toRect(block: Block, f: RawFrame, kind: FocusKind): FocusRect? {
        if (block.xmax <= 0 || block.ymax <= 0 || f.w <= 0 || f.h <= 0) return null
        if (f.x > block.xmax || f.y > block.ymax || f.w > block.xmax * 2 || f.h > block.ymax * 2) return null
        val l = ((f.x - f.w / 2.0) / block.xmax).toFloat().coerceIn(0f, 1f)
        val t = ((f.y - f.h / 2.0) / block.ymax).toFloat().coerceIn(0f, 1f)
        val r = ((f.x + f.w / 2.0) / block.xmax).toFloat().coerceIn(0f, 1f)
        val d = ((f.y + f.h / 2.0) / block.ymax).toFloat().coerceIn(0f, 1f)
        if (r <= l || d <= t) return null
        return FocusRect(l, t, r, d, kind, f.state == STATE_FOCUSED)
    }

    private fun parseBlocks(meta: ByteArray): List<Block> {
        if (meta.size < META_HEADER) return emptyList()
        val b = java.nio.ByteBuffer.wrap(meta).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val version = b.getShort(0).toInt() and 0xFFFF
        if (version !in 0x28..0xFF) return emptyList()
        fun u32(at: Int) = b.getInt(at).toLong() and 0xFFFFFFFFL
        val blocks = ArrayList<Block>()
        var cursor = META_HEADER
        while (cursor + BLOCK_HEADER <= meta.size && blocks.size < MAX_BLOCKS) {
            val xmax = u32(cursor)
            val ymax = u32(cursor + 4)
            val count = b.getShort(cursor + 8).toInt() and 0xFFFF
            val start = cursor + BLOCK_HEADER
            if (count > (meta.size - start) / ENTRY_SIZE) return blocks
            val frames = ArrayList<RawFrame>(count)
            var at = start
            repeat(count) {
                val type = b.getShort(at).toInt() and 0xFFFF
                val state = b.getShort(at + 2).toInt() and 0xFFFF
                frames.add(RawFrame(type, state, u32(at + 8), u32(at + 12), u32(at + 20), u32(at + 16)))
                at += ENTRY_SIZE
            }
            blocks.add(Block(xmax, ymax, frames))
            cursor = at
        }
        return blocks
    }

    fun extractJpeg(payload: ByteArray): ByteArray? {
        var start = -1
        for (i in 0 until payload.size - 1) {
            if (payload[i] == 0xFF.toByte() && payload[i + 1] == 0xD8.toByte()) {
                start = i
                break
            }
        }
        if (start < 0) return null
        for (i in payload.size - 2 downTo start + 2) {
            if (payload[i] == 0xFF.toByte() && payload[i + 1] == 0xD9.toByte())
                return payload.copyOfRange(start, i + 2)
        }
        return null
    }
}
