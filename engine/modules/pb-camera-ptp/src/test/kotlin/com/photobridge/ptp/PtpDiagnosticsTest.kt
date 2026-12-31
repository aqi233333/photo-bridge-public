package com.photobridge.ptp

import org.junit.Assert.*
import org.junit.Test

class PtpDiagnosticsTest {
    @Test fun logsOmitPhotoNamesAndPaths() {
        for (privateText in listOf("婚礼 001.JPG", "/storage/emulated/0/人物", "content://media/123", "pic.ARW")) {
            assertFalse(PtpLog.safeMessage("读取 $privateText 失败").contains(privateText))
        }
        assertEquals("op=1009 bytes=1024", PtpLog.safeMessage("op=1009 bytes=1024"))
    }

    @Test fun receiveLimitHandlesChunkingAndLookahead() {
        val payload = ByteArray(90000) { it.toByte() }
        val data = Container.encodeData(0x1009, 3L, payload)
        val response = Container.encodeResponse(0x2001, 3L)
        val buffer = GrowingBuffer(data.size, response.size)
        buffer.append(data, 15)
        assertNull(decodeContainer(buffer, true))
        val rest = data.copyOfRange(15, data.size) + response
        buffer.append(rest, rest.size)
        assertArrayEquals(payload, decodeContainer(buffer, true)!!.payload)
        assertTrue(decodeContainer(buffer, true)!!.isResponse)
        assertEquals(0, buffer.size)
    }

    @Test fun partialTransferRejectsExcessAtHeader() {
        val buffer = GrowingBuffer(1024)
        val packet = Container.encodeData(PtpConstants.OP_GET_PARTIAL_OBJECT, 1L, ByteArray(65))
        buffer.append(packet, Container.HEADER_SIZE)
        assertThrows(ContainerDecodeException::class.java) { decodeContainer(buffer, true, 64L) }
        assertNull(decodeContainer(buffer, true, 65L))
    }

    @Test fun rejectsOversizedContainerBeforeAllocation() {
        val buffer = GrowingBuffer(32)
        val header = ByteArray(12) { -1 }
        buffer.append(header, header.size)
        assertThrows(ContainerDecodeException::class.java) { decodeContainer(buffer, true) }
        assertThrows(ContainerDecodeException::class.java) { buffer.append(ByteArray(21), 21) }
        assertEquals(12, buffer.size)
    }

    @Test
    fun textOnlyTraceIncludesSuccessfulAndFailedTransactions() {
        val reports = mutableListOf<PtpDiagnosticReport>()
        val diagnostics = PtpDiagnostics(publish = { reports.add(it) })
        diagnostics.begin(VendorEntry(VendorKind.CANON, "Canon", 0x04A9, true), 0x04A9, 1)
        val payload = "SENSITIVE_IMAGE_PAYLOAD".toByteArray()
        diagnostics.transaction(0x1009, longArrayOf(123), 1, 0,
            PtpSession.TransactionResult().apply {
                response = PtpConstants.RC_OK
                data = payload
                responseParams = longArrayOf(7)
            }, 12)
        diagnostics.transaction(0x1015, longArrayOf(0x500F), 2, 0,
            PtpSession.TransactionResult().apply { response = 0x2005 }, 5)
        val report = reports.single()
        assertTrue(report.text.contains("op=0x1009"))
        assertTrue(report.text.contains("responseParams=[0x7]"))
        assertTrue(report.text.contains("inBytes=${payload.size}"))
        assertTrue(report.text.contains("response=0x2005"))
        assertFalse(report.text.contains("SENSITIVE_IMAGE_PAYLOAD"))
        diagnostics.issue("later", "missing frame")
        assertTrue(diagnostics.latest(report).text.contains("missing frame"))
    }

    @Test
    fun reportsSonyAndDeduplicatesWarningsPerSession() {
        val reports = mutableListOf<PtpDiagnosticReport>()
        val diagnostics = PtpDiagnostics(publish = { reports.add(it) })
        diagnostics.begin(VendorEntry(VendorKind.SONY, "Sony", 0x054C, true), 0x054C, 1)
        diagnostics.deviceInfo(DeviceInfo().apply {
            manufacturer = "Sony"
            model = "ILCE-7M4"
            deviceVersion = "4.00"
            serialNumber = "DO_NOT_LOG_SERIAL"
        })
        diagnostics.issue("fail", "not supported")
        assertTrue(reports.single().text.contains("cameraModel=ILCE-7M4"))
        assertTrue(reports.single().text.contains("cameraFirmware=4.00"))
        assertFalse(reports.single().text.contains("DO_NOT_LOG_SERIAL"))
        reports.clear()
        diagnostics.begin(VendorEntry(VendorKind.NIKON, "Nikon", 0x04B0, true), 0x04B0, 1)
        diagnostics.issue("fail", "not supported")
        diagnostics.issue("fail", "not supported")
        assertEquals(1, reports.size)
        diagnostics.end()
        diagnostics.issue("fail", "not supported")
        assertEquals(1, reports.size)
    }

    @Test
    fun getObjectInfoExpectedResponsesDoNotReportIssues() {
        val reports = mutableListOf<PtpDiagnosticReport>()
        val diagnostics = PtpDiagnostics(publish = { reports.add(it) })
        diagnostics.begin(VendorEntry(VendorKind.SONY, "Sony", 0x054C, true), 0x054C, 1)
        diagnostics.transaction(PtpConstants.OP_GET_OBJECT_INFO, longArrayOf(0xFFFFC005), 1, 0,
            PtpSession.TransactionResult().apply { response = 0x2002 }, 0)
        diagnostics.transaction(PtpConstants.OP_GET_OBJECT_INFO, longArrayOf(0xFFFFC003), 2, 0,
            PtpSession.TransactionResult().apply { response = 0x2009 }, 0)
        diagnostics.transaction(PtpConstants.OP_GET_OBJECT_INFO, longArrayOf(0xFFFFC007), 3, 0,
            PtpSession.TransactionResult().apply { response = 0x201D }, 0)
        assertTrue(reports.isEmpty())
        diagnostics.transaction(PtpConstants.OP_GET_OBJECT_INFO, longArrayOf(0xFFFFC002), 4, 0,
            PtpSession.TransactionResult().apply { ioError = "write cmd failed" }, 0)
        assertEquals(1, reports.size)
    }

    @Test
    fun quietProbeRecordsTraceWithoutPublishing() {
        val reports = mutableListOf<PtpDiagnosticReport>()
        val diagnostics = PtpDiagnostics(publish = { reports.add(it) })
        diagnostics.begin(VendorEntry(VendorKind.SONY, "Sony", 0x054C, true), 0x054C, 1)
        diagnostics.transaction(0x1009, longArrayOf(0xFFFFC002), 1, 0,
            PtpSession.TransactionResult().apply { response = 0x2005 }, 2, quiet = true)
        assertTrue(reports.isEmpty())
        diagnostics.issue("probe", "probe")
        val only = reports.single()
        assertTrue(only.text.contains("op=0x1009"))
        assertTrue(only.text.contains("response=0x2005"))
    }

    @Test
    fun suppressedIssuesAreDeferredAndDeduplicatedAfterRelease() {
        val reports = mutableListOf<PtpDiagnosticReport>()
        var suppress = true
        val diagnostics = PtpDiagnostics(
            publish = { reports.add(it) },
            suppressed = { suppress },
        )
        diagnostics.begin(VendorEntry(VendorKind.SONY, "Sony", 0x054C, true), 0x054C, 1)
        diagnostics.issue("op-0x1009", "transport failed")
        assertTrue(reports.isEmpty())
        suppress = false
        diagnostics.issue("op-0x1009", "transport failed")
        assertEquals(1, reports.size)
        assertTrue(reports.single().text.contains("transport failed"))
    }

    @Test
    fun reportBecomesStaleAfterSessionEnds() {
        val reports = mutableListOf<PtpDiagnosticReport>()
        val diagnostics = PtpDiagnostics(publish = { reports.add(it) })
        diagnostics.begin(VendorEntry(VendorKind.SONY, "Sony", 0x054C, true), 0x054C, 1)
        diagnostics.issue("connect", "failed")
        val report = reports.single()
        assertTrue(diagnostics.isCurrent(report))
        diagnostics.end()
        assertFalse(diagnostics.isCurrent(report))
        diagnostics.begin(VendorEntry(VendorKind.SONY, "Sony", 0x054C, true), 0x054C, 1)
        assertFalse(diagnostics.isCurrent(report))
    }
}
