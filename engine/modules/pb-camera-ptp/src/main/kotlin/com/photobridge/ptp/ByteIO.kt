package com.photobridge.ptp

class ByteReader(private val buf: ByteArray, private var off: Int = 0) {

    class Underrun(msg: String) : Exception(msg)

    val remaining: Int get() = buf.size - off
    val offset: Int get() = off

    private fun need(k: Int) {
        if (off + k > buf.size) throw Underrun("需要 $k 字节，只剩 ${buf.size - off}（起点 $off / ${buf.size}）")
    }

    fun u8(): Int { need(1); return buf[off++].toInt() and 0xFF }
    fun u16(): Int { need(2); val v = (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8); off += 2; return v }
    fun u32(): Long { need(4); var v = 0L; for (i in 3 downTo 0) v = (v shl 8) or (buf[off + i].toLong() and 0xFF); off += 4; return v }
    fun u64(): Long { need(8); var v = 0L; for (i in 7 downTo 0) v = (v shl 8) or (buf[off + i].toLong() and 0xFF); off += 8; return v }
    fun skip(k: Int) { need(k); off += k }
    fun take(k: Int): ByteArray { need(k); val out = buf.copyOfRange(off, off + k); off += k; return out }

    fun ptpString(): String {
        val n = u8()
        if (n == 0) return ""
        val units = IntArray(n)
        for (i in 0 until n) units[i] = u16()
        val sb = StringBuilder(n)
        for (u in units) {
            if (u == 0) break
            sb.append(u.toChar())
        }
        return sb.toString()
    }

    fun u16Array(): IntArray {
        val n = u32().toInt()
        if (n < 0 || n > 65536) throw Underrun("u16 数组长度不合理: $n")
        val out = IntArray(n)
        for (i in 0 until n) out[i] = u16()
        return out
    }
}

class ByteWriter {
    private val buf = java.io.ByteArrayOutputStream(64)

    fun u8(v: Int): ByteWriter { buf.write(v and 0xFF); return this }
    fun u16(v: Int): ByteWriter { buf.write(v and 0xFF); buf.write((v shr 8) and 0xFF); return this }
    fun u32(v: Long): ByteWriter {
        buf.write((v and 0xFF).toInt()); buf.write(((v shr 8) and 0xFF).toInt())
        buf.write(((v shr 16) and 0xFF).toInt()); buf.write(((v shr 24) and 0xFF).toInt()); return this
    }
    fun bytes(b: ByteArray): ByteWriter { buf.write(b); return this }
    fun take(): ByteArray = buf.toByteArray()
}
