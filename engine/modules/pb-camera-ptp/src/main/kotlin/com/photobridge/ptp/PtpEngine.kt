package com.photobridge.ptp

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.MediaScannerConnection
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.android.asCoroutineDispatcher
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.roundToLong

sealed class CameraState {
    data object Idle : CameraState()
    data object Connecting : CameraState()
    data class Connected(val deviceName: String, val vendor: String, val mode: String) : CameraState()
    data class Failed(val reason: String, val retryInMs: Long) : CameraState()
}

class PtpEngine private constructor(context: Context, private val config: Config) {

    data class Config(
        val photosDir: File,
    )

    data class CameraObject(
        val handle: Long,
        val name: String,
        val size: Long,
        val format: Int,
        val captureDate: String = "",
    )

    data class HalfPressState(
        val pressed: Boolean = false,
        val focused: Boolean = false,
        val rectangles: Int = 0,
        val message: String = "按住半按对焦",
    )

    data class LiveFrame(val image: SonyLiveView.Frame, val focused: Boolean)

    data class TouchFocusResult(val ok: Boolean, val message: String)

    companion object {
        private const val TAG = "PtpEngine"
        private const val WATCH_INTERVAL_MS = 2000L
        private const val LIVE_VIEW_TARGET_FPS = 25
        private const val LIVE_VIEW_FRAME_PERIOD_NS = 1_000_000_000L / LIVE_VIEW_TARGET_FPS
        private const val LIVE_VIEW_RETRY_DELAY_MS = 100L
        private const val LIVE_EMPTY_QUICK_RETRY_MS = 6L
        private const val LIVE_EMPTY_QUICK_RETRY_MAX = 2
        private const val LIVE_EMPTY_QUICK_RETRY_WINDOW_MS = 2000L
        private const val LIVE_WAIT_STATUS_MS = 800L
        private const val EVENT_PROPERTY_CHANGED = 0xC203
        private const val EVENT_CAPTURE_NOTIFY = 0xC206
        private const val EVENT_OBJECT_CONSUMED = 0xC202
        private const val EVENT_IMAGE_POLL_WINDOW_MS = 6000L
        private const val EVENT_IMAGE_POLL_INTERVAL_MS = 250L
        private const val RECENT_WINDOW_MS = 5 * 60 * 1000L
        private const val CONNECT_ATTEMPTS = 3
        private val CONNECT_RETRY_DELAYS_MS = longArrayOf(300L, 800L)
        private const val DIAGNOSTIC_REPORT_DELAY_MS = 500L
        private const val AUTO_RETRY_SLACK_MS = 50L

        @Volatile private var instance: PtpEngine? = null

        fun get(context: Context, config: Config): PtpEngine =
            instance ?: synchronized(this) {
                instance ?: PtpEngine(context.applicationContext, config).also { instance = it }
            }

        fun isJpegBytes(b: ByteArray): Boolean {
            if (b.size < 4) return false
            val soi = (b[0].toInt() and 0xFF) == 0xFF && (b[1].toInt() and 0xFF) == 0xD8
            if (!soi) return false
            if ((b[2].toInt() and 0xFF) != 0xFF) return false
            val m = b[3].toInt() and 0xFF
            return m == 0xD8 || m == 0xD9 || (m in 0xE0..0xEF) || m in intArrayOf(0xDB, 0xC0, 0xC4, 0xDD)
        }
    }

    private val appContext = context
    private val usbActionPermission = "${context.packageName}.ptp.USB_PERMISSION"
    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val ioThread = HandlerThread("ptp-io").apply { start() }
    private val ioHandler = Handler(ioThread.looper)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ptpDispatcher = ioHandler.asCoroutineDispatcher("ptp-io")
    private val controlMutex = Mutex()
    private var captureSeriesActive = false
    private var captureSeriesTransferring = false
    private var captureSeriesPreview = false
    private var sceneSettingsActive = false

    val photosDir: File get() = config.photosDir

    init { config.photosDir.mkdirs() }

    private val _state = MutableStateFlow<CameraState>(CameraState.Idle)
    val state: StateFlow<CameraState> = _state

    private val _logLines = MutableStateFlow<List<String>>(emptyList())
    val logLines: StateFlow<List<String>> = _logLines
    private val logBuf = ArrayDeque<String>()

    private val _newPhotos = MutableStateFlow<List<File>>(emptyList())
    val newPhotos: StateFlow<List<File>> = _newPhotos

    private val _liveFrames = MutableStateFlow<LiveFrame?>(null)
    val liveFrames: StateFlow<LiveFrame?> = _liveFrames

    private val _liveStatus = MutableStateFlow("实时取景未开启")
    val liveStatus: StateFlow<String> = _liveStatus

    private val _exposureReadout = MutableStateFlow(ExposureReadout())
    val exposureReadout: StateFlow<ExposureReadout> = _exposureReadout

    private val _halfPressState = MutableStateFlow(HalfPressState())
    val halfPressState: StateFlow<HalfPressState> = _halfPressState

    val supportsLiveView: Boolean
        get() = _state.value is CameraState.Connected && camera?.supportsLiveView() == true

    private var failCount = 0
    private var lastErrorAt = 0L
    private var cooling = false
    private val cooldownMs: Long
        get() = if (failCount == 0) 0L
                else (3000L shl (failCount - 1)).coerceIn(3000L, 60000L)

    private var currentDevice: UsbDevice? = null
    private var camera: Camera? = null
    @Volatile private var transport: UsbTransport? = null
    @Volatile private var connectionJob: Job? = null
    @Volatile private var retryJob: Job? = null
    @Volatile private var manuallyDisconnected = false
    @Volatile private var suppressDiagnostics = false
    private var sessionCloseUnconfirmed = false
    private var watchJob: Job? = null
    private var registered = false
    @Volatile private var eventPumpRunning = false
    @Volatile private var eventGeneration = 0
    private var eventPumpThread: Thread? = null
    private val propertyRefreshPending = AtomicBoolean(false)
    @Volatile private var imageEventUntil = 0L
    @Volatile private var imageEventPollRunnable: Runnable? = null
    private val seenKeys = HashSet<String>()
    private val baselineKeys = HashSet<String>()

    @Volatile private var cameraObjectsCache: List<CameraObject> = emptyList()
    private val cameraObjectsLock = Any()
    @Volatile private var baselineCompleted = false
    @Volatile private var baselineLatch = java.util.concurrent.CountDownLatch(1)

    private val confirmCount = HashMap<String, Int>()

    @Volatile private var liveRequested = false
    private var liveFailures = 0
    private var nextReadoutAt = 0L
    private var lastLiveFrameAt = 0L
    private var liveEmptyRetries = 0
    private var lastLiveDeniedAt = 0L
    private var livePausedForTransfer = false

    @Volatile private var halfPressRequested = false
    private var halfPressCamera: Camera? = null
    private var ignoreReleasedFocusUntil = 0L
    private var focusFrameAt = 0L

    private val cameraObjectOrder =
        compareByDescending<CameraObject> { it.captureDate }.thenByDescending { it.name }

    private val _diagnosticReport = MutableStateFlow<PtpDiagnosticReport?>(null)
    val diagnosticReport: StateFlow<PtpDiagnosticReport?> = _diagnosticReport
    private val _diagnosticCameraInfo = MutableStateFlow<String?>(null)
    val diagnosticCameraInfo: StateFlow<String?> = _diagnosticCameraInfo
    private val diagnostics = PtpDiagnostics(
        publish = { report -> scheduleDiagnosticReport(report) },
        identityChanged = { _diagnosticCameraInfo.value = it },
        suppressed = { manuallyDisconnected || suppressDiagnostics || deviceDetached() },
    )

    private fun deviceDetached(): Boolean {
        val device = currentDevice ?: return false
        return !usbManager.deviceList.containsKey(device.deviceName)
    }

    private fun scheduleDiagnosticReport(report: PtpDiagnosticReport) {
        mainHandler.postDelayed({
            if (diagnostics.isCurrent(report) && !manuallyDisconnected && !suppressDiagnostics && !deviceDetached()) {
                _diagnosticReport.compareAndSet(null, report)
            }
        }, DIAGNOSTIC_REPORT_DELAY_MS)
    }

    fun latestDiagnosticReport(report: PtpDiagnosticReport): PtpDiagnosticReport = diagnostics.latest(report)

    fun dismissDiagnosticReport(report: PtpDiagnosticReport) {
        _diagnosticReport.compareAndSet(report, null)
    }

    fun reportDiagnosticIssue(key: String, reason: String) = diagnostics.issue(key, reason)

    fun log(msg: String) {
        val safe = PtpLog.safeMessage(msg)
        PtpLog.i(TAG, safe)
        synchronized(logBuf) {
            logBuf.addLast("${SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())} $safe")
            while (logBuf.size > 200) logBuf.removeFirst()
            _logLines.value = logBuf.toList()
        }
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    val device: UsbDevice? = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    if (device == null) { log("usb+ 但取不到设备"); return }
                    if (!Vendors.isCompatibleVendor(device.vendorId)) {
                        log("usb+ vid=${device.vendorId} 不在白名单，忽略")
                        return
                    }
                    log("usb+ vid=${device.vendorId} ${device.productName ?: "?"}")
                    manuallyDisconnected = false
                    mainHandler.postDelayed({
                        if (usbManager.deviceList.containsKey(device.deviceName)) requestConnect(device)
                    }, 300L)
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val device: UsbDevice? = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    log("usb- vid=${device?.vendorId ?: -1}")
                    onDetached()
                }
                usbActionPermission -> {
                    val device: UsbDevice? = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (!granted) {
                        log("USB 权限被拒绝")
                        recordFailure("权限被拒绝", retryable = false)
                        return
                    }
                    log("USB 权限已授予，开始连接")
                    if (device != null) connectDevice(device)
                }
            }
        }
    }

    fun connectFromAttachIntent(device: UsbDevice?) {
        if (device == null) {
            reconnectIfAttached()
            return
        }
        if (!Vendors.isCompatibleVendor(device.vendorId)) return
        manuallyDisconnected = false
        requestConnect(device)
    }

    fun reconnectIfAttached() {
        manuallyDisconnected = false
        if (_state.value is CameraState.Connecting ||
            (_state.value is CameraState.Connected && camera != null)) return
        resetFailure()
        val devices = usbManager.deviceList.values
        log("重连扫描：${devices.size} 个设备 " +
            devices.joinToString { "${it.vendorId}:${it.productId}:${it.deviceName}" })
        val device = devices.firstOrNull { Vendors.isCompatibleVendor(it.vendorId) }
        if (device == null) {
            log("重连：当前没有已插入的兼容相机")
            return
        }
        log("重连：发现 ${device.productName ?: device.deviceName}，重新发起连接")
        requestConnect(device)
    }

    fun register() {
        if (registered) {
            if (!manuallyDisconnected) reconnectIfAttached()
            return
        }
        registered = true
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction(usbActionPermission)
        }
        if (android.os.Build.VERSION.SDK_INT >= 33)
            appContext.registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else
            appContext.registerReceiver(usbReceiver, filter)
        if (manuallyDisconnected) return
        val devices = usbManager.deviceList.values
        log("USB 扫描：${devices.size} 个设备 " +
            devices.joinToString { "${it.vendorId}:${it.productId}:${it.deviceName}" })
        devices.firstOrNull { Vendors.isCompatibleVendor(it.vendorId) }
            ?.let { requestConnect(it) }
    }

    fun unregister() {
        if (!registered) return
        registered = false
        runCatching { appContext.unregisterReceiver(usbReceiver) }
    }

    private fun guardAllows(): Boolean {
        val now = System.currentTimeMillis()
        if (failCount >= 5) {
            log("USB 连接失败次数过多 ($failCount/5), 已停止自动重连")
            return false
        }
        if (lastErrorAt > 0 && now - lastErrorAt > 60000) {
            log("距上次错误已超过 60000ms, 重置错误计数")
            resetFailure()
            return true
        }
        if (cooling) {
            val remain = cooldownMs - (now - lastErrorAt)
            if (remain > 0) {
                log("USB 连接在冷却期中, 剩余 ${remain}ms (第 $failCount 次失败)")
                return false
            }
            log("冷却期结束, 允许重新连接")
            cooling = false
        }
        return true
    }

    private fun recordFailure(reason: String, retryable: Boolean = true) {
        suppressDiagnostics = false
        diagnostics.issue("connect", "相机连接失败")
        failCount++
        lastErrorAt = System.currentTimeMillis()
        cooling = true
        log("USB 连接错误 (第 $failCount 次): $reason")
        if (failCount >= 5) {
            log("已达到最大重试次数 (5), 停止自动重连")
            _state.value = CameraState.Failed(reason, Long.MAX_VALUE)
            return
        }
        val waitMs = cooldownMs
        _state.value = CameraState.Failed(reason, waitMs)
        if (retryable) scheduleAutoRetry(waitMs)
    }

    private fun scheduleAutoRetry(delayMs: Long) {
        retryJob?.cancel()
        if (delayMs == Long.MAX_VALUE) return
        retryJob = scope.launch {
            delay(delayMs + AUTO_RETRY_SLACK_MS)
            if (manuallyDisconnected || suppressDiagnostics ||
                _state.value is CameraState.Connected || _state.value is CameraState.Connecting) return@launch
            val device = currentDevice?.takeIf { usbManager.deviceList.containsKey(it.deviceName) }
                ?: usbManager.deviceList.values.firstOrNull { Vendors.isCompatibleVendor(it.vendorId) }
                ?: return@launch
            mainHandler.post { if (!manuallyDisconnected) requestConnect(device) }
        }
    }

    private fun resetFailure() {
        retryJob?.cancel()
        retryJob = null
        failCount = 0
        lastErrorAt = 0
        cooling = false
    }

    fun requestConnect(device: UsbDevice) {
        if (!guardAllows()) return
        currentDevice = device
        if (usbManager.hasPermission(device)) {
            log("USB 权限已存在，直接连接")
            connectDevice(device)
            return
        }
        val pi = PendingIntent.getBroadcast(
            appContext, device.deviceId,
            Intent(usbActionPermission).setPackage(appContext.packageName),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        try {
            usbManager.requestPermission(device, pi)
        } catch (e: Exception) {
            recordFailure("requestPermission 异常: ${e.message}", retryable = false)
        }
    }

    @Synchronized private fun connectDevice(device: UsbDevice) {
        if (manuallyDisconnected || _state.value is CameraState.Connecting ||
            (_state.value is CameraState.Connected && camera != null)) return
        _state.value = CameraState.Connecting
        connectionJob = scope.launch(ptpDispatcher) {
            if (!manuallyDisconnected) connectAndWatch(device)
        }
    }

    private fun connectAndWatch(device: UsbDevice): Boolean {
        baselineCompleted = false
        baselineLatch = java.util.concurrent.CountDownLatch(1)
        cameraObjectsCache = emptyList()
        try {
            if (!doConnect(device) || manuallyDisconnected) return false
            primeBaseline()
        } finally {
            baselineCompleted = true
            baselineLatch.countDown()
        }
        if (manuallyDisconnected || camera == null) return false
        startWatch()
        return true
    }

    private class ConnectAttempt(val transport: UsbTransport, val camera: Camera)

    private fun openSessionOnce(device: UsbDevice, entry: VendorEntry): Pair<ConnectAttempt?, String> {
        val conn = try {
            usbManager.openDevice(device)
        } catch (e: Exception) {
            return null to "openDevice 异常: ${e.message}"
        } ?: return null to "openDevice 返回 null（权限未授予或设备忙）"
        val iface = try {
            UsbTransport.interfaceOf(device)
        } catch (e: Exception) {
            runCatching { conn.close() }
            return null to "找 PTP 接口失败: ${e.message}"
        }
        if (iface == null) {
            runCatching { conn.close() }
            return null to "设备没有可用的 PTP 接口"
        }
        val t = try {
            UsbTransport(conn, iface)
        } catch (e: Exception) {
            runCatching { conn.close() }
            return null to "PTP 接口异常: ${e.message}"
        }
        if (!t.claim()) {
            t.close()
            return null to "claimInterface 失败"
        }
        val s = PtpSession(t).apply { diagnostics = this@PtpEngine.diagnostics }
        val cam = Vendors.makeCamera(entry.kind, s)
        if (cam == null) {
            t.close()
            return null to "厂商 ${entry.name} 未实现"
        }
        return try {
            if (cam.openSession()) ConnectAttempt(t, cam) to ""
            else {
                runCatching { t.close() }
                null to "OpenSession 被拒"
            }
        } catch (e: Exception) {
            runCatching { t.close() }
            null to "OpenSession 异常: ${e.message}"
        }
    }

    private fun doConnect(device: UsbDevice): Boolean {
        closeAll()
        currentDevice = device
        val entry = Vendors.forUsbVid(device.vendorId)
        diagnostics.begin(entry, device.vendorId, device.productId, device.productName)
        if (entry == null || !entry.implemented) {
            recordFailure("厂商 ${entry?.name ?: "vid=${device.vendorId}"} 还没有实现", retryable = false)
            return false
        }
        suppressDiagnostics = true
        var lastReason = "OpenSession 被拒"
        try {
            for (attempt in 1..CONNECT_ATTEMPTS) {
                if (manuallyDisconnected) return false
                if (!usbManager.deviceList.containsKey(device.deviceName)) {
                    lastReason = "相机已移除"
                    break
                }
                if (attempt > 1) log("连接重试 ${attempt}/${CONNECT_ATTEMPTS}：${device.productName ?: device.deviceName}")
                val (opened, reason) = openSessionOnce(device, entry)
                if (opened != null) {
                    val t = opened.transport
                    val cam = opened.camera
                    transport = t
                    camera = cam
                    startEventPump(t)
                    sessionCloseUnconfirmed = false
                    resetFailure()
                    val name = cam.deviceInfo.model.ifEmpty { device.productName ?: entry.name }
                    val mode = when {
                        entry.kind != VendorKind.SONY -> "USB_PtpMode"
                        cam is SonyCamera && !cam.isSonyPrivateMode -> "USB_PtpMode(标准 PTP / MTP)"
                        else -> "USB_PtpMode(电脑遥控)"
                    }
                    val info = cam.deviceInfo
                    diagnostics.record("DeviceInfo standardVersion=${info.standardVersion} vendorExtensionId=${info.vendorExtensionId} " +
                        "vendorExtensionVersion=${info.vendorExtensionVersion} functionalMode=${info.functionalMode} " +
                        "operations=${info.operationsSupported.joinToString { "0x%04X".format(it) }} " +
                        "properties=${info.devicePropertiesSupported.joinToString { "0x%04X".format(it) }} " +
                        "events=${info.eventsSupported.joinToString { "0x%04X".format(it) }} " +
                        "captureFormats=${info.captureFormats.joinToString { "0x%04X".format(it) }} " +
                        "imageFormats=${info.imageFormats.joinToString { "0x%04X".format(it) }}")
                    _state.value = CameraState.Connected(name, entry.name, mode)
                    log("已连接: $name（${cam.deviceInfo.manufacturer}）操作 ${cam.deviceInfo.operationsSupported.size} 项 / "
                        + "属性 ${cam.deviceInfo.devicePropertiesSupported.size} 项")
                    if (cam is SonyCamera) {
                        log("索尼取图模式：" + when {
                            !cam.isSonyPrivateMode -> "标准 PTP（MTP/存储模式），递归列卡（JPG + ARW 都能列）"
                            cam.cardAvailable -> "卡内枚举（存储/MTP 模式，JPG + ARW 都能列）"
                            else -> "电脑遥控模式（只能取连上之后拍进 SDRAM 缓冲的新图；卡里的照片看不到）"
                        })
                    }
                    return true
                }
                lastReason = reason
                log("连接尝试 $attempt/$CONNECT_ATTEMPTS 失败：$reason")
                if (attempt < CONNECT_ATTEMPTS) {
                    val waitMs = CONNECT_RETRY_DELAYS_MS[minOf(attempt - 1, CONNECT_RETRY_DELAYS_MS.lastIndex)]
                    if (manuallyDisconnected) return false
                    Thread.sleep(waitMs)
                }
            }
        } finally {
            suppressDiagnostics = false
        }
        if (manuallyDisconnected || !usbManager.deviceList.containsKey(device.deviceName)) return false
        recordFailure(lastReason)
        return false
    }

    private fun objectKey(oi: ObjectInfo, handle: Long): String =
        "$handle:${oi.filename}:${oi.objectCompressedSize}"

    private fun primeBaseline() {
        val cam = camera ?: return
        baselineKeys.clear()
        confirmCount.clear()
        if (cam is SonyCamera && !cam.isSonyPrivateMode) {
            log("相机基线：标准 PTP/MTP 模式跳过旧枚举，由相机照片页按需读取")
            return
        }
        val found = runCatching {
            cam.enumerateImageHandles(0xFFFFFFFF.toInt()).mapNotNull { h ->
                cam.objectInfo(h)?.let { h to it }
            }
        }.getOrDefault(emptyList())
        val now = System.currentTimeMillis()
        val recent = if (cam is SonyCamera && !cam.isSonyPrivateMode) {
            found.filter { (_, oi) ->
                captureAgeMs(oi.captureDate, now)?.let { it <= RECENT_WINDOW_MS } == true
            }.map { (h, oi) -> objectKey(oi, h) }.toSet()
        } else emptySet()
        val keys = found.map { (h, oi) -> objectKey(oi, h) }
        baselineKeys.addAll(keys.filter { it !in recent })
        val objects = found.map { (h, oi) ->
            CameraObject(h, objectDisplayName(cam, oi, h), oi.objectCompressedSize,
                oi.objectFormat, oi.captureDate)
        }.sortedWith(cameraObjectOrder)
        synchronized(cameraObjectsLock) { cameraObjectsCache = objects }
        log("相机基线：已存在 ${keys.size} 张（自动导入只处理新图）" +
            if (recent.isNotEmpty()) "；其中 ${recent.size} 张是最近 5 分钟拍的，留给自动导入" else "")
    }

    private fun captureAgeMs(captureDate: String, now: Long): Long? {
        if (captureDate.length < 15) return null
        return runCatching {
            val fmt = SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US)
            fmt.isLenient = false
            val t = fmt.parse(captureDate.substring(0, 15))?.time ?: return null
            (now - t).coerceAtLeast(0)
        }.getOrNull()
    }

    private fun startWatch() {
        watchJob?.cancel()
        watchJob = scope.launch {
            var heartbeatFails = 0
            var bulkCardLogged = false
            while (currentDevice != null && camera != null) {
                val cam = camera ?: break
                val t0 = System.currentTimeMillis()
                val bulkCard = cam is SonyCamera &&
                    (!cam.isSonyPrivateMode || (cam.cardAvailable && cameraObjectsCache.size > 100))
                try {
                    val alive = withContext(ptpDispatcher) {
                        (captureSeriesTransferring || heartbeat(cam)).also { alive ->
                            if (alive && cam is SonyCamera) _exposureReadout.value = cam.exposureReadout()
                        }
                    }
                    if (!alive) {
                        heartbeatFails++
                        log("心跳 $heartbeatFails 失败（会话可能已死）")
                        if (heartbeatFails >= 3) {
                            diagnostics.issue("heartbeat", "相机连续三次心跳失败")
                            log("连续 3 次心跳失败 → 分级恢复：重开会话")
                            recoverSession(cam)
                            heartbeatFails = 0
                        }
                    } else {
                        heartbeatFails = 0
                        if (bulkCard) {
                            if (!bulkCardLogged) {
                                bulkCardLogged = true
                                log("卡模式：${cameraObjectsCache.size} 张，自动轮询关闭（请用 listCameraObjects + importCameraObjects）")
                            }
                        } else {
                            withContext(ptpDispatcher) { fetchNewImages(cam) }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    heartbeatFails++
                    log("轮询异常: ${e.message}")
                    if (heartbeatFails >= 3) {
                        recoverSession(cam)
                        heartbeatFails = 0
                    }
                }
                val spent = System.currentTimeMillis() - t0
                if (spent < WATCH_INTERVAL_MS) delay(WATCH_INTERVAL_MS - spent)
            }
        }
    }

    private fun heartbeat(cam: Camera): Boolean {
        if (cam is SonyCamera) {
            if (!cam.isSonyPrivateMode) {
                return cam.probeOperation(PtpConstants.OP_GET_STORAGE_IDS) != null
            }
            if (cam.fetchAllPropData()) return true
            cam.resyncOnce()
            return cam.fetchAllPropData()
        }
        return cam.heartbeat()
    }

    fun listCameraObjects(): List<CameraObject> {
        if (camera == null) return emptyList()
        val cached = cameraObjectsCache
        if (cached.isNotEmpty()) {
            log("相机列表：复用连接时的枚举缓存 ${cached.size} 张")
            return cached
        }
        if (!baselineLatch.await(60, java.util.concurrent.TimeUnit.SECONDS)) {
            log("相机列表：等待整卡枚举超时（60s），再自己枚举一次")
        }
        val afterWait = cameraObjectsCache
        if (afterWait.isNotEmpty()) {
            log("相机列表：复用整卡枚举结果 ${afterWait.size} 张")
            return afterWait
        }
        if (baselineCompleted) log("相机列表：整卡枚举完成，0 张，再重试一次")

        val latch = java.util.concurrent.CountDownLatch(1)
        val result = java.util.Collections.synchronizedList(mutableListOf<CameraObject>())
        ioHandler.post {
            try {
                if (captureSeriesActive) return@post
                val cam = camera
                if (cam == null) return@post
                val handles = LinkedHashSet<Long>()
                runCatching { cam.enumerateImageHandles(0xFFFFFFFF.toInt()) }
                    .getOrDefault(emptyList()).forEach { handles.add(it) }
                for (h in handles) {
                    val oi = cam.objectInfo(h) ?: continue
                    if (!isCandidateImage(cam, oi, h)) continue
                    val display = objectDisplayName(cam, oi, h)
                    result.add(CameraObject(
                        h, display, oi.objectCompressedSize, oi.objectFormat, oi.captureDate,
                    ))
                }
                if (result.isNotEmpty()) {
                    val sorted = result.sortedWith(cameraObjectOrder)
                    synchronized(cameraObjectsLock) { cameraObjectsCache = sorted }
                }
            } finally {
                latch.countDown()
            }
        }
        latch.await(60, java.util.concurrent.TimeUnit.SECONDS)
        return result.sortedWith(cameraObjectOrder)
    }

    fun cameraThumb(obj: CameraObject): ByteArray? {
        val latch = java.util.concurrent.CountDownLatch(1)
        var out: ByteArray? = null
        ioHandler.post {
            try {
                if (captureSeriesActive) return@post
                out = camera?.objectThumb(obj.handle)
            } finally {
                latch.countDown()
            }
        }
        latch.await(10, java.util.concurrent.TimeUnit.SECONDS)
        return out
    }

    fun importCameraObjects(objects: List<CameraObject>) {
        ioHandler.post {
            if (captureSeriesActive) {
                log("功能拍摄期间暂不支持相机对象导入")
                return@post
            }
            val cam = camera ?: return@post
            for (obj in objects) {
                val now = runCatching { cam.objectInfo(obj.handle) }.getOrNull()
                val realName = now?.filename?.takeIf { it.isNotBlank() } ?: obj.name
                val expectSize = now?.objectCompressedSize?.takeIf { it > 0 } ?: obj.size
                val realFormat = now?.objectFormat ?: obj.format
                if (now != null && obj.name.isNotBlank() && realName != obj.name) {
                    log("注意：句柄 0x${java.lang.Long.toHexString(obj.handle)} 对象已变更，按新对象保存")
                }

                val t0 = System.currentTimeMillis()
                val (bytes, note) = cam.objectBytes(obj.handle)
                val dlMs = System.currentTimeMillis() - t0
                if (bytes == null || bytes.isEmpty()) {
                    log("取图失败 (0x${java.lang.Long.toHexString(obj.handle)}): $note")
                    continue
                }
                if (!isImageBytes(bytes)) {
                    log("取回 ${bytes.size} 字节但不是 JPEG/TIFF，丢弃")
                    continue
                }
                if (expectSize > 0 && kotlin.math.abs(bytes.size - expectSize) > 4096) {
                    log("大小不符：对象报 $expectSize 字节，实得 ${bytes.size} → 疑似上一张/未写完")
                    continue
                }
                val ext = extForFormat(realFormat, bytes, realName)
                val f = cameraTarget(photosDir, realName.ifBlank { "photo_${obj.handle}.$ext" }, obj.handle)
                f.writeBytes(bytes)
                MediaScannerConnection.scanFile(appContext, arrayOf(f.absolutePath), null, null)
                val kbps = if (dlMs > 0) bytes.size.toLong() * 1000 / dlMs / 1024 else 0
                log("✅ 已保存 (${bytes.size / 1024} KB, ${dlMs}ms, $kbps KB/s, $note)")
                _newPhotos.value = _newPhotos.value + f
            }
        }
    }

    fun importNow() {
        ioHandler.post {
            val cam = camera
            if (cam == null) {
                log("从相机导入：当前没有已连接会话")
                return@post
            }
            log("从相机导入：开始扫描…")
            fetchNewImages(cam)
            log("从相机导入：扫描结束")
        }
    }

    private fun isCandidateImage(cam: Camera, oi: ObjectInfo, handle: Long): Boolean {
        if (oi.isImage) return true
        if (cam !is SonyCamera) return false
        if (oi.objectCompressedSize <= 0) return false
        if (oi.objectCompressedSize < 64 * 1024) return false
        val begin = PtpConstants.SONY_BUF_HANDLE_BEGIN
        val end = begin + PtpConstants.SONY_BUF_HANDLE_COUNT - 1
        return handle in begin..end && oi.objectFormat == PtpConstants.OF_UNDEFINED
    }

    private fun objectDisplayName(cam: Camera, oi: ObjectInfo, handle: Long): String {
        if (oi.filename.isNotBlank()) return oi.filename
        val ext = when {
            oi.objectFormat == PtpConstants.OF_JPEG -> "JPG"
            cam is SonyCamera -> "ARW"
            else -> "BIN"
        }
        return "IMG_${java.lang.Long.toHexString(handle).uppercase(Locale.US)}.$ext"
    }

    private fun rememberCameraObject(cam: Camera, oi: ObjectInfo, handle: Long) {
        val obj = CameraObject(
            handle, objectDisplayName(cam, oi, handle),
            oi.objectCompressedSize, oi.objectFormat, oi.captureDate,
        )
        synchronized(cameraObjectsLock) {
            if (cameraObjectsCache.none { it.handle == handle }) {
                cameraObjectsCache = (cameraObjectsCache + obj).sortedWith(cameraObjectOrder)
            }
        }
    }

    private fun extForFormat(format: Int, bytes: ByteArray, name: String): String = when (format) {
        PtpConstants.OF_JPEG -> "jpg"
        PtpConstants.OF_TIFF -> "tif"
        PtpConstants.OF_NEF -> "nef"
        PtpConstants.OF_DNG -> "dng"
        PtpConstants.OF_ARW -> "arw"
        else -> {
            val fromName = name.substringAfterLast('.', "").lowercase(Locale.US)
            when {
                fromName.isNotEmpty() && fromName.length <= 5 -> fromName
                isJpegBytes(bytes) -> "jpg"
                else -> "arw"
            }
        }
    }

    private fun isImageBytes(b: ByteArray): Boolean {
        if (isJpegBytes(b)) return true
        if (b.size >= 4) {
            val le = b[0] == 'I'.code.toByte() && b[1] == 'I'.code.toByte() &&
                b[2] == 42.toByte() && b[3] == 0.toByte()
            val be = b[0] == 'M'.code.toByte() && b[1] == 'M'.code.toByte() &&
                b[2] == 0.toByte() && b[3] == 42.toByte()
            if (le || be) return true
        }
        return false
    }

    private fun fetchNewImages(cam: Camera) {
        if (captureSeriesActive) return
        try {
            fetchNewImagesSerial(cam)
        } finally {
            resumeLiveAfterTransfer()
        }
    }

    private fun fetchNewImagesSerial(cam: Camera) {
        if (cam is SonyCamera && !cam.cardAvailable) {
            val pend = cam.refreshPendingImages()
                ?: error("读取相机待传输状态失败，未使用旧缓存")
            if (!pend.second || pend.first == 0) return
        }
        pauseLiveForTransfer()
        val handles = LinkedHashSet<Long>()
        runCatching { cam.enumerateImageHandles(0xFFFFFFFF.toInt()) }
            .getOrDefault(emptyList())
            .forEach { handles.add(it) }
        if (cam is SonyCamera && !cam.cardAvailable) {
            val dump = handles.joinToString(" | ") { h ->
                val i = cam.objectInfo(h)
                if (i == null) "0x${java.lang.Long.toHexString(h)}:?"
                else "0x${java.lang.Long.toHexString(h)}:${i.filename}:${i.objectCompressedSize}:${i.captureDate}"
            }
            log("缓冲对象[$handles.size] $dump")
        }
        for (h in handles) {
            val oi = cam.objectInfo(h) ?: continue
            if (!isCandidateImage(cam, oi, h)) continue
            rememberCameraObject(cam, oi, h)
            val key = objectKey(oi, h)
            if (seenKeys.contains(key) || baselineKeys.contains(key)) continue
            val seenTimes = (confirmCount[key] ?: 0) + 1
            confirmCount[key] = seenTimes
            if (seenTimes < 2) {
                log("等待相机写入完成")
                continue
            }
            val t0 = System.currentTimeMillis()
            val (bytes, pathNote) = cam.objectBytes(h)
            val dlMs = System.currentTimeMillis() - t0
            if (bytes == null || bytes.isEmpty()) {
                log("取图失败: $pathNote")
                continue
            }
            if (!isImageBytes(bytes)) {
                log("取回 ${bytes.size} 字节但魔数不是 JPEG/TIFF → 丢弃（下次再试）")
                continue
            }
            if (oi.objectCompressedSize > 0 && kotlin.math.abs(bytes.size - oi.objectCompressedSize) > 4096) {
                log("大小不符：对象报 ${oi.objectCompressedSize} 字节，实得 ${bytes.size} → 疑似上一张/未写完，重试")
                confirmCount.remove(key)
                continue
            }
            seenKeys.add(key)
            confirmCount.remove(key)
            val name = oi.filename.ifEmpty {
                val ext = extForFormat(oi.objectFormat, bytes, "")
                "IMG_${java.lang.Long.toHexString(h).uppercase(Locale.US)}.$ext"
            }
            val f = cameraTarget(photosDir, name, h)
            f.writeBytes(bytes)
            MediaScannerConnection.scanFile(appContext, arrayOf(f.absolutePath), null, null)
            val kbps = if (dlMs > 0) bytes.size.toLong() * 1000 / dlMs / 1024 else 0
            log("✅ 已保存 (${bytes.size / 1024} KB, ${dlMs}ms, $kbps KB/s, $pathNote)")
            _newPhotos.value = _newPhotos.value + f
        }
    }

    private val liveTick = object : Runnable {
        override fun run() {
            ioHandler.removeCallbacks(this)
            if (!liveRequested) return
            if (livePausedForTransfer) return
            if (captureSeriesTransferring || (captureSeriesActive && !captureSeriesPreview)) {
                _liveStatus.value = if (captureSeriesTransferring) "正在取图，请稍等…"
                    else "功能拍摄中，取景暂停…"
                ioHandler.postDelayed(this, 200)
                return
            }
            val cam = camera ?: return
            if (!cam.supportsLiveView()) return
            val start = SystemClock.elapsedRealtime()
            val startedNs = SystemClock.elapsedRealtimeNanos()
            var frameReceived = false
            val usb = transport
            usb?.readLimit = 16 * 1024
            try {
                if (cam is SonyCamera) {
                    val frame = cam.liveViewFrame()
                    val remoteHalf = halfPressRequested && halfPressCamera === cam
                    val holdingOrReleasing = halfPressCamera === cam
                    val focus = frame?.takeIf {
                        remoteHalf || !holdingOrReleasing && start >= ignoreReleasedFocusUntil
                    }?.focus.orEmpty()
                    val hasFocus = focus.isNotEmpty()
                    val hadFocus = _liveFrames.value?.image?.focus?.isNotEmpty() == true
                    val eventRefresh = propertyRefreshPending.getAndSet(false)
                    if (eventRefresh || start >= nextReadoutAt || hasFocus && !hadFocus) {
                        if (cam.fetchAllPropData()) _exposureReadout.value = cam.exposureReadout()
                        nextReadoutAt = start + if (remoteHalf || hasFocus) 150 else 1000
                    }
                    if (frame != null) {
                        if (!liveRequested) return
                        frameReceived = true
                        lastLiveDeniedAt = 0L
                        val focused = cam.currentProp(0xD213) == 2L
                        if (remoteHalf) {
                            _halfPressState.value = HalfPressState(true, focused, focus.size,
                                when {
                                    hasFocus && focused -> "已合焦 · 显示相机对焦框"
                                    hasFocus -> "对焦中 · 显示相机对焦框"
                                    focused -> "已合焦 · 相机未返回对焦框位置"
                                    else -> "对焦中 · 等待相机对焦框"
                                })
                        }
                        if (hasFocus) focusFrameAt = start
                        lastLiveFrameAt = start
                        liveEmptyRetries = 0
                        _liveFrames.value = LiveFrame(
                            if (focus === frame.focus) frame else frame.copy(focus = focus),
                            hasFocus && focused,
                        )
                        _liveStatus.value = "实时取景"
                        liveFailures = 0
                    } else {
                        if (cam.lastLiveViewDenied) lastLiveDeniedAt = start
                        if (start - focusFrameAt >= 250) clearLiveFocus()
                        if (start - lastLiveFrameAt >= LIVE_WAIT_STATUS_MS) {
                            _liveStatus.value = "等待相机取景帧，请确认电脑遥控模式"
                            if (start - lastLiveFrameAt >= 10_000 &&
                                (lastLiveDeniedAt == 0L || start - lastLiveDeniedAt >= 10_000)) {
                                diagnostics.issue("live-empty", "实时取景连续 10 秒未收到有效图像帧")
                            }
                        }
                    }
                } else {
                    val jpeg = cam.readLiveViewJpeg()
                    if (jpeg != null) {
                        if (!liveRequested) return
                        frameReceived = true
                        val focused = cam.liveViewFocused()
                        val remoteHalf = halfPressRequested && halfPressCamera === cam
                        if (remoteHalf) {
                            _halfPressState.value = HalfPressState(true, focused, 0,
                                if (focused) "已合焦" else "半按对焦中…")
                        }
                        lastLiveFrameAt = start
                        liveEmptyRetries = 0
                        _liveFrames.value = LiveFrame(SonyLiveView.Frame(jpeg), focused)
                        _liveStatus.value = "实时取景"
                        liveFailures = 0
                    } else if (start - lastLiveFrameAt >= LIVE_WAIT_STATUS_MS) {
                        _liveStatus.value = "等待相机取景帧…"
                        if (start - lastLiveFrameAt >= 10_000) {
                            diagnostics.issue("live-empty", "实时取景连续 10 秒未收到有效图像帧")
                        }
                    }
                    if (start >= nextReadoutAt) {
                        val readout = cam.readExposure()
                        _exposureReadout.value = readout
                        diagnostics.record("Exposure expected iso/aperture/shutter; iso=${readout.iso} aperture=${readout.aperture} shutter=${readout.shutter} wb=${readout.whiteBalance}")
                        if (readout.iso == null || readout.aperture == null || readout.shutter == null) {
                            diagnostics.issue("exposure", "实时曝光参数读取不完整（ISO、光圈或快门缺失）")
                        }
                        nextReadoutAt = start + 1000
                    }
                }
            } catch (e: Exception) {
                liveEmptyRetries = 0
                liveFailures++
                _liveStatus.value = "取景暂不可用：${e.message}"
                log("取景失败 $liveFailures：${e.message}")
                if (liveFailures >= 3) {
                    diagnostics.issue("live-failed", "实时取景连续失败并停止")
                    liveRequested = false
                    halfPressRequested = false
                    runCatching { releaseHalfPressOnPtp() }
                    runCatching { cam.stopLiveView() }
                    _liveFrames.value = null
                    _liveStatus.value = "实时取景已停止"
                    return
                }
                cam.resyncOnce()
            } finally {
                usb?.readLimit = Int.MAX_VALUE
            }
            if (liveRequested) {
                val remainingNs = LIVE_VIEW_FRAME_PERIOD_NS - (SystemClock.elapsedRealtimeNanos() - startedNs)
                val delayMs = if (frameReceived) {
                    maxOf(1L, (remainingNs + 500_000L) / 1_000_000L)
                } else if (start - lastLiveFrameAt < LIVE_EMPTY_QUICK_RETRY_WINDOW_MS &&
                    liveEmptyRetries < LIVE_EMPTY_QUICK_RETRY_MAX) {
                    liveEmptyRetries++
                    LIVE_EMPTY_QUICK_RETRY_MS
                } else {
                    LIVE_VIEW_RETRY_DELAY_MS
                }
                ioHandler.postDelayed(this, delayMs)
            }
        }
    }

    private fun clearLiveFocus() {
        _liveFrames.value?.takeIf { it.image.focus.isNotEmpty() }?.let {
            _liveFrames.value = LiveFrame(it.image.copy(focus = emptyList()), focused = false)
        }
    }

    private fun pauseLiveForTransfer() {
        if (!liveRequested || livePausedForTransfer) return
        livePausedForTransfer = true
        ioHandler.removeCallbacks(liveTick)
        liveFailures = 0
        _liveStatus.value = "正在取图，请稍等…"
    }

    private fun resumeLiveAfterTransfer() {
        if (!livePausedForTransfer) return
        livePausedForTransfer = false
        if (!liveRequested) return
        lastLiveFrameAt = SystemClock.elapsedRealtime()
        liveEmptyRetries = 0
        lastLiveDeniedAt = 0L
        nextReadoutAt = 0L
        liveFailures = 0
        _liveStatus.value = "正在恢复实时取景…"
        ioHandler.removeCallbacks(liveTick)
        ioHandler.post(liveTick)
    }

    private fun pauseLiveForSessionSwitch() {
        if (!liveRequested) return
        ioHandler.removeCallbacks(liveTick)
        liveFailures = 0
        _liveStatus.value = "正在切换相机会话…"
    }

    private fun resumeLiveAfterSessionSwitch() {
        if (!liveRequested) return
        lastLiveFrameAt = SystemClock.elapsedRealtime()
        liveEmptyRetries = 0
        lastLiveDeniedAt = 0L
        nextReadoutAt = 0L
        liveFailures = 0
        _liveStatus.value = "正在恢复实时取景…"
        ioHandler.removeCallbacks(liveTick)
        ioHandler.post(liveTick)
    }

    private suspend fun settleAfterSessionSwitch() {
        delay(2500)
    }

    private fun isOnPtpThread(): Boolean = Looper.myLooper() === ioThread.looper

    fun setLiveViewEnabled(enabled: Boolean) {
        liveRequested = enabled && supportsLiveView
        if (enabled && !liveRequested && camera != null) {
            diagnostics.issue("live-unsupported", "当前相机未提供可用的实时取景接口")
        }
        if (!enabled) {
            halfPressRequested = false
            val cam = camera
            if (isOnPtpThread()) {
                runCatching { releaseHalfPressOnPtp() }
                if (cam != null) runCatching { cam.stopLiveView() }
            } else {
                requestHalfPress(false)
                if (cam != null) {
                    ioHandler.post {
                        if (!liveRequested && camera === cam) runCatching { cam.stopLiveView() }
                    }
                }
            }
        }
        ioHandler.removeCallbacks(liveTick)
        if (liveRequested) {
            liveFailures = 0
            lastLiveDeniedAt = 0L
            nextReadoutAt = 0
            lastLiveFrameAt = SystemClock.elapsedRealtime()
            liveEmptyRetries = 0
            livePausedForTransfer = false
            _liveStatus.value = "正在启动实时取景…"
            ioHandler.post(liveTick)
        } else {
            livePausedForTransfer = false
            liveEmptyRetries = 0
            lastLiveDeniedAt = 0L
            _liveFrames.value = null
            _liveStatus.value = "实时取景已暂停"
        }
    }

    fun requestHalfPress(pressed: Boolean) {
        if (pressed && (!liveRequested || !supportsLiveView)) return
        halfPressRequested = pressed
        ioHandler.post {
            if (sceneSettingsActive) return@post
            try {
                if (!pressed) {
                    releaseHalfPressOnPtp()
                } else if (halfPressRequested && liveRequested && halfPressCamera == null) {
                    if (captureSeriesActive) return@post
                    val cam = camera ?: error("相机未连接")
                    if (cam is SonyCamera) {
                        check(cam.fetchAllPropData()) { "相机状态刷新失败" }
                        check(cam.currentProp(0x500A) != 1L) { "当前是 MF，请先切换相机到 AF" }
                        halfPressCamera = cam
                        check(cam.setHalfPress(true)) { "相机未接受半按对焦" }
                    } else {
                        check(cam.supportsHalfPress()) { "当前相机不支持半按对焦" }
                        halfPressCamera = cam
                        check(cam.setHalfPress(true)) { "相机未接受半按对焦" }
                    }
                    _halfPressState.value = HalfPressState(pressed = true, message = "半按对焦中…")
                    nextReadoutAt = 0
                }
            } catch (e: Exception) {
                halfPressRequested = false
                runCatching { releaseHalfPressOnPtp() }
                _halfPressState.value = HalfPressState(message = "半按失败：${e.message}")
                log("半按失败：${e.message}")
            }
        }
    }

    private fun releaseHalfPressOnPtp() {
        _halfPressState.value = HalfPressState()
        val cam = halfPressCamera
        if (cam != null) {
            if (camera === cam) {
                check(cam.setHalfPress(false)) { "半按释放未确认，请检查机身" }
                ignoreReleasedFocusUntil = SystemClock.elapsedRealtime() + 150
                clearLiveFocus()
                log("半按快门已释放")
            }
            halfPressCamera = null
        }
    }

    private suspend fun <T> control(block: suspend (Camera) -> T): T {
        controlMutex.lock()
        try {
            return withContext(ptpDispatcher) {
                val cam = camera ?: error("相机未连接")
                block(cam)
            }
        } finally { controlMutex.unlock() }
    }

    private fun isMtpMode(cam: Camera): Boolean =
        cam.deviceInfo.vendorExtensionId == 0xFFFFFFFFL

    private fun mtpSessionError(cam: Camera): String? = when {
        !isMtpMode(cam) -> MTP_OPEN_PROMPT
        !cam.deviceInfo.supportsOperation(PtpConstants.MTP_GET_OBJECT_PROP_VALUE) ->
            "相机未提供 MTP 对象属性接口"
        else -> null
    }

    suspend fun listMtpFolders(): MtpFolderListResult {
        if (camera == null) return MtpFolderListResult(false, message = MTP_OPEN_PROMPT)
        return try {
            control { cam ->
                mtpSessionError(cam)?.let { return@control MtpFolderListResult(false, message = it) }
                val deviceName = cam.deviceInfo.model.ifBlank { "相机" }
                val client = MtpGalleryClient(cam.ptpSession, supportsPropValue = true)
                val folders = client.listFolders()
                log("MTP 目录：$deviceName ${folders.size} 个")
                MtpFolderListResult(
                    available = true,
                    folders = folders,
                    deviceName = deviceName,
                    message = if (folders.isEmpty()) "相机存储卡中没有可用目录" else "",
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = if (e.message?.contains("相机未连接") == true) MTP_OPEN_PROMPT else
                "读取相机目录失败：${e.message ?: "未知错误"}"
            log("MTP 目录失败：$message")
            MtpFolderListResult(false, message = message)
        }
    }

    suspend fun listMtpFolderPhotos(folderHandle: Long, fast: Boolean = false): MtpListResult {
        if (camera == null) return MtpListResult(false, message = MTP_OPEN_PROMPT)
        return try {
            control { cam ->
                mtpSessionError(cam)?.let { return@control MtpListResult(false, message = it) }
                val deviceName = cam.deviceInfo.model.ifBlank { "相机" }
                val client = MtpGalleryClient(cam.ptpSession, supportsPropValue = true)
                val photos = if (fast) client.listFolderPhotosFast(folderHandle) else client.listFolderPhotos(folderHandle)
                log("MTP 文件夹照片：$deviceName folder=0x${java.lang.Long.toHexString(folderHandle)} ${photos.size} 张")
                MtpListResult(
                    available = true,
                    photos = photos,
                    deviceName = deviceName,
                    message = if (photos.isEmpty()) "该目录中没有可用照片" else "",
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = if (e.message?.contains("相机未连接") == true) MTP_OPEN_PROMPT else
                "读取目录照片失败：${e.message ?: "未知错误"}"
            log("MTP 文件夹照片失败：$message")
            MtpListResult(false, message = message)
        }
    }

    suspend fun mtpPhotoDetail(handle: Long, name: String): MtpPhotoDetail {
        if (camera == null) return MtpPhotoDetail()
        return try {
            control { cam ->
                mtpSessionError(cam)?.let { return@control MtpPhotoDetail() }
                val client = MtpGalleryClient(cam.ptpSession)
                val photo = try {
                    client.readPhotoInfo(handle, name)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("MTP 信息失败 h=0x${java.lang.Long.toHexString(handle)}：${e.message}")
                    null
                }
                val thumbnail = try {
                    client.readThumbnail(handle)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log("MTP 缩略图失败 h=0x${java.lang.Long.toHexString(handle)}：${e.message}")
                    null
                }
                MtpPhotoDetail(photo, thumbnail)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("MTP 详情失败 h=0x${java.lang.Long.toHexString(handle)}：${e.message}")
            MtpPhotoDetail()
        }
    }

    suspend fun mtpDownloadPhoto(
        handle: Long,
        name: String,
        expectedSize: Long,
        directory: File,
    ): MtpDownloadResult {
        if (camera == null) return MtpDownloadResult(false, message = MTP_OPEN_PROMPT)
        return try {
            control { cam ->
                mtpSessionError(cam)?.let { return@control MtpDownloadResult(false, message = it) }
                val target = uniqueMtpTarget(directory, sanitizeMtpFileName(name, handle))
                val result = MtpGalleryClient(cam.ptpSession).downloadToFile(handle, expectedSize, target)
                if (result.ok) {
                    log("MTP 下载成功：${target.length()}B")
                } else {
                    log("MTP 下载失败")
                }
                result
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val message = if (e.message?.contains("相机未连接") == true) MTP_OPEN_PROMPT else
                "下载失败：${e.message ?: "未知错误"}"
            log("MTP 下载异常：${e.javaClass.simpleName}")
            MtpDownloadResult(false, message = message)
        }
    }

    suspend fun applyScene(settings: SceneSettings): SceneApplyResult = try {
        control { connected ->
            val cam = connected as? SonyCamera
                ?: return@control SceneApplyResult(false, "场景拍摄仅支持 Sony 相机")
            sceneSettingsActive = true
            try {
                if (!cam.isSonyPrivateMode) return@control SceneApplyResult(false, "场景拍摄需要 Sony USB 电脑遥控模式")
                scenePreconditionFailure()?.let { return@control SceneApplyResult(false, it) }
                if (cam.needsStandardSession) {
                    pauseLiveForSessionSwitch()
                    val switched = try { cam.ensureCaptureCapabilities() } finally {
                        resumeLiveAfterSessionSwitch()
                    }
                    if (!switched) {
                        return@control SceneApplyResult(false, "请先等待照片传输完成，再切换场景")
                    }
                    settleAfterSessionSwitch()
                }
                if (!cam.fetchAllPropData()) return@control SceneApplyResult(false, "相机参数读取失败")
                if (cam.currentProp(0x500E) != 1L) {
                    return@control SceneApplyResult(false, "请先把相机曝光模式切到 M（手动）后再应用场景")
                }

                val apertureTarget = (settings.aperture * 100).roundToLong()
                if (apertureTarget !in 100L..6400L) {
                    return@control SceneApplyResult(false, "场景光圈值无效")
                }

                val unsupported = mutableListOf<String>()
                val shutterProp = cam.property(0xD229)
                val shutterTarget = shutterProp?.values?.let { values ->
                    runCatching { closestShutter(values, settings.shutterSeconds) }.getOrNull()
                }
                if (shutterProp == null || shutterTarget == null ||
                    (!sceneSettingMatches(cam, 0xD229, shutterTarget) &&
                        (!shutterProp.writable || !shutterProp.accepts(shutterTarget)))) {
                    unsupported += "快门"
                }
                val isoTarget = settings.iso.toLong()
                val isoProp = cam.property(0xD226)
                if (isoProp == null ||
                    (!sceneSettingMatches(cam, 0xD226, isoTarget) &&
                        (!isoProp.writable || !isoProp.accepts(isoTarget)))) {
                    unsupported += "ISO"
                }
                val wbProp = cam.property(0x5005)
                if (wbProp == null ||
                    (!sceneSettingMatches(cam, 0x5005, settings.whiteBalance) &&
                        (!wbProp.writable || !wbProp.accepts(settings.whiteBalance)))) {
                    unsupported += "白平衡"
                }
                val styleProp = cam.property(0xD240)
                if (styleProp == null ||
                    (!sceneSettingMatches(cam, 0xD240, settings.creativeStyle) &&
                        (!styleProp.writable || !styleProp.accepts(settings.creativeStyle)))) {
                    unsupported += "创意风格"
                }
                if (unsupported.isNotEmpty()) {
                    return@control SceneApplyResult(
                        false,
                        "当前相机不支持或未提供这些场景参数：${unsupported.joinToString("、")}",
                    )
                }

                val baseline = cam.sceneBaseline ?: snapshotScene(cam)
                if (baseline.aperture == null && baseline.shutter == null && baseline.iso == null &&
                    baseline.whiteBalance == null && baseline.creativeStyle == null) {
                    return@control SceneApplyResult(false, "相机没有返回可保存的场景参数")
                }
                if (cam.sceneBaseline == null) cam.sceneBaseline = baseline

                val failures = mutableListOf<String>()
                if (!applyAbsoluteSetting(cam, 0x5005, settings.whiteBalance)) failures += "白平衡"
                if (!applyAbsoluteSetting(cam, 0xD240, settings.creativeStyle)) failures += "创意风格"
                if (!applyAbsoluteSetting(cam, 0xD229, requireNotNull(shutterTarget))) failures += "快门"
                if (!applyAbsoluteSetting(cam, 0xD226, isoTarget)) failures += "ISO"
                val apertureWarning = applySceneAperture(cam, apertureTarget)
                cam.fetchAllPropData()

                if (failures.isNotEmpty()) {
                    val rollbackFailures = restoreSceneSettings(cam, baseline)
                    cam.fetchAllPropData()
                    val readout = cam.exposureReadout().also { _exposureReadout.value = it }
                    val reason = "相机未接受${failures.joinToString("、")}设置"
                    val tail = if (rollbackFailures.isEmpty()) "，已还原原参数"
                    else "，部分原参数未能还原（${rollbackFailures.joinToString("；")}）"
                    return@control SceneApplyResult(false, reason + tail, readout)
                }

                val readout = cam.exposureReadout().also { _exposureReadout.value = it }
                val summary = sceneReadoutSummary(readout)
                val message = if (apertureWarning == null) summary else "$summary；$apertureWarning"
                SceneApplyResult(true, message, readout, complete = apertureWarning == null)
            } finally {
                sceneSettingsActive = false
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        SceneApplyResult(false, "应用场景失败，部分参数可能已更改，请核对机身设置：${e.message ?: "未知错误"}")
    }

    suspend fun restoreScene(): SceneApplyResult = try {
        control { connected ->
            val cam = connected as? SonyCamera
                ?: return@control SceneApplyResult(false, "场景拍摄仅支持 Sony 相机")
            sceneSettingsActive = true
            try {
                if (!cam.isSonyPrivateMode) return@control SceneApplyResult(false, "场景拍摄需要 Sony USB 电脑遥控模式")
                scenePreconditionFailure()?.let { return@control SceneApplyResult(false, it) }
                if (cam.needsStandardSession) {
                    pauseLiveForSessionSwitch()
                    val switched = try { cam.ensureCaptureCapabilities() } finally {
                        resumeLiveAfterSessionSwitch()
                    }
                    if (!switched) {
                        return@control SceneApplyResult(false, "请先等待照片传输完成，再切换场景")
                    }
                    settleAfterSessionSwitch()
                }
                if (!cam.fetchAllPropData()) return@control SceneApplyResult(false, "相机参数读取失败")
                if (cam.currentProp(0x500E) != 1L) {
                    return@control SceneApplyResult(false, "请先把相机曝光模式切到 M（手动）后再恢复标准")
                }
                val baseline = cam.sceneBaseline
                    ?: return@control SceneApplyResult(
                        true,
                        "",
                        cam.exposureReadout().also { _exposureReadout.value = it },
                    )
                val failures = restoreSceneSettings(cam, baseline)
                cam.fetchAllPropData()
                val readout = cam.exposureReadout().also { _exposureReadout.value = it }
                if (failures.isEmpty()) {
                    cam.sceneBaseline = null
                    SceneApplyResult(true, "已还原应用场景前的相机参数", readout)
                } else {
                    SceneApplyResult(false, "部分参数未还原：${failures.joinToString("；")}", readout)
                }
            } finally {
                sceneSettingsActive = false
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        SceneApplyResult(false, "恢复标准失败：${e.message ?: "未知错误"}")
    }

    private fun scenePreconditionFailure(): String? = when {
        captureSeriesActive -> "功能拍摄中不能切换场景"
        halfPressCamera != null -> "请先松开半按对焦"
        else -> null
    }

    private fun snapshotScene(cam: SonyCamera): SceneBaseline = SceneBaseline(
        aperture = cam.currentProp(0x5007)?.takeIf { it in 100L..6400L },
        shutter = cam.currentProp(0xD229)?.takeIf {
            cam.property(0xD229)?.accepts(it) == true && shutterSeconds(it) != null
        },
        iso = cam.currentProp(0xD226)?.takeIf { cam.property(0xD226)?.accepts(it) == true },
        whiteBalance = cam.currentProp(0x5005)?.takeIf { cam.property(0x5005)?.accepts(it) == true },
        creativeStyle = cam.currentProp(0xD240)?.takeIf { cam.property(0xD240)?.accepts(it) == true },
    )

    private suspend fun applyAbsoluteSetting(
        cam: SonyCamera,
        code: Int,
        value: Long,
        forceWrite: Boolean = false,
    ): Boolean {
        if (!forceWrite && cam.fetchAllPropData() && sceneSettingMatches(cam, code, value)) return true
        if (!cam.writeSetting(code, value)) return false
        repeat(2) { attempt ->
            repeat(12) {
                delay(80)
                if (cam.fetchAllPropData() && sceneSettingMatches(cam, code, value)) return true
            }
            if (attempt == 0) cam.writeSetting(code, value)
        }
        return false
    }

    private suspend fun applySceneAperture(cam: SonyCamera, target: Long, maxSteps: Int = 24): String? {
        cam.fetchAllPropData()
        var current: Long = cam.currentProp(0x5007)
            ?: return "光圈未调整（相机未返回当前光圈）"
        if (current == target) return null
        if (!cam.supportsApertureStep()) return "光圈未调整（当前机型不支持自动步进光圈）"

        var steps = 0
        while (current != target && steps < maxSteps) {
            val before = current
            val increase = target > before
            if (!cam.stepAperture(increase)) break
            steps++
            val next = awaitApertureChange(cam, before) ?: break
            val crossed = (before < target && next > target) || (before > target && next < target)
            if (crossed) {
                if (abs(before - target) <= abs(next - target)) {
                    if (cam.stepAperture(!increase)) awaitApertureChange(cam, next)?.let { current = it }
                } else {
                    current = next
                }
                break
            }
            current = next
        }
        return if (current == target) null else {
            "光圈停在 ${formatApertureValue(current)}（目标 ${formatApertureValue(target)}，可能受镜头限制）"
        }
    }

    private suspend fun awaitApertureChange(cam: SonyCamera, previous: Long): Long? {
        repeat(8) {
            delay(80)
            if (cam.fetchAllPropData()) {
                val value = cam.currentProp(0x5007)
                if (value != null && value != previous && value in 100L..6400L) return value
            }
        }
        return null
    }

    private suspend fun restoreSceneSettings(cam: SonyCamera, baseline: SceneBaseline): List<String> {
        val failures = mutableListOf<String>()
        baseline.whiteBalance?.let {
            if (!applyAbsoluteSetting(cam, 0x5005, it, forceWrite = true)) failures += "白平衡"
        }
        baseline.creativeStyle?.let {
            if (!applyAbsoluteSetting(cam, 0xD240, it, forceWrite = true)) failures += "创意风格"
        }
        baseline.shutter?.let {
            if (!applyAbsoluteSetting(cam, 0xD229, it, forceWrite = true)) failures += "快门"
        }
        baseline.iso?.let {
            if (!applyAbsoluteSetting(cam, 0xD226, it, forceWrite = true)) failures += "ISO"
        }
        baseline.aperture?.let { target ->
            applySceneAperture(cam, target, maxSteps = 40)?.let { failures += it }
        }
        return failures
    }

    suspend fun setFocusPointMode(enabled: Boolean): TouchFocusResult {
        if (!supportsLiveView) return TouchFocusResult(false, "当前相机不支持对焦区域控制")
        return try {
            control { cam ->
                if (halfPressCamera != null) return@control TouchFocusResult(false, "请先松开半按对焦")
                val sony = cam as? SonyCamera ?: return@control TouchFocusResult(false, "当前相机不支持对焦区域控制")
                val switching = enabled && sony.needsFocusPointSessionUpgrade
                if (switching) pauseLiveForSessionSwitch()
                val result = try {
                    sony.setFocusPointMode(enabled)
                } finally {
                    if (switching) resumeLiveAfterSessionSwitch()
                }
                _exposureReadout.value = sony.exposureReadout()
                TouchFocusResult(result.ok, result.message)
            }
        } catch (e: Exception) {
            TouchFocusResult(false, "切换对焦区域失败：${e.message ?: "相机未连接"}")
        }
    }

    suspend fun touchFocus(normalizedX: Float, normalizedY: Float): TouchFocusResult {
        if (!supportsLiveView) return TouchFocusResult(false, "当前相机不支持实时取景控制")
        val x = (normalizedX.coerceIn(0f, 1f) * 640f).toInt().coerceIn(0, 639)
        val y = (normalizedY.coerceIn(0f, 1f) * 480f).toInt().coerceIn(0, 479)
        return try {
            control { cam ->
                if (!liveRequested) return@control TouchFocusResult(false, "实时取景未开启")
                if (captureSeriesActive) return@control TouchFocusResult(false, "功能拍摄中不能移动对焦")
                if (halfPressCamera != null) return@control TouchFocusResult(false, "请先松开半按对焦")
                val sony = cam as? SonyCamera ?: return@control TouchFocusResult(false, "当前相机不支持点击对焦")
                if (!sony.isSonyPrivateMode) {
                    return@control TouchFocusResult(false, "点击对焦需要 Sony USB 电脑遥控模式")
                }
                sony.touchFocus(x, y).let { TouchFocusResult(it.ok, it.message) }
            }
        } catch (e: Exception) {
            TouchFocusResult(false, "点击对焦失败：${e.message ?: "相机未连接"}")
        }
    }

    suspend fun captureOnce(doAf: Boolean = true): Boolean = control { cam ->
        if (cam is SonyCamera && !cam.captureSessionReady) {
            pauseLiveForSessionSwitch()
            halfPressRequested = false
            releaseHalfPressOnPtp()
            try {
                if (!cam.ensureCaptureCapabilities()) return@control false
            } finally {
                resumeLiveAfterSessionSwitch()
            }
            settleAfterSessionSwitch()
        }
        diagnostics.record("Expect capture trigger response and subsequent object event")
        val before = _newPhotos.value.size
        cam.capture(doAf).also { ok ->
            if (!ok) diagnostics.issue("capture", "相机拍摄命令未成功")
            else {
                ioHandler.postDelayed({
                    if (camera === cam && _newPhotos.value.size <= before) {
                        diagnostics.issue("capture-transfer", "拍摄命令成功，但 30 秒内未收到新照片")
                    }
                }, 30_000)
            }
        }
    }

    suspend fun captureSeries(
        count: Int?,
        intervalMs: Long,
        program: CaptureProgram,
        directory: File,
        previewBetweenFrames: Boolean,
        beforeFrame: suspend (Int) -> Unit,
        confirmManualFocus: suspend (Boolean) -> Unit,
        onFrame: suspend (Int) -> Unit,
        finishRequested: Deferred<Unit>? = null,
    ) = control { connected ->
        val cam = connected as? SonyCamera
        check(cam != null && cam.isSonyPrivateMode) { "功能拍摄需要 Sony USB PC Remote 模式" }
        halfPressRequested = false
        releaseHalfPressOnPtp()
        val switching = !cam.captureSessionReady
        if (switching) pauseLiveForSessionSwitch()
        try {
            check(cam.ensureCaptureCapabilities()) { "无法恢复 Sony 拍摄会话" }
        } finally {
            if (switching) resumeLiveAfterSessionSwitch()
        }
        if (switching) settleAfterSessionSwitch()
        val usb = transport
        val oldReadLimit = usb?.readLimit
        captureSeriesActive = true
        captureSeriesPreview = previewBetweenFrames
        try {
            SonyCaptureSeries(
                cam,
                checkConnection = { check(camera === cam) { "相机已断开或重新连接，序列已停止" } },
                setTransferring = { transferring ->
                    captureSeriesTransferring = transferring
                    if (transferring) {
                        if (liveRequested) {
                            _liveStatus.value = "正在取图，请稍等…"
                        }
                    } else if (liveRequested) {
                        lastLiveFrameAt = SystemClock.elapsedRealtime()
                        liveEmptyRetries = 0
                        nextReadoutAt = 0L
                        liveFailures = 0
                        _liveStatus.value = "正在恢复实时取景…"
                    }
                    if (!transferring && usb != null && oldReadLimit != null) usb.readLimit = oldReadLimit
                    if (transferring && usb != null) usb.readLimit = 16 * 1024
                },
            ).run(count, intervalMs, program, directory, beforeFrame, confirmManualFocus = { near ->
                captureSeriesPreview = true
                try {
                    confirmManualFocus(near)
                } finally {
                    captureSeriesPreview = previewBetweenFrames
                }
            }, onFrame = onFrame, finishRequested = finishRequested)
        } finally {
            captureSeriesActive = false
            captureSeriesTransferring = false
            captureSeriesPreview = false
        }
    }

    private fun startEventPump(t: UsbTransport) {
        stopEventPump()
        val generation = ++eventGeneration
        eventPumpRunning = true
        eventPumpThread = Thread({
            while (eventPumpRunning && eventGeneration == generation) {
                val started = SystemClock.elapsedRealtime()
                val raw = try {
                    t.readInterrupt(1024, 500)
                } catch (e: Exception) {
                    if (eventPumpRunning && eventGeneration == generation) {
                        PtpLog.event(TAG, "事件读取异常: ${e.message}")
                    }
                    null
                }
                if (!eventPumpRunning || eventGeneration != generation) break
                if (raw != null) {
                    handleSonyEvent(raw, generation)
                } else if (SystemClock.elapsedRealtime() - started < 50) {
                    Thread.sleep(100)
                }
            }
        }, "ptp-events").apply {
            isDaemon = true
            start()
        }
    }

    private fun stopEventPump() {
        eventGeneration++
        eventPumpRunning = false
        eventPumpThread = null
        propertyRefreshPending.set(false)
        imageEventUntil = 0L
        imageEventPollRunnable?.let { ioHandler.removeCallbacks(it) }
        imageEventPollRunnable = null
    }

    private fun handleSonyEvent(raw: ByteArray, generation: Int) {
        val event = try { decodeEventContainer(raw) } catch (e: Exception) { null } ?: return
        if (generation != eventGeneration || !eventPumpRunning) return
        diagnostics.record("event=0x%04X txn=%d params=[%s]".format(event.code, event.txn, event.params.joinToString { "0x%X".format(it) }))
        PtpLog.event(TAG, "USB事件 0x%04X params=%s".format(
            event.code, event.params.joinToString { "%X".format(it) }))
        when (event.code) {
            EVENT_PROPERTY_CHANGED -> propertyRefreshPending.set(true)
            EVENT_CAPTURE_NOTIFY -> {
                propertyRefreshPending.set(true)
                if (baselineCompleted) scheduleEventImagePoll(generation)
            }
            EVENT_OBJECT_CONSUMED -> {
                propertyRefreshPending.set(true)
                if (event.params.firstOrNull() == PtpConstants.SONY_BUF_HANDLE_BEGIN) {
                    imageEventUntil = 0L
                }
            }
            PtpConstants.EV_OBJECT_ADDED,
            PtpConstants.EVENT_CANON_OBJECT_ADDED_EX,
            PtpConstants.EVENT_CANON_OBJECT_ADDED_EX64,
            PtpConstants.EVENT_CANON_OBJECT_ADDED_EX64_LFN,
            PtpConstants.EVENT_FUJI_OBJECT_ADDED,
            PtpConstants.EVENT_PANASONIC_OBJECT_ADDED,
            PtpConstants.EVENT_PANASONIC_OBJECT_ADDED_SDRAM -> {
                if (baselineCompleted) scheduleEventImagePoll(generation)
            }
        }
    }

    private fun scheduleEventImagePoll(generation: Int) {
        imageEventUntil = maxOf(imageEventUntil, SystemClock.elapsedRealtime() + EVENT_IMAGE_POLL_WINDOW_MS)
        ioHandler.post {
            if (generation != eventGeneration || !eventPumpRunning) return@post
            if (imageEventPollRunnable != null) return@post
            val tick = object : Runnable {
                override fun run() {
                    if (imageEventPollRunnable !== this) return
                    if (generation != eventGeneration || manuallyDisconnected || camera == null ||
                        SystemClock.elapsedRealtime() > imageEventUntil) {
                        imageEventPollRunnable = null
                        return
                    }
                    val cam = camera
                    if (cam != null && !captureSeriesActive) {
                        runCatching { fetchNewImages(cam) }
                            .onFailure { log("事件触发取图失败: ${it.message}") }
                    }
                    if (imageEventPollRunnable === this && generation == eventGeneration &&
                        SystemClock.elapsedRealtime() < imageEventUntil) {
                        ioHandler.postDelayed(this, EVENT_IMAGE_POLL_INTERVAL_MS)
                    } else if (imageEventPollRunnable === this) {
                        imageEventPollRunnable = null
                    }
                }
            }
            imageEventPollRunnable = tick
            ioHandler.post(tick)
        }
    }

    suspend fun disconnect() {
        manuallyDisconnected = true
        retryJob?.cancel()
        retryJob = null
        connectionJob?.cancel()
        withContext(ptpDispatcher + kotlinx.coroutines.NonCancellable) {
            halfPressRequested = false
            val release = runCatching { releaseHalfPressOnPtp() }
            halfPressCamera = null
            val confirmed = closeAll()
            currentDevice = null
            cameraObjectsCache = emptyList()
            _exposureReadout.value = ExposureReadout()
            _state.value = CameraState.Idle
            release.getOrThrow()
            check(confirmed && !sessionCloseUnconfirmed) { "相机未确认CloseSession；传输已释放，但请勿直接带会话更新" }
            log("PTP会话已确认关闭，可更新应用或拔线")
        }
    }

    private fun recoverSession(failedCamera: Camera) {
        ioHandler.post {
            if (manuallyDisconnected || camera !== failedCamera) return@post
            val device = currentDevice ?: return@post
            val scene = (failedCamera as? SonyCamera)?.sceneBaseline
            _state.value = CameraState.Connecting
            if (connectAndWatch(device)) {
                (camera as? SonyCamera)?.sceneBaseline = scene
                log("会话已恢复")
            }
        }
    }

    private fun onDetached() {
        manuallyDisconnected = true
        connectionJob?.cancel()
        _exposureReadout.value = ExposureReadout()
        setLiveViewEnabled(false)
        resetFailure()
        watchJob?.cancel()
        watchJob = null
        _state.value = CameraState.Idle
        ioHandler.post {
            closeAll()
            sessionCloseUnconfirmed = false
            currentDevice = null
            seenKeys.clear()
            baselineKeys.clear()
            cameraObjectsCache = emptyList()
            baselineCompleted = true
            baselineLatch.countDown()
        }
        log("相机已断开")
    }

    private fun closeAll(): Boolean {
        stopEventPump()
        setLiveViewEnabled(false)
        livePausedForTransfer = false
        watchJob?.cancel()
        watchJob = null
        val closingCamera = camera
        val confirmed = runCatching { closingCamera?.closeSessionConfirmed() ?: true }.getOrDefault(false)
        if (closingCamera != null) sessionCloseUnconfirmed = !confirmed
        runCatching { transport?.close() }
        camera = null; transport = null
        diagnostics.end()
        return confirmed
    }

    fun shutdown() {
        onDetached()
        unregister()
        ioThread.quitSafely()
    }

}

internal fun cameraTarget(directory: File, name: String, handle: Long): File {
    val safe = sanitizeMtpFileName(name, handle)
    val target = uniqueMtpTarget(directory, safe)
    require(target.canonicalFile.parentFile == directory.canonicalFile)
    return target
}
