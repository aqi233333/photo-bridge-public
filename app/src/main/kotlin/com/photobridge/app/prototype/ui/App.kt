package com.photobridge.app.prototype.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.key
import com.photobridge.app.diagnostics.EditorPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import com.photobridge.app.diagnostics.Diagnostics
import com.photobridge.app.diagnostics.DiagnosticContact
import com.photobridge.app.diagnostics.CloudLogUpload
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.photobridge.app.prototype.domain.Page

private val LocalAvoidDisplayCutout = staticCompositionLocalOf { false }

@Composable
internal fun Modifier.avoidDisplayCutout(): Modifier =
    if (LocalAvoidDisplayCutout.current) displayCutoutPadding() else this

@Composable
fun PhotoBridgeApp(
    store: Store,
    clockwise: Boolean,
    onDirectionChange: (Boolean) -> Unit,
    avoidCutout: Boolean,
    onAvoidCutoutChange: (Boolean) -> Unit,
) {
    val baseDensity = LocalDensity.current
    val configuration = LocalConfiguration.current
    val scale = remember(configuration.smallestScreenWidthDp) {
        PB.uiScaleFor(configuration.smallestScreenWidthDp)
    }
    val scaledDensity = remember(baseDensity, scale) {
        Density(density = baseDensity.density * scale, fontScale = baseDensity.fontScale)
    }
    CompositionLocalProvider(
        LocalDensity provides scaledDensity,
        LocalAvoidDisplayCutout provides avoidCutout,
    ) {
        MaterialTheme(colorScheme = pbColorScheme) {
            WindowReadyGate(storeReady = store.libraryReady) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(if (avoidCutout) Color.Black else PB.Canvas)
                        .avoidDisplayCutout()
                        .background(PB.Canvas),
                ) {
                    when (store.state.page) {
                        Page.PROJECTS -> ProjectsScreen(store)
                        Page.EDITOR -> EditorScreen(store)
                        Page.LIVE -> LiveScreen(store)
                        Page.MTP -> MtpScreen(store)
                        Page.SETTINGS -> SettingsScreen(store, clockwise, onDirectionChange, avoidCutout, onAvoidCutoutChange)
                    }
                    ModalHost(store)
                    DiagnosticHost(store)
                    ToastHost(store.toast)
                }
            }
        }
    }
}

@Composable
private fun WindowReadyGate(storeReady: Boolean, content: @Composable () -> Unit) {
    val config = rememberUpdatedState(LocalConfiguration.current)
    var metricsReady by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        var width = -1
        var height = -1
        var changedAt = 0L
        var firstFrame = 0L
        while (!metricsReady) {
            val now = withFrameNanos { it }
            if (firstFrame == 0L) firstFrame = now
            val current = config.value
            if (current.screenWidthDp != width || current.screenHeightDp != height) {
                width = current.screenWidthDp
                height = current.screenHeightDp
                changedAt = now
            }
            val stable = now - changedAt >= 300_000_000L
            val timedOut = now - firstFrame >= 1_500_000_000L
            if ((width > 0 && height > 0 && stable) || timedOut) metricsReady = true
        }
    }
    if (metricsReady && storeReady) {
        content()
    } else {
        LaunchSplash()
    }
}

@Composable
private fun LaunchSplash() {
    Box(
        Modifier.fillMaxSize().background(PB.Canvas),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.material3.Text("正在读取项目…", style = T.caption)
    }
}

@Composable
private fun DiagnosticHost(store: Store) {
    val crash by Diagnostics.pendingCrash.collectAsState()
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var crashSending by remember { mutableStateOf(false) }
    val report = crash
    if (report != null) {
        DiagnosticConsentDialog(
            "应用异常退出",
            "检测到上次应用崩溃或无响应。",
            "是否上传设备信息与文本崩溃报告，帮助定位问题？不会上传照片。",
            crashSending,
        ) { upload, contact ->
            if (!crashSending) {
                crashSending = true
                scope.launch {
                    try {
                        val result = withContext(Dispatchers.IO) {
                            val queued = Diagnostics.resolveCrash(report, upload, contact)
                            if (queued == null) "崩溃日志已保留在本机"
                            else if (CloudLogUpload.uploadPending(context, only = queued)) "崩溃日志上传成功"
                            else {
                                CloudLogUpload.schedule(context)
                                "上传暂未成功，已保留待重试"
                            }
                        }
                        store.showToast(result)
                    } catch (error: Exception) {
                        store.showToast("崩溃日志处理失败，请重试", ToastTone.WARN)
                    } finally {
                        crashSending = false
                    }
                }
            }
        }
        return
    }
    store.editorPrompt?.let { prompt ->
        key(prompt.file.name) { EditorDiagnosticDialog(store, prompt) }
        return
    }
    val controller = store.cameraController ?: return
    val prompt = controller.diagnosticPrompt ?: return
    DiagnosticConsentDialog(
        "相机兼容性诊断",
        prompt.report.reason,
        "是否上传本次 PTP 文本日志，帮助排查相机协议问题？包含设备信息、协议码、响应码、参数及数据长度。",
        controller.diagnosticSending,
        onDecision = controller::resolveDiagnostic,
    )
}

@Composable
private fun EditorDiagnosticDialog(store: Store, prompt: EditorPrompt) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var sending by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        sending = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { out ->
                        prompt.file.inputStream().use { it.copyTo(out) }
                    }
                }
                store.showToast("日志已导出")
                store.dismissEditorPrompt(prompt)
            } catch (_: Exception) {
                store.showToast("导出日志失败，请重试", ToastTone.WARN)
            } finally {
                sending = false
            }
        }
    }
    DiagnosticConsentDialog(
        "编辑异常", prompt.reason,
        "是否上传设备信息、错误码和调用栈，帮助定位问题？不会上传照片。",
        sending,
        onExport = { export.launch(prompt.file.name) },
    ) { upload, contact ->
        if (!upload) {
            store.dismissEditorPrompt(prompt)
        } else if (!sending) {
            sending = true
            scope.launch {
                try {
                    val uploaded = withContext(Dispatchers.IO) {
                        val queued = Diagnostics.consentEditorUpload(prompt.file, contact)
                        CloudLogUpload.uploadPending(context, only = queued).also {
                            if (!it) CloudLogUpload.schedule(context)
                        }
                    }
                    store.showToast(if (uploaded) "日志上传成功" else "日志已保留，稍后重试上传")
                    store.dismissEditorPrompt(prompt)
                } catch (_: Exception) {
                    store.showToast("日志处理失败，请重试", ToastTone.WARN)
                } finally {
                    sending = false
                }
            }
        }
    }
}

@Composable
internal fun DiagnosticConsentDialog(
    title: String,
    reason: String,
    detail: String,
    sending: Boolean,
    onExport: (() -> Unit)? = null,
    onDecision: (Boolean, DiagnosticContact) -> Unit,
) {
    var contact by remember { mutableStateOf("") }
    PbDialog(onDismiss = { if (!sending) onDecision(false, DiagnosticContact()) }) {
        Text(title, style = T.sectionTitle)
        Text(reason, style = T.caption.copy(color = PB.Warning))
        Text(if (CloudLogUpload.isAvailable()) detail else "诊断报告已保存在本机。此构建未配置上传服务。", style = T.caption)
        if (CloudLogUpload.isAvailable()) {
            Text("如果您愿意协助我们排查问题，可以留下联系方式，方便我们后续与您沟通。", style = T.caption)
            Text("联系方式（选填）", style = T.micro)
            PbTextField(contact, { if (!sending) contact = it.take(64) })
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PbButton(if (CloudLogUpload.isAvailable()) "暂不上传" else "关闭", Modifier.weight(1f), enabled = !sending) { onDecision(false, DiagnosticContact()) }
            if (CloudLogUpload.isAvailable()) {
                PbButton(if (sending) "上传中…" else "上传日志", Modifier.weight(1f),
                    kind = PbBtnKind.PRIMARY, enabled = !sending) { onDecision(true, DiagnosticContact(contact)) }
            } else if (onExport != null) {
                PbButton(if (sending) "导出中…" else "导出日志", Modifier.weight(1f),
                    kind = PbBtnKind.PRIMARY, enabled = !sending, onClick = onExport)
            }
        }
    }
}
