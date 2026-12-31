package com.photobridge.ptp

object Container {
    const val HEADER_SIZE = 12

    fun encodeCommand(opcode: Int, txn: Long, params: LongArray): ByteArray {
        val w = ByteWriter()
        w.u32((HEADER_SIZE + params.size * 4).toLong())
        w.u16(PtpConstants.CONTAINER_CMD)
        w.u16(opcode)
        w.u32(txn)
        for (p in params) w.u32(p)
        return w.take()
    }

    fun encodeData(opcode: Int, txn: Long, payload: ByteArray): ByteArray {
        val w = ByteWriter()
        w.u32((HEADER_SIZE + payload.size).toLong())
        w.u16(PtpConstants.CONTAINER_DATA)
        w.u16(opcode)
        w.u32(txn)
        w.bytes(payload)
        return w.take()
    }

    fun encodeResponse(response: Int, txn: Long): ByteArray {
        val w = ByteWriter()
        w.u32(HEADER_SIZE.toLong())
        w.u16(PtpConstants.CONTAINER_RESP)
        w.u16(response)
        w.u32(txn)
        return w.take()
    }
}

class ParsedContainer(
    val type: Int,
    val code: Int,
    val txn: Long,
    val params: LongArray = LongArray(0),
    val payload: ByteArray = ByteArray(0),
    val rawLength: Int,
) {
    val isData: Boolean get() = type == PtpConstants.CONTAINER_DATA
    val isResponse: Boolean get() = type == PtpConstants.CONTAINER_RESP
    val isEvent: Boolean get() = type == PtpConstants.CONTAINER_EVENT
}

class ContainerDecodeException(msg: String) : Exception(msg)

fun decodeEventContainer(bytes: ByteArray): ParsedContainer? {
    if (bytes.size < Container.HEADER_SIZE) return null
    val r = ByteReader(bytes)
    val len = r.u32().toInt()
    if (len < Container.HEADER_SIZE || len > bytes.size) return null
    val type = r.u16()
    if (type != PtpConstants.CONTAINER_EVENT) return null
    val code = r.u16()
    val txn = r.u32()
    val br = ByteReader(bytes.copyOfRange(Container.HEADER_SIZE, len))
    val params = ArrayList<Long>(4)
    while (br.remaining >= 4) params.add(br.u32())
    return ParsedContainer(type, code, txn, params.toLongArray(), ByteArray(0), len)
}

fun decodeContainer(buf: GrowingBuffer, consume: Boolean, maxPayload: Long = buf.limit.toLong()): ParsedContainer? {
    if (buf.size < Container.HEADER_SIZE) return null
    val hdr = buf.peek(Container.HEADER_SIZE)
    val r = ByteReader(hdr)
    val declared = r.u32()
    if (declared !in Container.HEADER_SIZE.toLong()..buf.limit.toLong())
        throw ContainerDecodeException("容器长度超出接收范围: $declared")
    val len = declared.toInt()
    val type = r.u16()
    val code = r.u16()
    val txn = r.u32()
    if (type != PtpConstants.CONTAINER_DATA && len > 64 * 1024)
        throw ContainerDecodeException("控制容器过大")
    if (type == PtpConstants.CONTAINER_DATA && declared - Container.HEADER_SIZE > maxPayload)
        throw ContainerDecodeException("数据超过本次请求长度")
    if (buf.size < len) return null
    val body = buf.payload(len)
    if (consume) buf.dropFront(len)
    return if (type == PtpConstants.CONTAINER_CMD) {
        val br = ByteReader(body)
        val params = ArrayList<Long>(4)
        while (br.remaining >= 4) params.add(br.u32())
        ParsedContainer(type, code, txn, params.toLongArray(), ByteArray(0), len)
    } else {
        ParsedContainer(type, code, txn, LongArray(0), body, len)
    }
}

class GrowingBuffer(
    val limit: Int = (Runtime.getRuntime().maxMemory() / 3).coerceIn(1L shl 20, 256L shl 20).toInt(),
    readAhead: Int = 0,
) {
    private val capacityLimit = Math.addExact(limit, readAhead)
    private val initial = minOf(64 * 1024, capacityLimit)
    private var buf = ByteArray(initial)
    fun payload(end: Int): ByteArray = buf.copyOfRange(Container.HEADER_SIZE, end)
    private var len = 0

    val size: Int get() = len

    fun append(bytes: ByteArray, n: Int) {
        if (n !in 0..bytes.size || n > capacityLimit - len)
            throw ContainerDecodeException("接收缓冲区超限")
        ensure(len + n)
        System.arraycopy(bytes, 0, buf, len, n)
        len += n
    }

    fun peek(n: Int): ByteArray {
        val out = ByteArray(n)
        System.arraycopy(buf, 0, out, 0, n)
        return out
    }

    fun dropFront(n: Int) {
        System.arraycopy(buf, n, buf, 0, len - n)
        len -= n
        if (len == 0 && buf.size > 8 * 1024 * 1024) clear()
    }

    fun clear() {
        len = 0
        if (buf.size > initial) buf = ByteArray(initial)
    }

    private fun ensure(need: Int) {
        if (need <= buf.size) return
        val cap = maxOf(need, minOf(capacityLimit.toLong(), buf.size * 2L).toInt())
        buf = buf.copyOf(cap)
    }
}
