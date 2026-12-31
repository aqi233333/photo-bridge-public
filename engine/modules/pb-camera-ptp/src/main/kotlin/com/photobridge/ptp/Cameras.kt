package com.photobridge.ptp

private fun leU16(b: ByteArray, off: Int): Int =
    (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

private fun leU32(b: ByteArray, off: Int): Long {
    var v = 0L
    for (i in 3 downTo 0) v = (v shl 8) or (b[off + i].toLong() and 0xFF)
    return v
}

open class Camera(protected val s: PtpSession) {
    var deviceInfo = DeviceInfo()
        protected set
    var sessionOpen = false
        protected set

    internal val ptpSession: PtpSession get() = s

    protected fun exec(opcode: Int, params: LongArray = LongArray(0), dataOut: ByteArray? = null,
                       timeoutMs: Int = PtpSession.DEFAULT_TIMEOUT_MS, quiet: Boolean = false) =
        s.execute(opcode, params, dataOut, timeoutMs, quiet)

    open fun onSessionOpened(): Boolean = true
    open fun onSessionClosing() {}
    open fun capture(doAf: Boolean = true): Boolean = false
    open fun objectBytes(handle: Long): Pair<ByteArray?, String> = Pair(null, "未实现")
    open fun objectThumb(handle: Long): ByteArray? {
        val r = exec(PtpConstants.OP_GET_THUMB, longArrayOf(handle), null, 15000)
        return if (r.ok) r.data else null
    }
    open fun enumerateImageHandles(formatFilter: Int): List<Long> = emptyList()

    open fun supportsLiveView(): Boolean = false
    open fun startLiveView(): Boolean = false
    open fun stopLiveView() {}
    open fun readLiveViewJpeg(): ByteArray? = null
    open fun liveViewFocused(): Boolean = false
    open fun readExposure(): ExposureReadout = ExposureReadout()
    open fun supportsHalfPress(): Boolean = false
    open fun setHalfPress(pressed: Boolean): Boolean = false
    open fun heartbeat(): Boolean = probeOperation(PtpConstants.OP_GET_DEVICE_INFO) != null
    open fun resyncOnce() { s.resync() }

    fun openSession(): Boolean {
        if (sessionOpen) return true
        if (!s.open(1, PtpSession.CONNECT_TIMEOUT_MS)) return false
        if (!refreshDeviceInfo(PtpSession.CONNECT_TIMEOUT_MS)) {
            s.close(PtpSession.CONNECT_TIMEOUT_MS)
            return false
        }
        if (!onSessionOpened()) {
            s.close(PtpSession.CONNECT_TIMEOUT_MS)
            return false
        }
        sessionOpen = true
        return true
    }

    fun closeSession() { closeSessionConfirmed() }

    fun closeSessionConfirmed(): Boolean {
        if (!sessionOpen) return true
        onSessionClosing()
        val confirmed = s.close()
        if (confirmed) sessionOpen = false
        return confirmed
    }

    fun refreshDeviceInfo(timeoutMs: Int = PtpSession.DEFAULT_TIMEOUT_MS): Boolean {
        val r = exec(PtpConstants.OP_GET_DEVICE_INFO, timeoutMs = timeoutMs)
        if (!r.ok) return false
        return try {
            deviceInfo = DeviceInfo.parse(r.data)
            s.diagnostics?.deviceInfo(deviceInfo)
            true
        } catch (e: Exception) {
            false
        }
    }

    fun supportsOperation(op: Int) = deviceInfo.supportsOperation(op)
    fun supportsProperty(prop: Int) = deviceInfo.supportsProperty(prop)

    fun probeOperation(op: Int): PtpSession.TransactionResult? {
        val r = exec(op)
        return if (r.ioFailed) null else r
    }

    fun storageIds(): List<Long> {
        val r = exec(PtpConstants.OP_GET_STORAGE_IDS)
        if (!r.ok) return emptyList()
        return try {
            val rd = ByteReader(r.data)
            val n = rd.u32().toInt()
            (0 until n).map { rd.u32() }
        } catch (e: Exception) { emptyList() }
    }

    fun storageInfos(): List<StorageInfo> =
        storageIds().mapNotNull { id ->
            val r = exec(PtpConstants.OP_GET_STORAGE_INFO, longArrayOf(id))
            if (!r.ok) return@mapNotNull null
            try { StorageInfo.parse(r.data) } catch (e: Exception) { null }
        }

    open fun objectHandles(storageId: Long, formatFilter: Int): List<Long> =
        objectHandles(storageId, formatFilter, 0xFFFFFFFFL)

    fun objectHandles(storageId: Long, formatFilter: Int, parent: Long): List<Long> {
        val r = exec(PtpConstants.OP_GET_OBJECT_HANDLES,
                     longArrayOf(storageId, formatFilter.toLong(), parent))
        if (!r.ok) return emptyList()
        return try {
            val rd = ByteReader(r.data)
            val n = rd.u32().toInt()
            (0 until n).map { rd.u32() }
        } catch (e: Exception) { emptyList() }
    }

    open fun objectInfo(handle: Long): ObjectInfo? {
        val r = exec(PtpConstants.OP_GET_OBJECT_INFO, longArrayOf(handle))
        if (!r.ok) return null
        return try { ObjectInfo.parse(r.data) } catch (e: Exception) { null }
    }

    fun objectFull(handle: Long, timeoutMs: Int = 60000): ByteArray? {
        val r = exec(PtpConstants.OP_GET_OBJECT, longArrayOf(handle), null, timeoutMs)
        if (r.ok) return r.data
        if (supportsOperation(PtpConstants.OP_GET_PARTIAL_OBJECT)) {
            return objectPartialStd(handle)
        }
        return null
    }

    fun objectPartialStd(handle: Long): ByteArray? {
        val oi = objectInfo(handle) ?: return null
        val total = oi.objectCompressedSize.toInt()
        if (total == 0) return objectPartialUntilShort(handle, 512 * 1024)
        val out = java.io.ByteArrayOutputStream(total)
        val chunk = 512 * 1024
        while (out.size() < total) {
            val off = out.size()
            val want = minOf(chunk, total - off)
            val r = exec(PtpConstants.OP_GET_PARTIAL_OBJECT,
                         longArrayOf(handle, off.toLong(), want.toLong()), null, 60000)
            if (!r.ok || r.data.isEmpty()) return null
            out.write(r.data)
        }
        return out.toByteArray()
    }

    private fun objectPartialUntilShort(handle: Long, chunk: Int): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        var off = 0
        while (off < (1 shl 30)) {
            val r = exec(PtpConstants.OP_GET_PARTIAL_OBJECT,
                         longArrayOf(handle, off.toLong(), chunk.toLong()), null, 60000)
            if (!r.ok) break
            out.write(r.data)
            if (r.data.size < chunk) return if (out.size() > 0) out.toByteArray() else null
            off += r.data.size
        }
        return if (out.size() > 0) out.toByteArray() else null
    }

    fun setDevicePropValue(prop: Int, payload: ByteArray,
                           timeoutMs: Int = PtpSession.DEFAULT_TIMEOUT_MS): Boolean =
        exec(PtpConstants.OP_SET_DEVICE_PROP_VALUE, longArrayOf(prop.toLong()), payload, timeoutMs).ok

    protected fun getDevicePropValue(prop: Int,
                                     timeoutMs: Int = PtpSession.DEFAULT_TIMEOUT_MS): ByteArray? {
        val r = exec(PtpConstants.OP_GET_DEVICE_PROP_VALUE, longArrayOf(prop.toLong()), null, timeoutMs)
        return if (r.ok) r.data else null
    }

    fun setDevicePropU8(prop: Int, value: Int): Boolean =
        setDevicePropValue(prop, byteArrayOf((value and 0xFF).toByte()))

    fun setDevicePropU16(prop: Int, value: Int): Boolean =
        setDevicePropValue(prop, byteArrayOf((value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte()))

    fun setDevicePropU32(prop: Int, value: Long): Boolean =
        setDevicePropValue(prop, ByteWriter().u32(value).take())

    protected fun readDevicePropU16(prop: Int): Int? {
        val data = getDevicePropValue(prop) ?: return null
        if (data.size < 2) return null
        return leU16(data, 0)
    }

    protected fun readDevicePropU32(prop: Int): Long? {
        val data = getDevicePropValue(prop) ?: return null
        if (data.size < 4) return null
        return leU32(data, 0)
    }

    protected fun enumerateStandardTree(formatFilter: Int, maxDepth: Int = 6): List<Long> {
        val out = ArrayList<Long>()
        for (st in storageIds().filter { it != 0L }) {
            enumerateStandardUnder(st, 0xFFFFFFFFL, 0, formatFilter, out, maxDepth)
        }
        return out
    }

    private fun enumerateStandardUnder(storageId: Long, parent: Long, depth: Int,
                                       wantedFormat: Int, out: MutableList<Long>, maxDepth: Int) {
        if (depth > maxDepth) return
        val handles = objectHandles(storageId, 0, parent)
        for (h in handles) {
            val oi = objectInfo(h) ?: continue
            if (oi.objectFormat == PtpConstants.OF_ASSOCIATION) {
                enumerateStandardUnder(storageId, h, depth + 1, wantedFormat, out, maxDepth)
            } else if (oi.isImage && (wantedFormat == 0xFFFFFFFF.toInt() ||
                    oi.objectFormat == wantedFormat)) {
                out.add(h)
            }
        }
    }

    protected fun busyRetry(opcode: Int, params: LongArray, maxRetries: Int = 100,
                            delayMs: Int = 20): PtpSession.TransactionResult {
        var r = exec(opcode, params)
        repeat(maxRetries) {
            if (r.ioFailed) return r
            if (r.response == PtpConstants.RC_OK) return r
            if (r.response != PtpConstants.RC_DEVICE_BUSY &&
                r.response != 0xA004 && r.response != 0xA207) return r
            Thread.sleep(delayMs.toLong())
            r = exec(opcode, params)
        }
        return r
    }
}

class SonyCamera(s: PtpSession) : Camera(s) {
    private var directLiveView = false

    private var authenticated = false
    private var requestedCapabilityVersion = PtpConstants.SONY_EXT_DEVICE_INFO_VERSION
    private var capabilityVersion = PtpConstants.SONY_EXT_DEVICE_INFO_VERSION
    private val extendedAfSession get() = capabilityVersion == PtpConstants.SONY_EXT_DEVICE_INFO_AF_VERSION
    val captureSessionReady get() =
        !isSonyPrivateMode || (sessionOpen && authenticated && !extendedAfSession)
    val needsStandardSession get() = isSonyPrivateMode && extendedAfSession
    val needsFocusPointSessionUpgrade get() =
        isSonyPrivateMode && isSonyModel("ILCE-7RM4") && !extendedAfSession
    private var lastCardInfo = 0L
    private var propRecords: Map<Int, PropRecord> = emptyMap()
    private var focusAreaBeforeSpot: Long? = null
    private var focusPriorityBeforeSpot: Long? = null
    private var lastNonSpotFocusArea: Long? = null

    var isSonyPrivateMode: Boolean = true
        private set

    data class PropRecord(val code: Int, val dataType: Int, val current: Long,
        val access: Int, val visibility: Int, val values: List<Long> = emptyList(),
        val range: List<Long> = emptyList()) {
        val writable: Boolean get() = (access and 1) != 0
        fun accepts(value: Long): Boolean = when {
            values.isNotEmpty() -> value in values
            range.size == 3 -> value >= range[0] && value <= range[1] &&
                (range[2] > 0 && (value - range[0]) % range[2] == 0L)
            else -> false
        }
    }

    fun properties(): List<PropRecord> = propRecords.values.sortedBy { it.code }

    fun property(code: Int): PropRecord? = propRecords[code]

    internal var sceneBaseline: SceneBaseline? = null

    fun writeSetting(code: Int, value: Long): Boolean {
        val p = propRecords[code] ?: return false
        if (code !in setOf(0x5005, 0xD20F, 0xD240, 0x500A, 0xD20D, 0xD226, 0xD229, 0xD22C, 0xD25A)) {
            return false
        }
        if (!p.writable || !p.accepts(value)) return false
        return setDeviceControl(PtpConstants.SONY_SET_DEVICE_CONTROL_A, code, value, p.dataType)
    }

    fun supportsApertureStep(): Boolean {
        val aperture = currentProp(0x5007) ?: return false
        return isSonyPrivateMode && deviceInfo.model.contains("ILCE-7RM4", ignoreCase = true) &&
            aperture in 100L..6400L
    }

    fun stepAperture(increase: Boolean): Boolean {
        if (!supportsApertureStep()) return false
        return setDeviceControl(PtpConstants.SONY_SET_DEVICE_CONTROL_B, 0x5007,
            if (increase) 1L else 255L, PtpConstants.DT_UINT8)
    }

    fun moveFocus(step: Int): Boolean {
        require(step in -7..7 && step != 0)
        val mode = currentProp(0x500A)
        if (mode != 1L || currentProp(0xD235)?.let { it != 1L } == true) return false
        if (!supportsProperty(0xD2D1)) return false
        return setDeviceControl(PtpConstants.SONY_SET_DEVICE_CONTROL_B, 0xD2D1,
            step.toLong(), PtpConstants.DT_INT16)
    }

    fun focusStep(near: Boolean): Boolean {
        val code = if (near) 0xD2D7 else 0xD2D8
        if (currentProp(0x500A) != 1L || propRecords[code]?.writable != true) return false
        var pressed = false
        var released = false
        try {
            pressed = setDeviceControl(PtpConstants.SONY_SET_DEVICE_CONTROL_B, code, 2, PtpConstants.DT_UINT16)
            if (pressed) Thread.sleep(120)
        }
        finally { released = setDeviceControl(PtpConstants.SONY_SET_DEVICE_CONTROL_B, code, 1, PtpConstants.DT_UINT16) }
        return pressed && released
    }

    private fun encodeSonyValue(datatype: Int, v: Long): ByteArray = when (datatype) {
        PtpConstants.DT_INT8, PtpConstants.DT_UINT8 -> byteArrayOf((v and 0xFF).toByte())
        PtpConstants.DT_INT16, PtpConstants.DT_UINT16 -> byteArrayOf(
            (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte())
        PtpConstants.DT_INT32, PtpConstants.DT_UINT32 -> byteArrayOf(
            (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
            ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte())
        PtpConstants.DT_INT64, PtpConstants.DT_UINT64 -> byteArrayOf(
            (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
            ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte(),
            ((v shr 32) and 0xFF).toByte(), ((v shr 40) and 0xFF).toByte(),
            ((v shr 48) and 0xFF).toByte(), ((v shr 56) and 0xFF).toByte())
        else -> ByteArray(0)
    }

    private fun setDeviceControl(operation: Int, property: Int, value: Long, datatype: Int,
                                 maxRetries: Int = PtpConstants.SONY_BUSY_MAX_RETRIES): Boolean {
        val params = longArrayOf(property.toLong())
        val data = encodeSonyValue(datatype, value)
        repeat(maxRetries) {
            val r = exec(operation, params, data)
            if (r.ioFailed) return false
            if (r.response == PtpConstants.RC_OK) return true
            if (r.response != PtpConstants.RC_DEVICE_BUSY && r.response != PtpConstants.RC_SONY_BUSY_ALT)
                return false
            Thread.sleep(PtpConstants.SONY_BUSY_RETRY_DELAY_MS.toLong())
        }
        return false
    }

    private fun setProperty(property: Int, value: Long, datatype: Int) =
        setDeviceControl(PtpConstants.SONY_SET_DEVICE_CONTROL_B, property, value, datatype)

    private fun sdioConnect(phase: Long): Boolean =
        exec(PtpConstants.SONY_SDIO_CONNECT, longArrayOf(phase, 0, 0)).ok

    private fun authenticate(): Boolean {
        if (authenticated) return true
        if (!sdioConnect(1)) return false
        if (!sdioConnect(2)) return false
        if (!fetchExtDeviceInfo(requestedCapabilityVersion)) {
            if (requestedCapabilityVersion == PtpConstants.SONY_EXT_DEVICE_INFO_VERSION ||
                !fetchExtDeviceInfo(PtpConstants.SONY_EXT_DEVICE_INFO_VERSION)) return false
            requestedCapabilityVersion = PtpConstants.SONY_EXT_DEVICE_INFO_VERSION
        }
        if (!sdioConnect(3)) return false
        authenticated = true
        fetchAllPropData()
        return true
    }

    private fun fetchExtDeviceInfo(version: Int): Boolean {
        val r = exec(PtpConstants.SONY_GET_EXT_DEVICE_INFO,
                     longArrayOf(version.toLong()))
        if (!r.ok) return false
        try {
            val rd = ByteReader(r.data)
            capabilityVersion = rd.u16()
            val all = ArrayList<Int>(128)
            repeat(2) {
                val n = rd.u32().toInt()
                if (n < 0 || n > 4096) throw ByteReader.Underrun("数组长度不合理: $n")
                repeat(n) { all.add(rd.u16()) }
            }
            if (rd.remaining != 0) throw ByteReader.Underrun("仍有 ${rd.remaining} 字节未消费")
            val cur = deviceInfo.devicePropertiesSupported.toMutableSet()
            cur.addAll(all)
            deviceInfo = deviceInfo.apply {
                devicePropertiesSupported = cur.toIntArray()
            }
        } catch (e: Exception) {
        }
        return true
    }

    override fun onSessionClosing() {
        authenticated = false
        propRecords = emptyMap()
    }

    private fun reopenWithCapabilities(version: Int): Boolean {
        if (!closeSessionConfirmed()) return false
        capabilityVersion = PtpConstants.SONY_EXT_DEVICE_INFO_VERSION
        requestedCapabilityVersion = version
        val opened = openSession() && authenticated
        if (opened) directLiveView = false
        return opened
    }

    fun ensureCaptureCapabilities(): Boolean {
        if (!isSonyPrivateMode) return sessionOpen
        if (sessionOpen && authenticated && !extendedAfSession) return true
        if (sessionOpen && authenticated && extendedAfSession &&
            (!fetchAllPropData() || pendingImages()?.first != 0)) return false
        return reopenWithCapabilities(PtpConstants.SONY_EXT_DEVICE_INFO_VERSION)
    }

    override fun onSessionOpened(): Boolean {
        isSonyPrivateMode = deviceInfo.vendorExtensionId != 0xFFFFFFFFL
        directLiveView = isSonyPrivateMode && deviceInfo.model.equals("ILCE-7RM4", ignoreCase = true)
        val sr = exec(PtpConstants.OP_GET_STORAGE_IDS)
        android.util.Log.i("SonyCamera", "vendorExt=0x" +
            java.lang.Long.toHexString(deviceInfo.vendorExtensionId) +
            " private=$isSonyPrivateMode ops=${deviceInfo.operationsSupported.size}" +
            " GetStorageIDs rc=0x" + java.lang.Integer.toHexString(sr.response) +
            " bytes=${sr.data.size}")
        android.util.Log.i("SonyCamera", "ops=" + deviceInfo.operationsSupported.joinToString {
            String.format(java.util.Locale.US, "0x%04X", it)
        })
        if (isSonyPrivateMode) {
            authenticate()
        }
        cardAvailable = runCatching {
            val storages = storageIds().filter { it != 0L }
            for (sid in storages) {
                val roots = objectHandles(sid, 0)
                android.util.Log.i("SonyCamera", "storage=0x" +
                    java.lang.Long.toHexString(sid) + " rootHandles=${roots.size}" +
                    " first=" + roots.take(8).joinToString {
                        "0x" + java.lang.Long.toHexString(it)
                    })
            }
            if (!isSonyPrivateMode) storages.isNotEmpty()
            else storages.isNotEmpty() && storages.any { objectHandles(it, 0).isNotEmpty() }
        }.getOrDefault(false)
        android.util.Log.i("SonyCamera", "cardAvailable=$cardAvailable")
        return true
    }

    @Volatile
    var cardAvailable: Boolean = false
        private set

    fun fetchAllPropData(): Boolean {
        val previousArea = currentProp(0xD22C)
        val previousPriority = currentProp(0xD25A)
        val r = exec(PtpConstants.SONY_GET_ALL_DEVICE_PROP_DATA)
        if (!r.ok) return false
        val parsed = try {
            parseSonyPropertyData(r.data, extendedAfSession)
        } catch (e: Exception) {
            PtpLog.event("SonyCamera", "属性表解析失败，保留上一份缓存: $e")
            return false
        }
        propRecords = parsed
        currentProp(0xD22C)?.let { area ->
            if (!isFlexibleSpotFocusArea(area)) {
                lastNonSpotFocusArea = area
            } else if (focusAreaBeforeSpot == null) {
                focusAreaBeforeSpot = lastNonSpotFocusArea ?: previousArea?.takeIf { !isFlexibleSpotFocusArea(it) }
                if (focusPriorityBeforeSpot == null) focusPriorityBeforeSpot = previousPriority
            }
        }
        return true
    }

    fun currentProp(code: Int): Long? = propRecords[code]?.current

    fun exposureReadout() = ExposureReadout(
        iso = currentProp(0xD21E) ?: currentProp(0xD226),
        aperture = currentProp(0x5007),
        shutter = currentProp(0xD20D) ?: currentProp(0xD229),
        focusArea = currentProp(0xD22C),
        whiteBalance = currentProp(0x5005),
        creativeStyle = currentProp(0xD240),
    )

    override fun resyncOnce() = s.resync()

    override fun supportsLiveView(): Boolean = isSonyPrivateMode
    override fun liveViewFocused(): Boolean = currentProp(0xD213) == 2L
    override fun readExposure(): ExposureReadout = exposureReadout()
    override fun supportsHalfPress(): Boolean = isSonyPrivateMode && supportsProperty(0xD2C1)

    fun pendingImages(): Pair<Int, Boolean>? {
        val v = currentProp(PtpConstants.SONY_PROP_OBJECT_IN_MEMORY) ?: return null
        val u = v and 0xFFFF
        return Pair((u and 0x7FFF).toInt(), (u and 0x8000L) != 0L)
    }

    fun refreshPendingImages(): Pair<Int, Boolean>? {
        if (!fetchAllPropData()) return null
        return pendingImages()
    }

    fun liveViewJpeg(): ByteArray? = liveViewFrame()?.jpeg

    @Volatile
    var lastLiveViewDenied = false
        private set

    fun liveViewFrame(): SonyLiveView.Frame? {
        if (!isSonyPrivateMode) {
            lastLiveViewDenied = false
            return null
        }
        val params = longArrayOf(PtpConstants.SONY_BUF_VIEWFINDER_MAGIC)
        if (directLiveView) {
            val frame = readLiveViewObject(params)
            when (frame.response) {
                PtpConstants.RC_ACCESS_DENIED -> {
                    lastLiveViewDenied = true
                    return null
                }
                PtpConstants.RC_DEVICE_BUSY, PtpConstants.RC_SONY_BUSY_ALT -> {
                    lastLiveViewDenied = false
                    return null
                }
            }
            if (frame.ok) {
                lastLiveViewDenied = false
                SonyLiveView.parse(frame.data)?.let { return it }
            } else {
                lastLiveViewDenied = false
            }
            return readLiveViewWithInfo(params)?.also {
                directLiveView = false
                PtpLog.event("SonyCamera", "Live view switched to the ObjectInfo path for this session")
            }
        }
        return readLiveViewWithInfo(params)
    }

    private fun readLiveViewWithInfo(params: LongArray): SonyLiveView.Frame? {
        val info = exec(PtpConstants.OP_GET_OBJECT_INFO, params, timeoutMs = 1500)
        if (!info.ok) {
            if (info.ioFailed) throw java.io.IOException(info.ioError)
            lastLiveViewDenied = info.response == PtpConstants.RC_ACCESS_DENIED
            return null
        }
        val frame = readLiveViewObject(params)
        lastLiveViewDenied = frame.response == PtpConstants.RC_ACCESS_DENIED
        return if (frame.ok) SonyLiveView.parse(frame.data) else null
    }

    private fun readLiveViewObject(params: LongArray): PtpSession.TransactionResult {
        val frame = exec(PtpConstants.OP_GET_OBJECT, params, timeoutMs = 1500)
        if (frame.ioFailed) throw java.io.IOException(frame.ioError)
        return frame
    }

    data class TouchFocusResult(val ok: Boolean, val message: String)

    fun isSonyModel(model: String): Boolean =
        deviceInfo.model.equals(model, ignoreCase = true)

    fun setFocusPointMode(enabled: Boolean): TouchFocusResult {
        if (!isSonyPrivateMode) return TouchFocusResult(false, "手动对焦点需要 Sony USB 电脑遥控模式")
        if (enabled && isSonyModel("ILCE-7RM4") && !extendedAfSession) {
            if (pendingImages()?.first != 0) return TouchFocusResult(false, "请先等待照片传输完成")
            if (!reopenWithCapabilities(PtpConstants.SONY_EXT_DEVICE_INFO_AF_VERSION) ||
                !extendedAfSession || !fetchAllPropData()
            ) {
                reopenWithCapabilities(PtpConstants.SONY_EXT_DEVICE_INFO_VERSION)
                return TouchFocusResult(false, "相机未能打开扩展 AF 会话")
            }
        }
        if (!fetchAllPropData()) return TouchFocusResult(false, "无法读取相机状态")
        val area = propRecords[0xD22C] ?: return TouchFocusResult(false, "当前相机不开放对焦区域切换")
        return if (enabled) {
            if (isFlexibleSpotFocusArea(area.current)) {
                TouchFocusResult(true, "已处于自由点对焦")
            } else {
                val previousPriority = currentProp(0xD25A)
                if (!writeSetting(0xD22C, FOCUS_AREA_SPOT)) {
                    TouchFocusResult(false, "相机未接受自由点对焦")
                } else {
                    val priorityOk = previousPriority == null || previousPriority == 1L ||
                        writeSetting(0xD25A, 1L)
                    focusAreaBeforeSpot = area.current
                    if (focusPriorityBeforeSpot == null) focusPriorityBeforeSpot = previousPriority
                    fetchAllPropData()
                    if (priorityOk && isFlexibleSpotFocusArea(currentProp(0xD22C))) {
                        TouchFocusResult(true, "已切换为自由点对焦")
                    } else {
                        TouchFocusResult(false, "相机未确认自由点对焦")
                    }
                }
            }
        } else {
            val targetArea = focusAreaBeforeSpot ?: FOCUS_AREA_WIDE
            val targetPriority = focusPriorityBeforeSpot
            val areaOk = area.current == targetArea || writeSetting(0xD22C, targetArea)
            val priorityOk = targetPriority == null || currentProp(0xD25A) == targetPriority ||
                writeSetting(0xD25A, targetPriority)
            focusAreaBeforeSpot = null
            focusPriorityBeforeSpot = null
            fetchAllPropData()
            if (areaOk && priorityOk) {
                TouchFocusResult(true, if (isFlexibleSpotFocusArea(targetArea)) "已恢复原对焦区域" else "已切换为广域对焦")
            } else {
                TouchFocusResult(false, "相机未确认恢复对焦区域")
            }
        }
    }

    fun sendFocusPoint(x: Int, y: Int): TouchFocusResult {
        if (x !in 0..639 || y !in 0..479) return TouchFocusResult(false, "对焦位置超出范围")
        val pos = ((x.toLong() and 0xFFFF) shl 16) or (y.toLong() and 0xFFFF)
        if (!extendedAfSession && isSonyModel("ILCE-7RM4")) {
            return TouchFocusResult(false, "请先按下「手动对焦点」")
        }
        if (currentProp(0x500A) == 1L) return TouchFocusResult(false, "请先在相机上切换到自动对焦")
        if (!propRecords.containsKey(0xD2DC) && !supportsProperty(0xD2DC)) {
            return TouchFocusResult(false, "相机未开放 AF 区域位置控制")
        }
        val ok = setDeviceControl(PtpConstants.SONY_SET_DEVICE_CONTROL_B, 0xD2DC, pos,
            PtpConstants.DT_UINT32, maxRetries = 1)
        return if (ok) TouchFocusResult(true, "已发送对焦位置") else TouchFocusResult(false, "相机未接受对焦区域位置")
    }

    fun touchFocus(x: Int, y: Int): TouchFocusResult {
        if (isSonyModel("ILCE-7RM4")) return sendFocusPoint(x, y)
        if (x !in 0..639 || y !in 0..479) return TouchFocusResult(false, "对焦位置超出范围")
        val pos = ((x.toLong() and 0xFFFF) shl 16) or (y.toLong() and 0xFFFF)
        if (!fetchAllPropData()) return TouchFocusResult(false, "点击对焦失败：无法读取相机状态")
        val remoteTouchStatus = currentProp(0xD284)
        val remoteTouchEnabled = remoteTouchStatus == 1L
        if (remoteTouchEnabled &&
            setDeviceControl(PtpConstants.SONY_SET_DEVICE_CONTROL_B, 0xD2E4, pos, PtpConstants.DT_UINT32)
        ) {
            return TouchFocusResult(true, "相机已接受远程触摸")
        }
        val hasAfAreaControl = propRecords.containsKey(0xD2DC) || supportsProperty(0xD2DC)
        if (hasAfAreaControl &&
            setDeviceControl(PtpConstants.SONY_SET_DEVICE_CONTROL_B, 0xD2DC, pos, PtpConstants.DT_UINT32)
        ) {
            return TouchFocusResult(true, "相机已接受对焦区域位置")
        }
        PtpLog.event("SonyCamera", "touchFocus model=${deviceInfo.model} x=$x y=$y failed" +
            " D284=$remoteTouchStatus D22C=${currentProp(0xD22C)}" +
            " sentD2E4=$remoteTouchEnabled sentD2DC=$hasAfAreaControl")
        return TouchFocusResult(false, when {
            remoteTouchEnabled || hasAfAreaControl -> "相机未确认点击对焦命令，请检查当前对焦区域"
            remoteTouchStatus != null -> "当前相机设置未启用远程触摸"
            else -> "当前 USB 会话未提供点击对焦控制"
        })
    }

    override fun setHalfPress(pressed: Boolean): Boolean {
        if (pressed && !supportsProperty(0xD2C1)) return false
        return setDeviceControl(PtpConstants.SONY_SET_DEVICE_CONTROL_B, 0xD2C1,
            if (pressed) 2 else 1, PtpConstants.DT_INT16)
    }

    override fun capture(doAf: Boolean): Boolean =
        captureWithHold(doAf, PtpConstants.SONY_CAPTURE_HOLD_MS.toLong())

    internal fun captureWithHold(doAf: Boolean, holdMs: Long, meterInManualFocus: Boolean = false): Boolean {
        var halfPressed = false
        var shutterPressed = false
        var released = true
        var captured = false
        try {
            if (doAf || meterInManualFocus) {
                if (!supportsProperty(0xD2C1)) return false
                halfPressed = true
                if (!setDeviceControl(PtpConstants.SONY_SET_DEVICE_CONTROL_B, 0xD2C1, 2,
                        PtpConstants.DT_INT16)) return false
                if (doAf) {
                    val deadline = System.nanoTime() / 1_000_000 + 10000
                    var locked = false
                    while (System.nanoTime() / 1_000_000 < deadline) {
                        Thread.sleep(150)
                        if (!fetchAllPropData()) return false
                        if (currentProp(0xD213) == 2L) { locked = true; break }
                    }
                    if (!locked) return false
                } else {
                    Thread.sleep(200)
                }
            }
            shutterPressed = true
            if (!setDeviceControl(PtpConstants.SONY_SET_DEVICE_CONTROL_B,
                    PtpConstants.SONY_PROP_STILL_IMAGE, 2, PtpConstants.DT_INT16)) return false
            Thread.sleep(holdMs)
            captured = true
        } finally {
            try {
                if (shutterPressed) released = setDeviceControl(PtpConstants.SONY_SET_DEVICE_CONTROL_B,
                    PtpConstants.SONY_PROP_STILL_IMAGE, 1, PtpConstants.DT_INT16)
            } finally {
                if (halfPressed) released = setDeviceControl(PtpConstants.SONY_SET_DEVICE_CONTROL_B,
                    0xD2C1, 1, PtpConstants.DT_INT16) && released
            }
        }
        return captured && released
    }

    internal fun readCaptureJpeg(handle: Long, expectedSize: Long): ByteArray? {
        val result = exec(PtpConstants.OP_GET_OBJECT, longArrayOf(handle), timeoutMs = FETCH_TIMEOUT_MS)
        if (result.ioFailed) s.resync()
        val bytes = result.data
        return bytes.takeIf {
            result.ok && it.size.toLong() == expectedSize && it.size >= 4 &&
                it[0] == 0xff.toByte() && it[1] == 0xd8.toByte()
        }
    }

    override fun enumerateImageHandles(formatFilter: Int): List<Long> {
        android.util.Log.i("SonyCamera", "enumerateImageHandles cardAvailable=$cardAvailable filter=$formatFilter")
        if (cardAvailable) {
            val out = LinkedHashSet<Long>()
            for (sid in storageIds().filter { it != 0L }) {
                enumerateCardUnder(sid, 0xFFFFFFFFL, 0, formatFilter, out)
            }
            android.util.Log.i("SonyCamera", "enumerate card -> ${out.size}")
            return out.toList()
        }
        if (!isSonyPrivateMode) {
            android.util.Log.i("SonyCamera", "enumerate cardAvailable=false, standard PTP -> 0")
            return emptyList()
        }
        val out = ArrayList<Long>(SONY_BUF_HANDLE_COUNT)
        for (i in 0 until SONY_BUF_HANDLE_COUNT) {
            val h = PtpConstants.SONY_BUF_HANDLE_BEGIN.toLong() + i
            if (h == PtpConstants.SONY_BUF_VIEWFINDER_MAGIC.toLong()) continue
            val r = exec(PtpConstants.OP_GET_OBJECT_INFO, longArrayOf(h), null, 3000, quiet = true)
            if (r.ioFailed) break
            if (r.response != PtpConstants.RC_OK) continue
            out.add(h)
        }
        android.util.Log.i("SonyCamera", "enumerate buffer -> ${out.size}")
        return out
    }

    private fun enumerateCardUnder(
        storageId: Long,
        parent: Long,
        depth: Int,
        wantedFormat: Int,
        out: MutableSet<Long>,
    ) {
        if (depth > 6) return
        val handles = objectHandles(storageId, 0, parent)
        android.util.Log.i("SonyCamera", "card parent=0x" +
            java.lang.Long.toHexString(parent) + " depth=$depth handles=${handles.size}")
        for (h in handles) {
            val oi = objectInfo(h) ?: continue
            if (oi.objectFormat == PtpConstants.OF_ASSOCIATION) {
                enumerateCardUnder(storageId, h, depth + 1, wantedFormat, out)
            } else if (oi.objectCompressedSize > 0 && oi.isImage &&
                (wantedFormat == 0xFFFFFFFF.toInt() || oi.objectFormat == wantedFormat)) {
                out.add(h)
            }
        }
    }

    override fun objectBytes(handle: Long): Pair<ByteArray?, String> {
        val r1 = exec(PtpConstants.OP_GET_OBJECT, longArrayOf(handle), null, FETCH_TIMEOUT_MS)
        if (r1.ok && r1.data.isNotEmpty()) return Pair(r1.data, "GetObject")
        s.resync()
        if (supportsOperation(PtpConstants.OP_GET_PARTIAL_OBJECT)) {
            objectPartialStd(handle)?.let { return Pair(it, "GetPartialObject(标准)") }
            s.resync()
        }
        sonyPartialFetch(handle, false)?.let { return Pair(it, "GetPartialObject(索尼3参)") }
        s.resync()
        sonyPartialFetch(handle, true)?.let { return Pair(it, "GetPartialObject(索尼4参)") }
        return Pair(null, "四条取图路径都失败")
    }

    private fun sonyPartialFetch(handle: Long, withCardInfo: Boolean): ByteArray? {
        val oi = objectInfo(handle) ?: return null
        val total = oi.objectCompressedSize.toInt()
        if (total == 0) return null
        val out = java.io.ByteArrayOutputStream(total)
        val chunk = 32 * 1024
        while (out.size() < total) {
            val off = out.size()
            val want = minOf(chunk, total - off)
            val params = if (withCardInfo)
                longArrayOf(handle, off.toLong(), want.toLong(), lastCardInfo)
            else
                longArrayOf(handle, off.toLong(), want.toLong())
            var ok = false
            var last = ""
            for (attempt in 0 until 3) {
                if (attempt > 0) {
                    s.resync()
                    Thread.sleep(600L shl (attempt - 1))
                }
                val r = exec(PtpConstants.SONY_GET_PARTIAL_OBJECT, params, null, FETCH_TIMEOUT_MS)
                if (r.ok && r.data.isNotEmpty()) { out.write(r.data); ok = true; break }
                last = if (r.ioFailed) r.ioError ?: "io" else PtpConstants.responseName(r.response)
            }
            if (!ok) return null
        }
        return out.toByteArray()
    }

    companion object {
        private const val FETCH_TIMEOUT_MS = 6000
        private const val SONY_BUF_HANDLE_COUNT = 16
        private const val FOCUS_AREA_WIDE = 1L
        private const val FOCUS_AREA_SPOT = 0x101L
    }
}

class NikonCamera(s: PtpSession) : Camera(s) {

    private var liveViewOn = false
    private var controlMode = false
    private var firstLiveViewImage = false
    private var lastLiveViewError: String? = null

    override fun onSessionOpened(): Boolean {
        if (supportsProperty(PtpConstants.NK_PROP_LIVE_VIEW_IMAGE_SIZE)) {
            if (!setDevicePropU8(PtpConstants.NK_PROP_LIVE_VIEW_IMAGE_SIZE, 3))
                setDevicePropU8(PtpConstants.NK_PROP_LIVE_VIEW_IMAGE_SIZE, 2)
        }
        if (supportsProperty(PtpConstants.NK_PROP_LIVE_VIEW_IMAGE_SIZE_ALT))
            setDevicePropU8(PtpConstants.NK_PROP_LIVE_VIEW_IMAGE_SIZE_ALT, 5)
        return true
    }

    override fun onSessionClosing() {
        stopLiveView()
        if (controlMode && supportsOperation(PtpConstants.NK_CHANGE_CAMERA_MODE)) {
            exec(PtpConstants.NK_CHANGE_CAMERA_MODE, longArrayOf(0), timeoutMs = 3000)
        }
        controlMode = false
    }

    override fun supportsLiveView(): Boolean =
        supportsOperation(PtpConstants.NK_START_LIVE_VIEW) &&
            supportsOperation(PtpConstants.NK_GET_LIVE_VIEW_IMAGE)

    override fun heartbeat(): Boolean = probeOperation(PtpConstants.NK_DEVICE_READY) != null

    private fun readPropLong(prop: Int): Long? {
        val d = getDevicePropValue(prop) ?: return null
        return when {
            d.size >= 4 -> leU32(d, 0)
            d.size >= 2 -> leU16(d, 0).toLong()
            d.size == 1 -> (d[0].toInt() and 0xFF).toLong()
            else -> null
        }
    }

    private fun waitBusy(waitMs: Int, timeoutMs: Int): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val r = exec(PtpConstants.NK_DEVICE_READY)
            if (r.ioFailed) return false
            if (r.response != PtpConstants.RC_DEVICE_BUSY && r.response != 0xA200) {
                return r.response == PtpConstants.RC_OK ||
                    r.response == PtpConstants.RC_NIKON_SILENT_RELEASE_BUSY
            }
            if (System.currentTimeMillis() >= deadline) return false
            Thread.sleep(waitMs.toLong())
        }
    }

    private fun failStart(message: String): Boolean {
        lastLiveViewError = message
        PtpLog.event("NikonCamera", message)
        return false
    }

    override fun startLiveView(): Boolean {
        if (liveViewOn) return true
        lastLiveViewError = null
        if (!controlMode && supportsOperation(PtpConstants.NK_CHANGE_CAMERA_MODE)) {
            val r = exec(PtpConstants.NK_CHANGE_CAMERA_MODE, longArrayOf(1))
            if (r.ioFailed) return failStart("ChangeCameraMode IO 失败: ${r.ioError}")
            if (r.ok || r.response == PtpConstants.RC_NIKON_CHANGE_CAMERA_MODE_FAILED) {
                controlMode = true
            } else {
                return failStart("ChangeCameraMode 被拒绝: ${PtpConstants.responseName(r.response)}")
            }
        }
        val status = if (supportsProperty(PtpConstants.NK_PROP_LIVE_VIEW_STATUS)) {
            readPropLong(PtpConstants.NK_PROP_LIVE_VIEW_STATUS)?.toInt() ?: 0
        } else 0
        if (status == 0) {
            if (supportsProperty(PtpConstants.NK_PROP_RECORDING_MEDIA)) {
                setDevicePropU8(PtpConstants.NK_PROP_RECORDING_MEDIA, 1)
            }
            if (supportsProperty(PtpConstants.NK_PROP_LIVE_VIEW_PROHIBIT_CONDITION)) {
                val cond = readPropLong(PtpConstants.NK_PROP_LIVE_VIEW_PROHIBIT_CONDITION) ?: 0L
                NikonProtocol.liveViewProhibitReason(cond)?.let { reason ->
                    return failStart("实时取景被禁止：$reason")
                }
            }
            val r = exec(PtpConstants.NK_START_LIVE_VIEW)
            if (r.ioFailed) return failStart("StartLiveView IO 失败: ${r.ioError}")
            if (!r.ok && r.response != PtpConstants.RC_DEVICE_BUSY) {
                return failStart("StartLiveView 被拒绝: ${PtpConstants.responseName(r.response)}")
            }
            if (!waitBusy(20, 2000)) return failStart("StartLiveView 等待就绪超时")
            liveViewOn = true
            firstLiveViewImage = true
            return true
        }
        val r = exec(PtpConstants.NK_START_LIVE_VIEW)
        if (r.ioFailed) return failStart("StartLiveView IO 失败: ${r.ioError}")
        if (!r.ok && r.response != PtpConstants.RC_DEVICE_BUSY) {
            return failStart("StartLiveView 被拒绝: ${PtpConstants.responseName(r.response)}")
        }
        if (!waitBusy(20, 2000)) return failStart("StartLiveView 等待就绪超时")
        liveViewOn = true
        firstLiveViewImage = false
        return true
    }

    override fun stopLiveView() {
        if (!liveViewOn) return
        liveViewOn = false
        firstLiveViewImage = false
        if (!supportsOperation(PtpConstants.NK_END_LIVE_VIEW)) return
        val r = exec(PtpConstants.NK_END_LIVE_VIEW, timeoutMs = 3000)
        if (!r.ioFailed && !r.ok) {
            PtpLog.event("NikonCamera", "EndLiveView 被拒绝: ${PtpConstants.responseName(r.response)}")
        }
    }

    override fun readLiveViewJpeg(): ByteArray? {
        for (attempt in 0 until 20) {
            if (!liveViewOn && !startLiveView()) {
                throw java.io.IOException(lastLiveViewError ?: "Nikon 实时取景启动失败")
            }
            val r = exec(PtpConstants.NK_GET_LIVE_VIEW_IMAGE, timeoutMs = 3000)
            if (r.ioFailed) throw java.io.IOException("Nikon GetLiveViewImage IO: ${r.ioError}")
            if (r.ok) {
                if (firstLiveViewImage) {
                    firstLiveViewImage = false
                    continue
                }
                return JpegExtract.find(r.data) ?: JpegExtract.findToEnd(r.data)
            }
            when (r.response) {
                PtpConstants.RC_DEVICE_BUSY, PtpConstants.RC_NIKON_INVALID_STATUS -> {
                    Thread.sleep(10)
                    continue
                }
                PtpConstants.RC_NIKON_NOT_LIVE_VIEW -> {
                    liveViewOn = false
                    continue
                }
                else -> return null
            }
        }
        return null
    }

    override fun capture(doAf: Boolean): Boolean {
        if (liveViewOn) stopLiveView()
        if (supportsOperation(PtpConstants.NK_INITIATE_CAPTURE_REC_IN_MEDIA)) {
            val p1 = if (doAf) 0xFFFFFFFEL else 0xFFFFFFFFL
            return busyRetry(PtpConstants.NK_INITIATE_CAPTURE_REC_IN_MEDIA,
                             longArrayOf(p1, 0L)).ok
        }
        if (supportsOperation(PtpConstants.NK_INITIATE_CAPTURE_REC_IN_SDRAM) ||
            supportsOperation(PtpConstants.NK_AF_AND_CAPTURE_IN_SDRAM)) {
            if (doAf && supportsOperation(PtpConstants.NK_AF_AND_CAPTURE_IN_SDRAM))
                return busyRetry(PtpConstants.NK_AF_AND_CAPTURE_IN_SDRAM, LongArray(0)).ok
            if (supportsOperation(PtpConstants.NK_INITIATE_CAPTURE_REC_IN_SDRAM))
                return busyRetry(PtpConstants.NK_INITIATE_CAPTURE_REC_IN_SDRAM,
                                 longArrayOf(0xFFFFFFFFL)).ok
            return busyRetry(PtpConstants.OP_INITIATE_CAPTURE,
                             longArrayOf(0xFFFFFFFFL, 0L)).ok
        }
        return busyRetry(PtpConstants.OP_INITIATE_CAPTURE,
                         longArrayOf(0xFFFFFFFFL, 0L)).ok
    }

    override fun enumerateImageHandles(formatFilter: Int): List<Long> {
        val storages = storageIds()
        val all = ArrayList<Long>()
        for (st in storages) {
            enumerateUnder(st, 0xFFFFFFFF.toInt(), parent = 0xFFFFFFFFL, out = all,
                depth = 0, wantedFormat = formatFilter)
        }
        return all
    }

    private fun enumerateUnder(storageId: Long, formatFilter: Int, parent: Long,
                               out: MutableList<Long>, depth: Int, wantedFormat: Int) {
        if (depth > 6) return
        val r = exec(PtpConstants.OP_GET_OBJECT_HANDLES,
                     longArrayOf(storageId, 0L, parent))
        if (!r.ok) return
        val handles = try {
            val rd = ByteReader(r.data)
            val n = rd.u32().toInt()
            (0 until n).map { rd.u32() }
        } catch (e: Exception) { return }
        for (h in handles) {
            val oi = objectInfo(h) ?: continue
            if (oi.objectFormat == PtpConstants.OF_ASSOCIATION)
                enumerateUnder(storageId, formatFilter, h, out, depth + 1, wantedFormat)
            else if (oi.isImage && (wantedFormat == 0xFFFFFFFF.toInt() ||
                    oi.objectFormat == wantedFormat))
                out.add(h)
        }
    }

    override fun objectBytes(handle: Long): Pair<ByteArray?, String> {
        objectFull(handle)?.let { return Pair(it, "GetObject/GetPartialObject") }
        return Pair(null, "取图失败")
    }
}

class CanonCamera(s: PtpSession) : Camera(s) {
    private val propCache = HashMap<Int, ByteArray>()
    private val folderCache = HashMap<Long, ObjectInfo>()
    @Volatile
    private var liveStarted = false
    private var evfOutputBefore: Long? = null

    override fun onSessionOpened(): Boolean {
        runCatching {
            if (supportsOperation(PtpConstants.CANON_SET_REMOTE_MODE)) {
                exec(PtpConstants.CANON_SET_REMOTE_MODE, longArrayOf(1))
            }
            if (supportsOperation(PtpConstants.CANON_SET_EVENT_MODE)) {
                exec(PtpConstants.CANON_SET_EVENT_MODE, longArrayOf(1))
            }
            if (supportsOperation(PtpConstants.CANON_SET_REQUEST_OLC_INFO_GROUP)) {
                exec(PtpConstants.CANON_SET_REQUEST_OLC_INFO_GROUP, longArrayOf(0x1FFF))
            }
            drainEvents()
            if (supportsOperation(PtpConstants.CANON_REQUEST_DEVICE_PROP_VALUE)) {
                for (prop in intArrayOf(0xD115, 0xD1D0, 0xD1D1, 0xD1AF, 0xD11B, 0xD1AB)) {
                    exec(PtpConstants.CANON_REQUEST_DEVICE_PROP_VALUE, longArrayOf(prop.toLong()))
                }
                drainEvents()
            }
            if (supportsOperation(PtpConstants.CANON_PC_HDD_CAPACITY)) {
                exec(PtpConstants.CANON_PC_HDD_CAPACITY, longArrayOf(0x0FFFFFFFL, 0x1000L, 1L))
            }
            if (supportsOperation(PtpConstants.CANON_KEEP_DEVICE_ON)) {
                exec(PtpConstants.CANON_KEEP_DEVICE_ON)
            }
        }
        return true
    }

    override fun onSessionClosing() {
        stopLiveView()
        if (supportsOperation(PtpConstants.CANON_SET_REMOTE_MODE)) {
            exec(PtpConstants.CANON_SET_REMOTE_MODE, longArrayOf(0), timeoutMs = 3000)
        }
    }

    override fun heartbeat(): Boolean {
        if (!supportsOperation(PtpConstants.CANON_GET_EVENT)) return super.heartbeat()
        val ok = drainEvents()
        if (liveStarted && supportsOperation(PtpConstants.CANON_KEEP_DEVICE_ON)) {
            exec(PtpConstants.CANON_KEEP_DEVICE_ON, timeoutMs = 3000)
        }
        return ok
    }

    private fun drainEvents(): Boolean {
        if (!supportsOperation(PtpConstants.CANON_GET_EVENT)) return true
        for (round in 0 until 64) {
            val r = exec(PtpConstants.CANON_GET_EVENT, timeoutMs = 3000)
            if (r.ioFailed) return false
            if (!r.ok || r.data.isEmpty()) return true
            val ev = CanonProtocol.parseEvents(r.data)
            for (change in ev.properties) propCache[change.code] = change.value
            if (ev.isEmpty) return true
        }
        return true
    }

    private fun readCanonPropBytes(prop: Int): ByteArray? {
        propCache[prop]?.let { return it }
        if (supportsOperation(PtpConstants.CANON_REQUEST_DEVICE_PROP_VALUE)) {
            val r = exec(PtpConstants.CANON_REQUEST_DEVICE_PROP_VALUE,
                         longArrayOf(prop.toLong()), timeoutMs = 3000)
            if (!r.ioFailed && r.ok) drainEvents()
            propCache[prop]?.let { return it }
        }
        return getDevicePropValue(prop)
    }

    private fun readCanonPropU32(prop: Int): Long? {
        val d = readCanonPropBytes(prop) ?: return null
        if (d.size < 4) return null
        return leU32(d, 0)
    }

    private fun writeCanonProp(prop: Int, payload: ByteArray, retries: Int = 5): Boolean {
        for (attempt in 0 until retries) {
            drainEvents()
            val data = CanonProtocol.buildSetPropertyData(prop, payload)
            val r = exec(PtpConstants.CANON_SET_DEVICE_PROP_VALUE_EX,
                         LongArray(0), data, 5000)
            if (r.ioFailed) return false
            if (r.ok) {
                propCache[prop] = payload
                return true
            }
            if (r.response != PtpConstants.RC_DEVICE_BUSY) return false
            Thread.sleep(200)
        }
        return false
    }

    override fun supportsLiveView(): Boolean =
        supportsOperation(PtpConstants.CANON_GET_VIEWFINDER_DATA)

    override fun startLiveView(): Boolean {
        if (liveStarted) return true
        val evfMode = readCanonPropU32(PtpConstants.CANON_PROP_EVF_MODE)
        if (evfMode != null && evfMode != 1L) {
            if (!writeCanonProp(PtpConstants.CANON_PROP_EVF_MODE, ByteWriter().u32(1L).take())) {
                PtpLog.event("CanonCamera", "Evf_Mode 写入失败")
                return false
            }
        }
        val current = readCanonPropU32(PtpConstants.CANON_PROP_EVF_OUTPUT_DEVICE)
        evfOutputBefore = CanonEvfOutput.remember(current, evfOutputBefore)
        val target = CanonEvfOutput.startValue(current)
        if (!writeCanonProp(PtpConstants.CANON_PROP_EVF_OUTPUT_DEVICE,
                            ByteWriter().u32(target).take())) {
            PtpLog.event("CanonCamera", "Evf_OutputDevice 启动写入失败 target=0x%X".format(target))
            return false
        }
        if (supportsOperation(PtpConstants.CANON_KEEP_DEVICE_ON)) {
            exec(PtpConstants.CANON_KEEP_DEVICE_ON, timeoutMs = 3000)
        }
        if (supportsOperation(PtpConstants.CANON_INITIATE_VIEWFINDER)) {
            val r = exec(PtpConstants.CANON_INITIATE_VIEWFINDER, timeoutMs = 5000)
            if (!r.ok) {
                PtpLog.event("CanonCamera", "InitiateViewfinder 被拒绝: ${PtpConstants.responseName(r.response)}")
                return false
            }
        }
        liveStarted = true
        return true
    }

    override fun stopLiveView() {
        if (!liveStarted && evfOutputBefore == null) return
        if (supportsOperation(PtpConstants.CANON_TERMINATE_VIEWFINDER)) {
            exec(PtpConstants.CANON_TERMINATE_VIEWFINDER, timeoutMs = 3000)
        }
        drainEvents()
        val current = readCanonPropU32(PtpConstants.CANON_PROP_EVF_OUTPUT_DEVICE)
        val target = CanonEvfOutput.stopValue(evfOutputBefore, current)
        if (target == null) {
            evfOutputBefore = null
        } else if (writeCanonProp(PtpConstants.CANON_PROP_EVF_OUTPUT_DEVICE,
                                  ByteWriter().u32(target).take())) {
            evfOutputBefore = null
        }
        liveStarted = false
    }

    override fun readLiveViewJpeg(): ByteArray? {
        if (!liveStarted && !startLiveView()) throw java.io.IOException("Canon 实时取景启动失败")
        val r = exec(PtpConstants.CANON_GET_VIEWFINDER_DATA,
                     longArrayOf(0x00200000L, 0L, 0L), timeoutMs = 2000)
        if (r.ioFailed) throw java.io.IOException("Canon GetViewFinderData IO: ${r.ioError}")
        if (!r.ok) {
            if (r.response != PtpConstants.RC_CANON_OBJECT_NOT_READY &&
                r.response != PtpConstants.RC_DEVICE_BUSY) {
                PtpLog.event("CanonCamera", "GetViewFinderData 返回 ${PtpConstants.responseName(r.response)}")
            }
            return null
        }
        return CanonProtocol.parseViewfinderJpeg(r.data)
    }

    override fun supportsHalfPress(): Boolean =
        supportsOperation(PtpConstants.CANON_REMOTE_RELEASE_ON) &&
            supportsOperation(PtpConstants.CANON_REMOTE_RELEASE_OFF)

    private fun canonRelease(pressed: Boolean, param: Long): Boolean {
        val op = if (pressed) PtpConstants.CANON_REMOTE_RELEASE_ON else PtpConstants.CANON_REMOTE_RELEASE_OFF
        if (!supportsOperation(op)) return false
        var r = exec(op, longArrayOf(param), timeoutMs = 3000)
        repeat(20) {
            if (r.ioFailed || r.ok || r.response != PtpConstants.RC_DEVICE_BUSY) return r.ok
            Thread.sleep(50)
            r = exec(op, longArrayOf(param), timeoutMs = 3000)
        }
        return r.ok
    }

    override fun setHalfPress(pressed: Boolean): Boolean {
        if (!supportsHalfPress()) return false
        return canonRelease(pressed, 1L)
    }

    override fun capture(doAf: Boolean): Boolean {
        drainEvents()
        if (supportsHalfPress()) {
            var fullPressed = false
            var ok = false
            try {
                if (!canonRelease(true, 1L)) return false
                if (canonRelease(true, 2L)) {
                    fullPressed = true
                    ok = true
                }
            } finally {
                if (fullPressed) canonRelease(false, 2L)
                canonRelease(false, 1L)
            }
            return ok
        }
        if (supportsOperation(PtpConstants.CANON_REMOTE_RELEASE)) {
            return exec(PtpConstants.CANON_REMOTE_RELEASE, timeoutMs = 5000).ok
        }
        return busyRetry(PtpConstants.OP_INITIATE_CAPTURE, longArrayOf(0, 0)).ok
    }

    private fun canonStorageIds(): List<Long> {
        val std = storageIds()
        if (std.isNotEmpty()) return std
        if (!supportsOperation(PtpConstants.CANON_GET_STORAGE_IDS)) return emptyList()
        val r = exec(PtpConstants.CANON_GET_STORAGE_IDS, timeoutMs = 5000)
        if (!r.ok) return emptyList()
        return try {
            val rd = ByteReader(r.data)
            val n = rd.u32().toInt().coerceIn(0, 64)
            (0 until n).map { rd.u32() }
        } catch (e: Exception) { emptyList() }
    }

    override fun enumerateImageHandles(formatFilter: Int): List<Long> {
        val standard = enumerateStandardTree(formatFilter)
        if (standard.isNotEmpty()) return standard
        folderCache.clear()
        if (!supportsOperation(PtpConstants.CANON_GET_OBJECT_INFO_EX)) return emptyList()
        val out = ArrayList<Long>()
        for (st in canonStorageIds()) {
            val r = exec(PtpConstants.CANON_GET_OBJECT_INFO_EX,
                         longArrayOf(st, 0xFFFFFFFFL, 0x100000L), timeoutMs = 15000)
            if (!r.ok) continue
            for (entry in CanonProtocol.parseFolderEntries(r.data)) {
                val oi = ObjectInfo()
                oi.storageId = if (entry.storageId != 0L) entry.storageId else st
                oi.objectFormat = entry.format
                oi.objectCompressedSize = entry.size
                oi.filename = entry.filename
                oi.captureDate = CanonProtocol.formatCaptureTime(entry.timeSeconds)
                oi.modificationDate = oi.captureDate
                folderCache[entry.handle] = oi
                if (entry.size > 0 && oi.isImage &&
                    (formatFilter == 0xFFFFFFFF.toInt() || oi.objectFormat == formatFilter)) {
                    out.add(entry.handle)
                }
            }
        }
        return out
    }

    override fun objectInfo(handle: Long): ObjectInfo? =
        folderCache[handle] ?: super.objectInfo(handle)

    private fun completeTransfer(handle: Long) {
        if (!supportsOperation(PtpConstants.CANON_TRANSFER_COMPLETE)) return
        exec(PtpConstants.CANON_TRANSFER_COMPLETE, longArrayOf(handle), timeoutMs = 3000)
    }

    private fun canonPartialFetch(handle: Long, chunk: Int): ByteArray? {
        val oi = objectInfo(handle) ?: return null
        val total = oi.objectCompressedSize.toInt()
        if (total <= 0) return null
        val out = java.io.ByteArrayOutputStream(total)
        while (out.size() < total) {
            val off = out.size()
            val want = minOf(chunk, total - off)
            val r = exec(PtpConstants.CANON_GET_PARTIAL_OBJECT,
                         longArrayOf(handle, off.toLong(), want.toLong()), null, 120000)
            if (!r.ok || r.data.isEmpty()) return null
            out.write(r.data)
        }
        return out.toByteArray()
    }

    override fun objectBytes(handle: Long): Pair<ByteArray?, String> {
        if (supportsOperation(PtpConstants.CANON_GET_OBJECT)) {
            val r = exec(PtpConstants.CANON_GET_OBJECT, longArrayOf(handle), timeoutMs = 120000)
            if (r.ok && r.data.isNotEmpty()) {
                completeTransfer(handle)
                return Pair(r.data, "Canon GetObject")
            }
            if (r.ioFailed) s.resync()
        }
        objectFull(handle, 120000)?.let {
            completeTransfer(handle)
            return Pair(it, "GetObject/GetPartialObject")
        }
        canonPartialFetch(handle, 1024 * 1024)?.let {
            completeTransfer(handle)
            return Pair(it, "Canon GetPartialObject(1MB)")
        }
        s.resync()
        canonPartialFetch(handle, 512 * 1024)?.let {
            completeTransfer(handle)
            return Pair(it, "Canon GetPartialObject(512KB)")
        }
        return Pair(null, "Canon 取图失败")
    }
}

class FujifilmCamera(s: PtpSession) : Camera(s) {
    @Volatile
    private var liveStarted = false
    private var openCaptureTxn = -1L

    override fun onSessionClosing() {
        stopLiveView()
    }

    override fun supportsLiveView(): Boolean =
        supportsOperation(PtpConstants.OP_INITIATE_OPEN_CAPTURE) &&
            supportsOperation(PtpConstants.OP_GET_OBJECT)

    override fun startLiveView(): Boolean {
        if (liveStarted) return true
        for (attempt in 0 until 5) {
            val r = exec(PtpConstants.OP_INITIATE_OPEN_CAPTURE, longArrayOf(0, 0), timeoutMs = 5000)
            if (r.ok) {
                openCaptureTxn = s.lastTransactionId
                liveStarted = true
                return true
            }
            if (r.ioFailed) return false
            Thread.sleep(50)
        }
        PtpLog.event("FujifilmCamera", "InitiateOpenCapture 连续失败")
        return false
    }

    override fun stopLiveView() {
        if (!liveStarted && openCaptureTxn < 0) return
        val txn = openCaptureTxn
        liveStarted = false
        openCaptureTxn = -1L
        if (txn >= 0 && supportsOperation(PtpConstants.OP_TERMINATE_OPEN_CAPTURE)) {
            exec(PtpConstants.OP_TERMINATE_OPEN_CAPTURE, longArrayOf(txn), timeoutMs = 3000)
        }
    }

    override fun readLiveViewJpeg(): ByteArray? {
        if (!liveStarted && !startLiveView()) throw java.io.IOException("Fujifilm 实时取景启动失败")
        var infoReady = false
        for (attempt in 0 until 5) {
            val r = exec(PtpConstants.OP_GET_OBJECT_INFO,
                         longArrayOf(PtpConstants.FUJI_PREVIEW_OBJECT_HANDLE), timeoutMs = 3000)
            if (r.ioFailed) throw java.io.IOException("Fujifilm GetObjectInfo IO: ${r.ioError}")
            if (r.ok) {
                infoReady = true
                break
            }
            Thread.sleep(5)
        }
        if (!infoReady) return null
        for (attempt in 0 until 5) {
            val r = exec(PtpConstants.OP_GET_OBJECT,
                         longArrayOf(PtpConstants.FUJI_PREVIEW_OBJECT_HANDLE), null, 6000)
            if (r.ioFailed) throw java.io.IOException("Fujifilm GetObject IO: ${r.ioError}")
            if (r.ok) {
                exec(PtpConstants.OP_DELETE_OBJECT,
                     longArrayOf(PtpConstants.FUJI_PREVIEW_OBJECT_HANDLE, 0), timeoutMs = 3000)
                return JpegExtract.find(r.data)
            }
            when (r.response) {
                PtpConstants.RC_DEVICE_BUSY -> { Thread.sleep(1); continue }
                PtpConstants.RC_ACCESS_DENIED -> { Thread.sleep(5); continue }
                else -> return null
            }
        }
        return null
    }

    override fun capture(doAf: Boolean): Boolean {
        if (liveStarted) stopLiveView()
        val hasPriority = supportsProperty(PtpConstants.FUJI_PROP_PRIORITY_MODE)
        if (hasPriority) setDevicePropU16(PtpConstants.FUJI_PROP_PRIORITY_MODE, 2)
        try {
            if (!setDevicePropU16(PtpConstants.FUJI_PROP_AF_CONTROL, 0x0200)) return false
            var r = exec(PtpConstants.OP_INITIATE_CAPTURE, longArrayOf(0, 0), timeoutMs = 5000)
            if (!r.ok) return false
            val afDeadline = System.currentTimeMillis() + 30_000
            while (true) {
                val af = readDevicePropU16(PtpConstants.FUJI_PROP_AF_STATUS)
                if (af == null) break
                if (af != 1) {
                    if (af == 3) {
                        setDevicePropU16(PtpConstants.FUJI_PROP_AF_CONTROL, 0x0004)
                        exec(PtpConstants.OP_INITIATE_CAPTURE, longArrayOf(0, 0), timeoutMs = 5000)
                        return false
                    }
                    break
                }
                if (System.currentTimeMillis() >= afDeadline) return false
                Thread.sleep(50)
            }
            if (!setDevicePropU16(PtpConstants.FUJI_PROP_AF_CONTROL, 0x0304)) return false
            r = exec(PtpConstants.OP_INITIATE_CAPTURE, longArrayOf(0, 0), timeoutMs = 5000)
            if (!r.ok) return false
            val stateDeadline = System.currentTimeMillis() + 60_000
            while (true) {
                val state = readDevicePropU16(PtpConstants.FUJI_PROP_CURRENT_STATE)
                if (state == null || state != 0) return true
                if (System.currentTimeMillis() >= stateDeadline) return false
                Thread.sleep(50)
            }
        } finally {
            if (hasPriority) setDevicePropU16(PtpConstants.FUJI_PROP_PRIORITY_MODE, 1)
        }
    }

    override fun enumerateImageHandles(formatFilter: Int): List<Long> =
        enumerateStandardTree(formatFilter)

    override fun objectBytes(handle: Long): Pair<ByteArray?, String> =
        objectFull(handle, 120000)?.let { Pair(it, "GetObject/GetPartialObject") }
            ?: Pair(null, "取图失败")
}

class PanasonicCamera(s: PtpSession) : Camera(s) {
    @Volatile
    private var liveStarted = false

    override fun onSessionClosing() {
        stopLiveView()
    }

    override fun supportsLiveView(): Boolean =
        supportsOperation(PtpConstants.PANASONIC_LIVEVIEW) &&
            supportsOperation(PtpConstants.PANASONIC_LIVEVIEW_IMAGE)

    override fun startLiveView(): Boolean {
        if (liveStarted) return true
        val r = exec(PtpConstants.PANASONIC_LIVEVIEW,
                     longArrayOf(PtpConstants.PANASONIC_LIVEVIEW_START), timeoutMs = 5000)
        if (!r.ok) {
            PtpLog.event("PanasonicCamera", "Liveview 启动被拒绝: ${PtpConstants.responseName(r.response)}")
            return false
        }
        Thread.sleep(100)
        liveStarted = true
        return true
    }

    override fun stopLiveView() {
        if (!liveStarted) return
        liveStarted = false
        exec(PtpConstants.PANASONIC_LIVEVIEW,
             longArrayOf(PtpConstants.PANASONIC_LIVEVIEW_STOP), timeoutMs = 5000)
    }

    override fun readLiveViewJpeg(): ByteArray? {
        if (!liveStarted && !startLiveView()) throw java.io.IOException("Panasonic 实时取景启动失败")
        for (attempt in 0 until 25) {
            val r = exec(PtpConstants.PANASONIC_LIVEVIEW_IMAGE, timeoutMs = 2000)
            if (r.ioFailed) throw java.io.IOException("Panasonic LiveviewImage IO: ${r.ioError}")
            if (r.ok) return JpegExtract.find(r.data)
            if (r.response == PtpConstants.RC_DEVICE_BUSY) {
                Thread.sleep(40)
                continue
            }
            return null
        }
        return null
    }

    override fun capture(doAf: Boolean): Boolean {
        if (liveStarted) stopLiveView()
        var waitMs = 1000L
        if (supportsOperation(PtpConstants.PANASONIC_GET_PROPERTY)) {
            val r = exec(PtpConstants.PANASONIC_GET_PROPERTY,
                         longArrayOf(PtpConstants.PANASONIC_PROP_SHUTTER_SPEED), timeoutMs = 3000)
            if (r.ok) {
                val prop = PanasonicProtocol.parseGetPropertyResponse(r.data)
                if (prop != null && prop.value.size >= 4) {
                    waitMs = PanasonicProtocol.shutterWaitMs(leU32(prop.value, 0))
                }
            }
        }
        val r = exec(PtpConstants.PANASONIC_INITIATE_CAPTURE,
                     longArrayOf(PtpConstants.PANASONIC_CAPTURE_TRIGGER), timeoutMs = 5000)
        if (!r.ok) return false
        Thread.sleep(waitMs)
        return true
    }

    override fun enumerateImageHandles(formatFilter: Int): List<Long> =
        enumerateStandardTree(formatFilter)

    override fun objectBytes(handle: Long): Pair<ByteArray?, String> =
        objectFull(handle, 120000)?.let { Pair(it, "GetObject/GetPartialObject") }
            ?: Pair(null, "取图失败")
}

enum class VendorKind { CANON, FUJIFILM, PANASONIC, NIKON, SONY, OTHER }

data class VendorEntry(val kind: VendorKind, val name: String, val usbVid: Int, val implemented: Boolean)

object Vendors {
    val TABLE = listOf(
        VendorEntry(VendorKind.CANON, "Canon", 1193, true),
        VendorEntry(VendorKind.NIKON, "Nikon", 1200, true),
        VendorEntry(VendorKind.FUJIFILM, "Fujifilm", 1227, true),
        VendorEntry(VendorKind.PANASONIC, "Panasonic", 1242, true),
        VendorEntry(VendorKind.SONY, "Sony", 1356, true),
        VendorEntry(VendorKind.OTHER, "Olympus", 1972, false),
        VendorEntry(VendorKind.OTHER, "Leica", 6808, false),
        VendorEntry(VendorKind.OTHER, "Ricoh", 9723, false),
        VendorEntry(VendorKind.OTHER, "Hasselblad", 10070, false),
        VendorEntry(VendorKind.OTHER, "OM System", 13218, false),
    )

    fun isCompatibleVendor(vid: Int) = TABLE.any { it.usbVid == vid }

    fun forUsbVid(vid: Int): VendorEntry? = TABLE.firstOrNull { it.usbVid == vid }

    fun makeCamera(kind: VendorKind, s: PtpSession): Camera? = when (kind) {
        VendorKind.CANON -> CanonCamera(s)
        VendorKind.FUJIFILM -> FujifilmCamera(s)
        VendorKind.PANASONIC -> PanasonicCamera(s)
        VendorKind.NIKON -> NikonCamera(s)
        VendorKind.SONY -> SonyCamera(s)
        VendorKind.OTHER -> null
    }
}
