package com.photobridge.app.prototype.data

import android.content.Context
import android.hardware.usb.UsbDevice
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.photobridge.ptp.CameraState
import com.photobridge.ptp.CaptureProgram
import com.photobridge.ptp.ExposureReadout
import com.photobridge.ptp.MtpDownloadResult
import com.photobridge.ptp.MtpFolderListResult
import com.photobridge.ptp.MtpListResult
import com.photobridge.ptp.MtpPhoto
import com.photobridge.ptp.MtpPhotoDetail
import com.photobridge.ptp.PtpEngine
import com.photobridge.ptp.PtpDiagnosticReport
import com.photobridge.app.diagnostics.Diagnostics
import com.photobridge.app.diagnostics.DiagnosticContact
import com.photobridge.app.diagnostics.CloudLogUpload
import com.photobridge.ptp.SceneApplyResult
import com.photobridge.ptp.SceneSettings
import com.photobridge.ptp.SonyLiveView
import com.photobridge.core.model.CubeLut
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.roundToLong

private const val LIVE_HISTOGRAM_INTERVAL_MS = 200L
private const val LIVE_MONITOR_INTERVAL_MS = 200L

internal data class SeriesPostCapture(val message: String, val ok: Boolean = true)

class CameraController(
    context: Context,
    private val scope: CoroutineScope,
    private val onState: (CameraState) -> Unit,
    private val onNotice: (String, Boolean) -> Unit,
    private val onPhotos: (List<File>) -> Unit,
) {
    data class LiveFrame(val bitmap: Bitmap, val focus: List<SonyLiveView.FocusRect>, val focused: Boolean)

    private val appContext = context.applicationContext
    data class DiagnosticPrompt(val report: PtpDiagnosticReport, val file: File?)
    var diagnosticPrompt by mutableStateOf<DiagnosticPrompt?>(null)
        private set
    var diagnosticSending by mutableStateOf(false)
        private set

    fun resolveDiagnostic(upload: Boolean, contact: DiagnosticContact = DiagnosticContact()) {
        val prompt = diagnosticPrompt ?: return
        if (diagnosticSending) return
        if (!upload) {
            val latest = engine.latestDiagnosticReport(prompt.report)
            if (latest.text != prompt.report.text || prompt.file == null) {
                scope.launch(Dispatchers.IO) { runCatching { Diagnostics.savePtpReport(latest.text, prompt.file) } }
            }
            diagnosticPrompt = null
            engine.dismissDiagnosticReport(prompt.report)
            return
        }
        diagnosticSending = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val latest = engine.latestDiagnosticReport(prompt.report)
                    val file = if (latest.text == prompt.report.text) {
                        prompt.file ?: Diagnostics.savePtpReport(latest.text)
                    } else {
                        Diagnostics.savePtpReport(latest.text, prompt.file)
                    }
                    val queued = Diagnostics.consentPtpUpload(file, contact)
                    CloudLogUpload.uploadPending(appContext, only = queued).also {
                        if (!it) CloudLogUpload.schedule(appContext)
                    }
                }
                onNotice(when (result) {
                    true -> "PTP 诊断日志上传成功"
                    false -> "上传暂未成功，已保留待重试"
                }, result == true)
                diagnosticPrompt = null
                engine.dismissDiagnosticReport(prompt.report)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                onNotice("诊断日志处理失败，请重试", false)
            } finally {
                diagnosticSending = false
            }
        }
    }

    private val stagingDir = File(context.applicationContext.filesDir, "camera")
    private val mtpStagingDir = File(context.applicationContext.filesDir, "camera/mtp")
    private val engine = PtpEngine.get(
        context.applicationContext,
        PtpEngine.Config(stagingDir),
    )

    var connection by mutableStateOf<CameraState>(CameraState.Idle)
        private set
    var exposure by mutableStateOf(ExposureReadout())
        private set
    var liveFrame by mutableStateOf<LiveFrame?>(null)
        private set
    var liveHistogram by mutableStateOf<LiveHistogram?>(null)
        private set
    var liveMonitorOutput by mutableStateOf<LiveMonitorOutput?>(null)
        private set
    var liveLookPreview by mutableStateOf<Bitmap?>(null)
        private set
    var liveStatus by mutableStateOf("实时取景未开启")
        private set
    internal var doubleExposureGhost by mutableStateOf<Bitmap?>(null)
        private set
    var halfPressHeld by mutableStateOf(false)
        private set
    var halfPressState by mutableStateOf(PtpEngine.HalfPressState())
        private set
    var capturing by mutableStateOf(false)
        private set
    var applyingScene by mutableStateOf(false)
        private set
    val canHalfPress: Boolean
        get() = connection is CameraState.Connected && !capturing && !applyingScene && engine.supportsLiveView
    internal var seriesStatus by mutableStateOf<String?>(null)
        private set
    internal var seriesResult by mutableStateOf<String?>(null)
        private set
    internal var waitingForNextFrame by mutableStateOf(false)
        private set

    private var doubleExposureActive by mutableStateOf(false)
    private var doubleExposureFirst: File? = null
    private var doubleExposureOnComplete: (suspend (File, File) -> Unit)? = null
    private var doubleExposureGeneration = 0

    internal val canCancelSeries: Boolean
        get() = seriesJob != null || doubleExposureActive

    internal var unlimitedSeries by mutableStateOf(false)
        private set
    internal var finishingSeries by mutableStateOf(false)
        private set

    private data class DecodedLiveFrame(
        val bitmap: Bitmap?,
        val histogram: LiveHistogram?,
        val monitor: LiveMonitorOutput?,
        val look: Bitmap?,
    )

    private var finishSignal: CompletableDeferred<Unit>? = null
    private var started = false
    private var engineExposure = ExposureReadout()
    private var latestPhotoFocalLengthMm: Int? = null
    private var knownPhotoCount = 0
    private var lastHistogramAt = 0L
    private var lastMonitorAt = 0L
    private val monitorAnalyzer = LiveMonitorAnalyzer()
    @Volatile private var liveMonitorSettings = LiveMonitorSettings()
    @Volatile private var liveLookRevision = 0L
    @Volatile private var liveLookRenderer: LiveLookRenderer? = CpuLiveLookRenderer()
    @Volatile private var liveLookLut: CubeLut? = null
    @Volatile private var liveLookAmount = 0.75f
    private var seriesJob: Job? = null
    private var composingSeries = false
    private var advance: Channel<Unit>? = null

    fun start() {
        if (started) return
        started = true
        scope.launch {
            engine.diagnosticCameraInfo.collect { identity ->
                withContext(Dispatchers.IO) { Diagnostics.updateCameraInfo(identity) }
            }
        }
        scope.launch {
            engine.diagnosticReport.collect { report ->
                if (report != null) {
                    val file = withContext(Dispatchers.IO) {
                        runCatching { Diagnostics.savePtpReport(report.text) }.getOrNull()
                    }
                    diagnosticPrompt = DiagnosticPrompt(report, file)
                }
            }
        }
        engine.register()
        scope.launch {
            engine.state.collect {
                connection = it
                onState(it)
            }
        }
        scope.launch { engine.exposureReadout.collect { publishExposure(it) } }
        scope.launch { engine.liveStatus.collect { liveStatus = it } }
        scope.launch { engine.halfPressState.collect { halfPressState = it } }
        scope.launch {
            engine.liveFrames.collect { frame ->
                if (frame == null) {
                    liveFrame = null
                    liveHistogram = null
                    liveMonitorOutput = null
                    liveLookPreview = null
                    lastHistogramAt = 0L
                    lastMonitorAt = 0L
                    return@collect
                }
                val bytes = frame.image.jpeg
                val wasHeld = halfPressHeld
                val now = SystemClock.elapsedRealtime()
                val sampleHistogram = now - lastHistogramAt >= LIVE_HISTOGRAM_INTERVAL_MS
                val monitorSettings = liveMonitorSettings
                val sampleMonitor = monitorSettings.mode != null && now - lastMonitorAt >= LIVE_MONITOR_INTERVAL_MS
                val lookRevision = liveLookRevision
                val lookLut = liveLookLut
                val lookAmount = liveLookAmount
                val lookRenderer = liveLookRenderer
                val decodedFrame = withContext(Dispatchers.Default) {
                    val decoded = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
                    val hist = if (decoded != null && sampleHistogram) {
                        runCatching { computeLiveHistogram(decoded) }.getOrNull()
                    } else {
                        null
                    }
                    val mon = if (decoded != null && sampleMonitor) {
                        runCatching { monitorAnalyzer.analyze(decoded, monitorSettings) }.getOrNull()
                    } else {
                        null
                    }
                    val look = if (decoded != null && lookLut != null && lookRenderer != null && lookRevision == liveLookRevision) {
                        runCatching { lookRenderer.render(decoded, lookLut, lookAmount) }.getOrNull()
                    } else {
                        null
                    }
                    DecodedLiveFrame(decoded, hist, mon, look)
                }
                val bitmap = decodedFrame.bitmap
                if (bitmap != null) {
                    val released = wasHeld && !halfPressHeld
                    liveFrame = LiveFrame(bitmap, if (released) emptyList() else frame.image.focus, !released && frame.focused)
                    if (liveLookRevision == lookRevision) {
                        liveLookPreview = if (liveLookLut != null) decodedFrame.look else null
                    }
                    decodedFrame.histogram?.let {
                        lastHistogramAt = now
                        liveHistogram = it
                    }
                    if (sampleMonitor) {
                        lastMonitorAt = now
                        if (liveMonitorSettings == monitorSettings) {
                            liveMonitorOutput = decodedFrame.monitor
                        }
                    }
                }
            }
        }
        scope.launch {
            engine.newPhotos.collect { photos ->
                if (photos.size <= knownPhotoCount) return@collect
                val fresh = photos.drop(knownPhotoCount).filter { it.isFile }
                knownPhotoCount = photos.size
                if (doubleExposureActive) {
                    val leftovers = consumeDoubleExposure(fresh)
                    if (leftovers.isNotEmpty()) onPhotos(leftovers)
                    return@collect
                }
                val staged = withContext(Dispatchers.IO) {
                    stagingDir.listFiles()
                        ?.filter { it.isFile }
                        ?.sortedBy { it.lastModified() }
                        ?: emptyList()
                }
                if (staged.isNotEmpty()) onPhotos(staged)
            }
        }
    }

    internal fun startDoubleExposure(onComplete: suspend (File, File) -> Unit): Boolean {
        if (capturing || applyingScene || seriesJob != null || doubleExposureActive) return false
        doubleExposureGeneration++
        doubleExposureActive = true
        doubleExposureFirst = null
        doubleExposureOnComplete = onComplete
        doubleExposureGhost = null
        seriesStatus = doubleExposureAwaitPrompt(0, hasGhost = false)
        seriesResult = null
        return true
    }

    private suspend fun consumeDoubleExposure(files: List<File>): List<File> {
        if (!doubleExposureActive) return files
        var index = 0
        while (index < files.size) {
            val file = files[index]
            if (!doubleExposureActive) return files.drop(index)
            val first = doubleExposureFirst
            if (first == null) {
                val generation = doubleExposureGeneration
                doubleExposureFirst = file
                doubleExposureGhost = null
                seriesStatus = doubleExposureAwaitPrompt(1, hasGhost = false)
                val liveAspect = liveFrame?.bitmap
                    ?.takeIf { it.width > 0 && it.height > 0 }
                    ?.let { it.width.toFloat() / it.height }
                val ghost = withContext(Dispatchers.Default) {
                    runCatching { decodeDoubleExposurePreview(file) }.getOrNull()?.let { bitmap ->
                        if (liveAspect != null) orientExposurePreview(bitmap, liveAspect) else bitmap
                    }
                }
                if (!doubleExposureActive || generation != doubleExposureGeneration) {
                    ghost?.recycle()
                    return emptyList()
                }
                doubleExposureGhost = ghost
                seriesStatus = doubleExposureAwaitPrompt(1, ghost != null)
                index++
            } else {
                val callback = doubleExposureOnComplete
                doubleExposureActive = false
                doubleExposureFirst = null
                doubleExposureOnComplete = null
                doubleExposureGeneration++
                val generation = doubleExposureGeneration
                doubleExposureGhost = null
                seriesStatus = "已收到第 2 张，正在合成并保存…"
                try {
                    if (callback != null) callback(first, file)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w("DoubleExposure", "completion failed", e)
                    onNotice("双重曝光处理失败：${e.message ?: "未知错误"}", false)
                } finally {
                    if (generation == doubleExposureGeneration) seriesStatus = null
                }
                return files.drop(index + 1)
            }
        }
        return emptyList()
    }

    private fun cancelDoubleExposure() {
        val first = doubleExposureFirst
        doubleExposureActive = false
        doubleExposureFirst = null
        doubleExposureOnComplete = null
        doubleExposureGeneration++
        doubleExposureGhost = null
        seriesStatus = null
        seriesResult = null
        if (first != null && first.isFile) {
            onPhotos(listOf(first))
        } else {
            onNotice("已取消双重曝光", false)
        }
    }

    fun connect(device: UsbDevice? = null) {
        engine.register()
        if (device != null) engine.connectFromAttachIntent(device) else engine.reconnectIfAttached()
    }

    fun setLiveMonitor(settings: LiveMonitorSettings) {
        val clean = settings.sanitized()
        val previous = liveMonitorSettings
        liveMonitorSettings = clean
        if (clean.mode != previous.mode) {
            liveMonitorOutput = null
            lastMonitorAt = 0L
        }
    }

    fun setLiveLookRenderer(renderer: LiveLookRenderer?) {
        val previous = liveLookRenderer
        if (previous === renderer) return
        liveLookRevision++
        liveLookRenderer = renderer
        liveLookPreview = null
        if (previous != null && renderer !== previous) previous.close()
    }

    fun setLiveLookLut(lut: CubeLut?, amount: Float) {
        val clean = if (amount.isFinite()) amount.coerceIn(0f, 1f) else 0.75f
        if (lut === liveLookLut && clean == liveLookAmount) return
        liveLookRevision++
        liveLookLut = lut
        liveLookAmount = clean
        liveLookPreview = null
    }

    fun setLiveView(enabled: Boolean) {
        if (!enabled) {
            liveLookRevision++
            halfPressHeld = false
            halfPressState = PtpEngine.HalfPressState()
            liveMonitorOutput = null
            liveLookPreview = null
            lastMonitorAt = 0L
        }
        engine.setLiveViewEnabled(enabled)
    }

    fun setLatestPhotoFocalLengthMm(mm: Int?) {
        val clean = mm?.takeIf { it in 1..2000 }
        if (clean == latestPhotoFocalLengthMm) return
        latestPhotoFocalLengthMm = clean
        publishExposure(engineExposure)
    }

    private fun publishExposure(readout: ExposureReadout) {
        engineExposure = readout
        exposure = readout.copy(focalLengthMm = readout.focalLengthMm ?: latestPhotoFocalLengthMm)
    }

    private suspend fun changeScene(block: suspend () -> SceneApplyResult): SceneApplyResult {
        if (connection !is CameraState.Connected) return SceneApplyResult(false, "请先连接相机")
        if (capturing) return SceneApplyResult(false, "拍摄中不能切换场景")
        if (applyingScene) return SceneApplyResult(false, "正在应用场景，请稍候")
        if (halfPressHeld) return SceneApplyResult(false, "请先松开半按对焦")
        applyingScene = true
        return try {
            val result = block()
            if (!result.ok || !result.complete) engine.reportDiagnosticIssue("scene", "场景参数读取或写入未完整实现")
            result.readout.takeIf { it.aperture != null || it.shutter != null || it.iso != null }
                ?.let { publishExposure(it) }
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SceneApplyResult(false, "场景设置失败：${e.message ?: "未知错误"}")
        } finally {
            applyingScene = false
        }
    }

    suspend fun applyScene(settings: SceneSettings): SceneApplyResult =
        changeScene { engine.applyScene(settings) }

    suspend fun restoreScene(): SceneApplyResult =
        changeScene { engine.restoreScene() }

    suspend fun listMtpFolders(): MtpFolderListResult = engine.listMtpFolders()

    suspend fun listMtpFolderPhotos(folderHandle: Long, fast: Boolean = false): MtpListResult =
        engine.listMtpFolderPhotos(folderHandle, fast = fast)

    suspend fun mtpPhotoDetail(handle: Long, name: String): MtpPhotoDetail =
        engine.mtpPhotoDetail(handle, name)

    suspend fun downloadMtpPhoto(photo: MtpPhoto): MtpDownloadResult =
        engine.mtpDownloadPhoto(photo.handle, photo.name, photo.size, mtpStagingDir)

    suspend fun clearMtpStaging() {
        withContext(Dispatchers.IO) { runCatching { mtpStagingDir.delete() } }
    }

    fun setHalfPress(pressed: Boolean) {
        if (pressed == halfPressHeld) return
        if (applyingScene) return
        if (pressed && !canHalfPress) return
        halfPressHeld = pressed
        halfPressState = PtpEngine.HalfPressState()
        if (!pressed) liveFrame = liveFrame?.copy(focus = emptyList(), focused = false)
        engine.requestHalfPress(pressed)
    }

    private var touchInFlight = false
    var focusPointBusy by mutableStateOf(false)
        private set

    fun touchFocus(normalizedX: Float, normalizedY: Float) {
        if (connection !is CameraState.Connected) {
            onNotice("相机未连接", false)
            return
        }
        if (applyingScene) {
            onNotice("正在应用场景，请稍候", false)
            return
        }
        if (touchInFlight || capturing) return
        touchInFlight = true
        scope.launch {
            val result = try {
                engine.touchFocus(normalizedX, normalizedY)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PtpEngine.TouchFocusResult(false, "点击对焦失败：${e.message ?: "未知错误"}")
            } finally {
                touchInFlight = false
            }
            if (!result.ok) engine.reportDiagnosticIssue("touch-focus", "点击对焦未成功或当前厂商尚未实现")
            onNotice(result.message, result.ok)
        }
    }

    fun setFocusPointMode(enabled: Boolean) {
        if (connection !is CameraState.Connected) return
        if (focusPointBusy || capturing || applyingScene || halfPressHeld) return
        focusPointBusy = true
        scope.launch {
            val result = try {
                engine.setFocusPointMode(enabled)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PtpEngine.TouchFocusResult(false, "切换对焦区域失败：${e.message ?: "未知错误"}")
            } finally {
                focusPointBusy = false
            }
            if (!result.ok) engine.reportDiagnosticIssue("focus-mode", "对焦区域切换未成功或当前厂商尚未实现")
            onNotice(result.message, result.ok)
        }
    }

    fun capture(onTriggerFailed: () -> Unit = {}) {
        if (applyingScene) {
            onNotice("正在应用场景，请稍候", false)
            return
        }
        if (waitingForNextFrame) {
            if (advance?.trySend(Unit)?.isSuccess == true) waitingForNextFrame = false
            return
        }
        if (capturing) return
        capturing = true
        scope.launch {
            val ok = runCatching { engine.captureOnce(doAf = true) }.getOrElse { false }
            capturing = false
            if (!ok) onTriggerFailed()
            onNotice(
                if (ok) "已触发拍摄，相机会自动回传原图" else "拍摄失败：请确认相机处于可拍摄状态",
                ok,
            )
        }
    }

    internal fun captureSeries(
        plan: MultiframeCapturePlan,
        onImport: suspend (List<File>) -> Int,
        onPostCapture: (suspend () -> SeriesPostCapture)? = null,
    ): Boolean {
        if (plan.mode == MultiframeMode.DOUBLE_EXPOSURE) return false
        if (capturing || applyingScene || doubleExposureActive || plan.mode == MultiframeMode.PIXEL_SHIFT) return false
        if (plan.frameCount == null && !plan.mode.supportsUnlimitedCapture) return false
        val program = when (plan.mode) {
            MultiframeMode.EXPOSURE -> CaptureProgram.ExposureBracket(plan.fields.getValue(CaptureField.EXPOSURE_STEP))
            MultiframeMode.FOCUS -> CaptureProgram.FocusBracket(
                plan.fields.getValue(CaptureField.FOCUS_STEP).toInt(),
                frames = plan.frameCount ?: 3,
                nearFirst = plan.focusSweep == FocusSweep.NEAR_TO_FAR,
            )
            MultiframeMode.LUNAR, MultiframeMode.STARS -> CaptureProgram.TimedExposure(
                plan.fields.getValue(CaptureField.EXPOSURE_TIME), plan.fields.getValue(CaptureField.ISO).toLong(),
            )
            MultiframeMode.PANORAMA, MultiframeMode.PIXEL_SHIFT, MultiframeMode.DOUBLE_EXPOSURE -> CaptureProgram.Fixed
        }
        val directory = File(stagingDir, "series/${UUID.randomUUID()}")
        val manual = plan.mode == MultiframeMode.PANORAMA
        val channel = Channel<Unit>(1)
        val finish = if (plan.frameCount == null) CompletableDeferred<Unit>() else null
        fun frameNumber(current: Int) = plan.frameCount?.let { "$current/$it" } ?: current.toString()
        finishSignal = finish
        unlimitedSeries = finish != null
        finishingSeries = false
        advance = channel
        capturing = true
        seriesStatus = "正在检查相机设置…"
        seriesResult = null
        seriesJob = scope.launch {
            var captureComplete = false
            try {
                check(withContext(Dispatchers.IO) { directory.mkdirs() }) { "无法创建拍摄暂存目录" }
                val restoreWarning = engine.captureSeries(
                    plan.frameCount,
                    (plan.fields.getValue(CaptureField.INTERVAL) * 1000).roundToLong(),
                    program,
                    directory,
                    previewBetweenFrames = manual,
                    finishRequested = finish,
                    beforeFrame = beforeFrame@{ index ->
                        if (manual && index > 0 && finish?.isCompleted != true) {
                            withContext(Dispatchers.Main) {
                                if (!finishingSeries) {
                                    waitingForNextFrame = true
                                    seriesStatus =
                                        "请${plan.sweep}移动，保留约 ${plan.fields.getValue(CaptureField.OVERLAP).toInt()}% 重叠，再拍第 ${index + 1} 张"
                                }
                            }
                            if (finish == null) {
                                check(withTimeoutOrNull(180_000) { channel.receive() } != null) { "等待下一张超时" }
                            } else {
                                channel.receiveCatching()
                            }
                        }
                        if (finish?.isCompleted == true) return@beforeFrame
                        withContext(Dispatchers.Main) {
                            if (finishingSeries) return@withContext
                            waitingForNextFrame = false
                            seriesStatus = if (program is CaptureProgram.FocusBracket) {
                                val sequence = if (program.nearFirst) "由近到远" else "由远到近"
                                when (index) {
                                    0 -> "正在自动对焦并拍摄中心帧…"
                                    1 -> "正在切换 MF 并拍摄第 1/${(program.frames - 1).coerceAtLeast(1)} 张偏移帧（$sequence）…"
                                    else -> "正在拍摄第 $index/${(program.frames - 1).coerceAtLeast(1)} 张偏移帧（$sequence）…"
                                }
                            } else "正在拍摄第 ${frameNumber(index + 1)} 张…"
                        }
                    },
                    confirmManualFocus = { near ->
                        val target = if (near) "近焦" else "远焦"
                        withContext(Dispatchers.Main) {
                            waitingForNextFrame = true
                            seriesStatus = "未确认镜头自动移动。请手动调到主体${if (near) "前方" else "后方"}，再按「拍摄下一张」拍$target。"
                        }
                        check(withTimeoutOrNull(180_000) { channel.receive() } != null) { "等待手动对焦超时" }
                        withContext(Dispatchers.Main) { seriesStatus = "正在拍摄${target}帧…" }
                    },
                    onFrame = { downloaded ->
                        withContext(Dispatchers.Main) {
                            if (!finishingSeries) seriesStatus = "已下载 ${frameNumber(downloaded + 1)} 张"
                        }
                    },
                )
                val frames = withContext(Dispatchers.IO) { seriesFiles(directory) }
                check(plan.frameCount == null || frames.size == plan.frameCount) { "回传的照片数量不完整" }
                seriesResult = restoreWarning
                if (frames.isEmpty()) onNotice(restoreWarning ?: "拍摄已结束，没有已完成的照片", false)
                captureComplete = true
            } catch (error: CancellationException) {
                seriesResult = error.suppressed.firstOrNull()?.message ?: "功能拍摄已取消，已下载的照片会保留"
                onNotice(requireNotNull(seriesResult), false)
                throw error
            } catch (error: Exception) {
                Log.w("CaptureSeries", "${plan.mode} stopped", error)
                val reason = if (error is IOException) error.message ?: "相机传输失败"
                else multiframeFailure(error) ?: error.message ?: "相机拍摄失败"
                val restore = error.suppressed.firstOrNull()?.message
                seriesResult = listOfNotNull(reason, restore).joinToString("。")
                engine.reportDiagnosticIssue("capture-series", "功能拍摄未成功或当前厂商尚未实现")
                onNotice(requireNotNull(seriesResult), false)
            } finally {
                channel.close()
                waitingForNextFrame = false
                var frames: List<File> = emptyList()
                var imported = 0
                try {
                    withContext(NonCancellable) {
                        frames = withContext(Dispatchers.IO) { seriesFiles(directory) }
                        if (frames.isNotEmpty()) {
                            seriesStatus = "正在将 ${frames.size} 张原片导入项目…"
                            imported = onImport(frames)
                        }
                        withContext(Dispatchers.IO) { directory.delete() }
                    }
                    val postCapture = onPostCapture
                    if (captureComplete && frames.isNotEmpty() && imported == frames.size && postCapture != null && isActive) {
                        seriesStatus = if (plan.mode.autoComposeInLive) {
                            "正在自动合成「${plan.mode.label}」成片并保存…"
                        } else {
                            null
                        }
                        composingSeries = plan.mode.autoComposeInLive
                        val post = postCapture()
                        composingSeries = false
                        seriesResult = post.message
                        onNotice(post.message, post.ok)
                    } else if (frames.isNotEmpty() && (captureComplete || imported != frames.size)) {
                        val previous = seriesResult?.let { "$it。" }.orEmpty()
                        seriesResult = previous + "已下载 ${frames.size} 张，导入 $imported 张" +
                            if (imported == frames.size) "。" else "，其余原片仍在拍摄暂存目录。"
                        onNotice(requireNotNull(seriesResult), captureComplete && imported == frames.size && previous.isEmpty())
                    }
                } catch (cancelled: CancellationException) {
                    val message = if (composingSeries) {
                        "已取消自动合成，${frames.size} 张原片已导入当前项目原片目录；请到编辑页的「实验」→「离线合成工具」中手动合成。"
                    } else {
                        seriesResult ?: "功能拍摄已取消，已下载的照片会保留"
                    }
                    composingSeries = false
                    seriesResult = message
                    onNotice(message, false)
                    throw cancelled
                } catch (failure: Exception) {
                    composingSeries = false
                    Log.w("CaptureSeries", "${plan.mode} post capture failed", failure)
                    val reason = multiframeFailure(failure) ?: failure.message ?: "未知错误"
                    val message = if (frames.isNotEmpty() && imported == frames.size) {
                        "${plan.mode.label}自动合成失败：$reason；已导入 $imported 张原片，可到编辑页手动合成。"
                    } else {
                        "${plan.mode.label}导入未完成：$reason，请核对项目原片和暂存目录。"
                    }
                    seriesResult = message
                    onNotice(message, false)
                } finally {
                    advance = null
                    finishSignal = null
                    unlimitedSeries = false
                    finishingSeries = false
                    composingSeries = false
                    capturing = false
                    seriesStatus = null
                    seriesJob = null
                }
            }
        }
        return true
    }

    private fun seriesFiles(directory: File): List<File> =
        directory.listFiles()?.filter { it.isFile && it.extension == "jpg" }?.sortedBy { it.name }.orEmpty()

    internal fun finishUnlimitedSeries() {
        if (finishSignal?.complete(Unit) != true) return
        finishingSeries = true
        waitingForNextFrame = false
        seriesStatus = "正在结束拍摄并保存已完成照片…"
        advance?.close()
    }

    internal fun cancelSeries() {
        if (doubleExposureActive) {
            cancelDoubleExposure()
            return
        }
        val job = seriesJob ?: return
        waitingForNextFrame = false
        seriesStatus = if (composingSeries) "正在取消自动合成…" else "正在停止序列并保存已拍照片…"
        job.cancel()
    }

    fun close() {
        cancelSeries()
        doubleExposureActive = false
        doubleExposureFirst = null
        doubleExposureOnComplete = null
        doubleExposureGeneration++
        setLiveView(false)
        setLiveLookRenderer(null)
        liveLookPreview = null
        doubleExposureGhost = null
    }
}
