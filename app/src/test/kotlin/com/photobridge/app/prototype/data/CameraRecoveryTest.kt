package com.photobridge.app.prototype.data

import com.photobridge.ptp.Container
import com.photobridge.ptp.PtpSession
import com.photobridge.ptp.PtpTransport
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraRecoveryTest {
    @Test fun sessionCanReceiveAfterInvalidHeader() {
        val transport = object : PtpTransport {
            var request = 0L
            var pending = false
            override fun write(bytes: ByteArray, timeoutMs: Int): Int {
                request++
                pending = true
                return bytes.size
            }
            override fun read(max: Int, timeoutMs: Int): ByteArray? {
                if (!pending) return null
                pending = false
                return if (request == 1L) ByteArray(12) { -1 }
                    else Container.encodeResponse(0x2001, request - 1)
            }
            override fun readInterrupt(max: Int, timeoutMs: Int): ByteArray? = null
            override fun close() {}
        }
        val session = PtpSession(transport)
        assertTrue(session.execute(0x1009).ioFailed)
        assertTrue(session.execute(0x1009).ok)
    }
}
