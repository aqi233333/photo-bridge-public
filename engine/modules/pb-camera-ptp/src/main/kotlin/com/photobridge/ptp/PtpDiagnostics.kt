package com.photobridge.ptp

data class PtpDiagnosticReport(val reason: String, val text: String, internal val session: Long = 0)

internal class PtpDiagnostics(
    private val publish: (PtpDiagnosticReport) -> Unit,
    private val identityChanged: (String?) -> Unit = {},
    private val suppressed: () -> Boolean = { false },
) {
    private val lines = ArrayDeque<String>()
    private val reported = mutableSetOf<String>()
    private var header = ""
    private var cameraIdentity = ""
    private var session = 0L
    private var droppedLines = 0

    @Synchronized
    fun begin(vendor: VendorEntry?, vid: Int, pid: Int, product: String? = null) {
        session++
        droppedLines = 0
        lines.clear()
        reported.clear()
        header = if (vendor == null) "" else
            "vendor=${vendor.name} vid=0x%04X pid=0x%04X".format(vid, pid)
        cameraIdentity = "cameraModel=${safeLabel(product)} cameraFirmware=unknown"
        identityChanged(if (header.isEmpty()) null else "$header\n$cameraIdentity")
        if (header.isNotEmpty()) record("Expect OpenSession, GetDeviceInfo and vendor initialization")
    }

    @Synchronized
    fun deviceInfo(info: DeviceInfo) {
        if (header.isEmpty()) return
        cameraIdentity = "cameraManufacturer=${safeLabel(info.manufacturer)} cameraModel=${safeLabel(info.model)} " +
            "cameraFirmware=${safeLabel(info.deviceVersion)} ptpVersion=${info.standardVersion} " +
            "vendorExtension=${info.vendorExtensionId} vendorExtensionVersion=${info.vendorExtensionVersion}"
        identityChanged("$header\n$cameraIdentity")
        record(cameraIdentity)
    }

    private fun safeLabel(value: String?): String =
        value?.replace(Regex("[\\r\\n\\t]"), " ")?.trim()?.take(160)?.takeIf { it.isNotBlank() } ?: "unknown"

    @Synchronized
    fun end() {
        header = ""
        cameraIdentity = ""
        identityChanged(null)
        lines.clear()
        reported.clear()
    }

    @Synchronized
    fun record(message: String) {
        if (header.isEmpty()) return
        lines.addLast("${System.currentTimeMillis()} ${message.take(8192)}")
        while (lines.size > 1200) {
            lines.removeFirst()
            droppedLines++
        }
    }

    @Synchronized
    fun issue(key: String, reason: String) {
        if (header.isEmpty()) return
        record("WARNING $reason")
        if (suppressed()) return
        if (!reported.add(key)) return
        publish(PtpDiagnosticReport(reason, trace(), session))
    }

    @Synchronized
    fun isCurrent(report: PtpDiagnosticReport): Boolean =
        report.session == session && header.isNotEmpty()

    @Synchronized
    fun latest(report: PtpDiagnosticReport): PtpDiagnosticReport =
        if (report.session == session && header.isNotEmpty()) {
            val current = trace()
            if (current == report.text) report else report.copy(text = report.text + "\n--- Follow-up trace ---\n" + current)
        } else report

    private fun trace() = buildString {
        appendLine(header)
        appendLine(cameraIdentity)
        appendLine("Recent PTP control trace (payload bytes omitted); droppedLines=$droppedLines")
        lines.forEach { appendLine(it) }
    }

    fun transaction(opcode: Int, params: LongArray, txn: Long, outBytes: Int,
                    result: PtpSession.TransactionResult, elapsedMs: Long, dataOut: ByteArray? = null,
                    quiet: Boolean = false) {
        record("txn=$txn op=0x%04X params=[%s] response=0x%04X (%s) responseParams=[%s] outBytes=%d inBytes=%d elapsedMs=%d io=%s".format(
            opcode, params.joinToString { "0x%X".format(it) }, result.response,
            PtpConstants.responseName(result.response), result.responseParams.joinToString { "0x%X".format(it) },
            outBytes, result.data.size, elapsedMs, result.ioError ?: "none"))
        val numericProperties = setOf(0x5005L, 0x5007L, 0x500AL, 0x500BL, 0x500DL, 0x500EL, 0x500FL, 0x5010L)
        if (params.firstOrNull() in numericProperties) {
            val value = when (opcode) {
                PtpConstants.OP_GET_DEVICE_PROP_VALUE -> result.data.takeIf { result.ok }
                PtpConstants.OP_SET_DEVICE_PROP_VALUE -> dataOut
                else -> null
            }
            if (value != null && value.size in listOf(1, 2, 4, 8)) {
                record("numericProperty=0x%04X valueLE=%s".format(params[0], value.joinToString("") { "%02X".format(it.toInt() and 0xFF) }))
            }
        }
        if (quiet) return
        if (result.ok && result.data.isEmpty() && opcode in setOf(
                PtpConstants.OP_GET_DEVICE_INFO, PtpConstants.OP_GET_DEVICE_PROP_DESC, PtpConstants.OP_GET_DEVICE_PROP_VALUE,
            )) {
            issue("empty-$opcode", "PTP 操作 0x%04X 返回成功，但缺少应有的数据".format(opcode))
        }
        val expectedForOp = when (opcode) {
            PtpConstants.OP_GET_OBJECT_INFO -> setOf(0x2002, 0x2009, 0x201D)
            else -> emptySet()
        }
        if (result.ioFailed || result.response == 0x2005 || result.response == 0x2006 ||
            (result.response == 0x2002 || result.response == 0x201D) && result.response !in expectedForOp) {
            issue("op-$opcode", "PTP 操作 0x%04X 未完成（响应 0x%04X）".format(opcode, result.response))
        }
    }
}
