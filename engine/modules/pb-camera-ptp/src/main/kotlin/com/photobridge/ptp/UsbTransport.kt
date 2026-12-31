package com.photobridge.ptp

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface

interface PtpTransport {
    fun write(bytes: ByteArray, timeoutMs: Int): Int

    fun read(max: Int, timeoutMs: Int): ByteArray?

    fun readInterrupt(max: Int, timeoutMs: Int): ByteArray?

    fun clearHaltIn() {}

    fun close()
}

class UsbTransport(
    private val connection: UsbDeviceConnection,
    private val iface: UsbInterface,
) : PtpTransport {

    private val epOut: UsbEndpoint
    private val epIn: UsbEndpoint
    private val epInterrupt: UsbEndpoint?

    private var readChunk = 256 * 1024
    var readLimit = Int.MAX_VALUE

    companion object {
        private const val CHUNK = 16 * 1024
        private const val MIN_READ_CHUNK = 16 * 1024
        private const val USB_DIR_OUT = 0
        private const val USB_DIR_IN = 0x80
        private const val USB_ENDPOINT_XFER_BULK = 2
        private const val USB_ENDPOINT_XFER_INT = 3
        private const val MAX_ZERO_READS = 4

        fun interfaceOf(device: UsbDevice): UsbInterface? {
            for (i in 0 until device.interfaceCount) {
                val iface = device.getInterface(i)
                if (iface.interfaceClass == 6 && iface.interfaceSubclass == 1 && iface.interfaceProtocol == 1)
                    return iface
            }
            for (i in 0 until device.interfaceCount) {
                val iface = device.getInterface(i)
                var hasIn = false; var hasOut = false
                for (e in 0 until iface.endpointCount) {
                    val ep = iface.getEndpoint(e)
                    if (ep.type == USB_ENDPOINT_XFER_BULK) {
                        if (ep.direction == USB_DIR_IN) hasIn = true else hasOut = true
                    }
                }
                if (hasIn && hasOut) return iface
            }
            return null
        }
    }

    init {
        var out: UsbEndpoint? = null
        var inn: UsbEndpoint? = null
        var int: UsbEndpoint? = null
        for (i in 0 until iface.endpointCount) {
            val ep = iface.getEndpoint(i)
            val isBulk = ep.type == USB_ENDPOINT_XFER_BULK
            if (ep.direction == USB_DIR_OUT && isBulk && out == null) out = ep
            else if (ep.direction == USB_DIR_IN && isBulk && inn == null) inn = ep
            else if (ep.direction == USB_DIR_IN && ep.type == USB_ENDPOINT_XFER_INT && int == null) int = ep
        }
        if (out == null || inn == null)
            throw IllegalStateException("PTP 接口没有成对的 bulk IN/OUT 端点")
        epOut = out
        epIn = inn
        epInterrupt = int
    }

    override fun write(bytes: ByteArray, timeoutMs: Int): Int {
        var off = 0
        while (off < bytes.size) {
            val n = minOf(CHUNK, bytes.size - off)
            val sent = connection.bulkTransfer(epOut, bytes, off, n, timeoutMs)
            if (sent <= 0) return -1
            off += sent
        }
        return off
    }

    override fun read(max: Int, timeoutMs: Int): ByteArray? {
        var zeroReads = 0
        while (true) {
            val want = minOf(max, readChunk, readLimit)
            val buf = ByteArray(want)
            val n = connection.bulkTransfer(epIn, buf, want, timeoutMs)
            if (n > 0) return if (n == want) buf else buf.copyOf(n)
            if (n == 0) {
                if (++zeroReads <= MAX_ZERO_READS) continue
                return null
            }
            if (readChunk > MIN_READ_CHUNK) {
                readChunk = maxOf(MIN_READ_CHUNK, readChunk / 2)
                continue
            }
            return null
        }
    }

    override fun readInterrupt(max: Int, timeoutMs: Int): ByteArray? {
        val ep = epInterrupt ?: return null
        val buf = ByteArray(max)
        val n = connection.bulkTransfer(ep, buf, max, timeoutMs)
        if (n <= 0) return null
        return if (n == max) buf else buf.copyOf(n)
    }

    override fun clearHaltIn() {
        connection.controlTransfer(
            0x02, 0x01, 0, epIn.address, null, 0, 500)
    }

    fun resetPtpInterface(): Boolean {
        if (iface.interfaceClass != 6) return false
        val result = connection.controlTransfer(0x21, 0x66, 0, iface.id, null, 0, 1000)
        if (result < 0) return false
        connection.controlTransfer(0x02, 0x01, 0, epIn.address, null, 0, 500)
        connection.controlTransfer(0x02, 0x01, 0, epOut.address, null, 0, 500)
        return true
    }

    fun claim(): Boolean = connection.claimInterface(iface, true)
    fun release() { connection.releaseInterface(iface) }

    override fun close() {
        runCatching { release() }
        runCatching { connection.close() }
    }
}
