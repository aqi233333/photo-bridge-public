package com.photobridge.ptp

import android.util.Log

class PtpSession(private val t: PtpTransport) {
    internal var diagnostics: PtpDiagnostics? = null

    class TransactionResult {
        var response = -1
        var data: ByteArray = ByteArray(0)
        var ioError: String? = null
        var responseParams: LongArray = LongArray(0)

        val ok: Boolean get() = ioError == null && response == PtpConstants.RC_OK
        val ioFailed: Boolean get() = ioError != null
    }

    private var nextTxn = 0L
    var lastTransactionId: Long = -1L
        private set
    private val rxbuf = GrowingBuffer(readAhead = READ_CHUNK)

    companion object {
        private const val TAG = "PtpSession"
        private const val TRACE = false
        const val DEFAULT_TIMEOUT_MS = 10000
        const val CONNECT_TIMEOUT_MS = 3000
        private const val READ_CHUNK = 256 * 1024
        private const val DATA_PHASE_TIMEOUT_MS = 30000

        private fun hasDataOutPhase(opcode: Int) = when (opcode) {
            0x100C, 0x100D -> true
            else -> false
        }
    }

    private fun trace(dir: String, type: Int, code: Int, txn: Long, payload: ByteArray?) {
        if (!TRACE) return
        val n = payload?.size ?: 0
        val sb = StringBuilder("  [ptp] $dir type=$type code=0x%04X txn=$txn raw=$n".format(code))
        val k = minOf(n, 32)
        if (payload != null && k > 0) {
            sb.append("  hex=")
            for (i in 0 until k) sb.append(String.format("%02x", payload[i]))
        }
        Log.d(TAG, sb.toString())
    }

    private fun recvContainer(timeoutMs: Int, maxPayload: Long = rxbuf.limit.toLong()): ParsedContainer? {
        while (true) {
            decodeContainer(rxbuf, consume = true, maxPayload = maxPayload)?.let { return it }
            val chunk = t.read(READ_CHUNK, timeoutMs) ?: return null
            if (chunk.isEmpty()) return null
            rxbuf.append(chunk, chunk.size)
        }
    }

    fun execute(opcode: Int, params: LongArray = LongArray(0), dataOut: ByteArray? = null,
                timeoutMs: Int = DEFAULT_TIMEOUT_MS, quiet: Boolean = false): TransactionResult =
        synchronized(this) {
            val started = System.nanoTime()
            val outcome = try {
                executeLocked(opcode, params, dataOut, timeoutMs)
            } catch (e: Exception) {
                diagnostics?.record("txn=$lastTransactionId op=0x%04X exception=${e.javaClass.simpleName}".format(opcode))
                if (!quiet) diagnostics?.issue("exception-$opcode", "PTP 容器读取或解析异常")
                if (e !is ContainerDecodeException) throw e
                rxbuf.clear()
                runCatching { resync() }
                TransactionResult().apply { ioError = "invalid or oversized PTP container" }
            }
            outcome.also { result ->
                diagnostics?.transaction(opcode, params, lastTransactionId, dataOut?.size ?: 0, result,
                    (System.nanoTime() - started) / 1000000, dataOut, quiet)
                if (!result.ok || opcode == 0x9205 || opcode == 0x9207) {
                    PtpLog.event("PTP",
                        "op=%04X params=%s response=%04X io=%s bytes=%d elapsedMs=%d".format(
                            opcode, params.joinToString { "%X".format(it) }, result.response,
                            result.ioError, result.data.size, (System.nanoTime() - started) / 1000000))
                }
            }
        }

    private fun executeLocked(opcode: Int, params: LongArray, dataOut: ByteArray?,
                              timeoutMs: Int): TransactionResult {
        val res = TransactionResult()
        val txn = nextTxn++
        lastTransactionId = txn
        if (dataOut != null || hasDataOutPhase(opcode)) {
            val payload = dataOut ?: ByteArray(0)
            val cmd = Container.encodeCommand(opcode, txn, params)
            trace("-> cmd", PtpConstants.CONTAINER_CMD, opcode, txn, cmd)
            if (t.write(cmd, timeoutMs) < 0) { res.ioError = "write cmd failed"; return res }
            val dat = Container.encodeData(opcode, txn, payload)
            trace("-> dat", PtpConstants.CONTAINER_DATA, opcode, txn, dat)
            if (t.write(dat, timeoutMs) < 0) { res.ioError = "write data failed"; return res }
            val resp = recvContainer(timeoutMs) ?: run { res.ioError = "timeout/err waiting response"; return res }
            if (!resp.isResponse || resp.txn != txn) {
                res.ioError = "expected response for transaction $txn, got type=${resp.type}, transaction=${resp.txn}"
                return res
            }
            res.response = resp.code
            res.responseParams = resp.params
            return res
        }

        val cmd = Container.encodeCommand(opcode, txn, params)
        trace("-> cmd", PtpConstants.CONTAINER_CMD, opcode, txn, cmd)
        if (t.write(cmd, timeoutMs) < 0) { res.ioError = "write cmd failed"; return res }

        val maxPayload = if (opcode == PtpConstants.OP_GET_PARTIAL_OBJECT && params.size >= 3)
            params[2] else rxbuf.limit.toLong()
        val first = recvContainer(timeoutMs, maxPayload) ?: run { res.ioError = "timeout/err waiting container"; return res }
        if (!first.isEvent && first.txn != txn) {
            res.ioError = "expected transaction $txn, got ${first.txn}"
            return res
        }
        when {
            first.isData -> {
                if (first.code != opcode) { res.ioError = "unexpected data operation"; return res }
                res.data = first.payload
                val resp = recvContainer(DATA_PHASE_TIMEOUT_MS)
                    ?: run { res.ioError = "timeout waiting response after data"; return res }
                if (!resp.isResponse || resp.txn != txn) { res.ioError = "expected matching response after data"; return res }
                res.response = resp.code
                res.responseParams = resp.params
            }
            first.isResponse -> {
                res.response = first.code
                res.responseParams = first.params
            }
            first.isEvent -> {
                val resp = recvContainer(timeoutMs)
                    ?: run { res.ioError = "timeout after stray event"; return res }
                if (!resp.isResponse || resp.txn != txn) { res.ioError = "expected matching response after event"; return res }
                res.response = resp.code
                res.responseParams = resp.params
            }
            else -> res.ioError = "unexpected container type ${first.type}"
        }
        return res
    }

    fun open(sessionId: Long = 1, timeoutMs: Int = CONNECT_TIMEOUT_MS): Boolean {
        if (sessionId == 0L) throw IllegalArgumentException("OpenSession 需要非 0 会话号")
        var r = execute(PtpConstants.OP_OPEN_SESSION, longArrayOf(sessionId), timeoutMs = timeoutMs)
        if (!r.ioFailed && r.response == PtpConstants.RC_SESSION_ALREADY_OPEN) {
            execute(PtpConstants.OP_CLOSE_SESSION, timeoutMs = timeoutMs)
            r = execute(PtpConstants.OP_OPEN_SESSION, longArrayOf(sessionId), timeoutMs = timeoutMs)
        }
        return r.ok
    }

    fun close(timeoutMs: Int = DEFAULT_TIMEOUT_MS): Boolean =
        execute(PtpConstants.OP_CLOSE_SESSION, timeoutMs = timeoutMs).ok

    fun resync(drainTimeoutMs: Int = 300) = synchronized(this) {
        rxbuf.clear()
        var drained = 0
        repeat(8) {
            val got = t.read(64 * 1024, drainTimeoutMs) ?: return@synchronized
            drained += got.size
        }
        rxbuf.clear()
        t.clearHaltIn()
    }

    fun feed(bytes: ByteArray) = rxbuf.append(bytes, bytes.size)

    val buffered: Int get() = rxbuf.size
}
