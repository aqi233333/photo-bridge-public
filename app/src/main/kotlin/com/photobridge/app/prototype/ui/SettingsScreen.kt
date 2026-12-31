package com.photobridge.app.prototype.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.photobridge.app.diagnostics.CloudLogUpload
import com.photobridge.app.diagnostics.Diagnostics
import com.photobridge.app.diagnostics.DiagnosticContact
import com.photobridge.app.diagnostics.DiagnosticReportEntry
import com.photobridge.app.diagnostics.DiagnosticReportStatus
import com.photobridge.app.prototype.data.ResourceImportSummary
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.photobridge.app.prototype.domain.Action
import com.photobridge.core.model.LutFormat

private enum class SettingsPage(val title: String) {
    HOME("设置"), LUT("用户滤镜 LUT"), DCP("相机色彩 DCP"), POSES("姿势参考"), DIAGNOSTICS("日志与诊断"), FEEDBACK("反馈与建议"),
}

@Composable
fun SettingsScreen(
    store: Store,
    clockwise: Boolean,
    onDirectionChange: (Boolean) -> Unit,
    avoidCutout: Boolean,
    onAvoidCutoutChange: (Boolean) -> Unit,
) {
    var page by rememberSaveable { mutableStateOf(SettingsPage.HOME) }
    var openPackId by rememberSaveable { mutableStateOf<String?>(null) }
    val openPack = store.posePacks.firstOrNull { it.id == openPackId }
    var deleteViewId by rememberSaveable { mutableStateOf<String?>(null) }
    val deleteView = openPack?.views?.firstOrNull { it.id == deleteViewId }
    if (openPack != null && deleteView != null) {
        ResourceConfirmationDialog(ResourceAction.DELETE, deleteView.label,
            if (openPack.views.size == 1) "将删除最后一个视角及整个姿势包。" else "将从该姿势包移除此视角。",
            !store.poseImporting && !store.poseDeleting, { deleteViewId = null }
        ) { store.deletePosePack(openPack.id, deleteView.id) }
    }
    LaunchedEffect(openPackId, openPack) {
        if (openPackId != null && openPack == null) openPackId = null
    }
    val back = {
        when {
            openPackId != null -> openPackId = null
            page != SettingsPage.HOME -> page = SettingsPage.HOME
            else -> store.dispatch(Action.CloseSettings)
        }
    }
    BackHandler(onBack = back)

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 340.dp).fillMaxSize().padding(horizontal = 12.dp)) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PbButton("返回", icon = PBIcons.back, onClick = back)
                Text(openPack?.name ?: page.title, style = T.pageTitle, modifier = Modifier.weight(1f))
            }
            when {
                openPack != null -> LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(openPack.views, key = { it.id }) { view ->
                        ResourceRow(view.label, null) {
                            PoseThumbnail(view, store.poseLoader, Modifier.size(60.dp))
                            if (!openPack.builtin) ResourceActionButton(ResourceAction.DELETE, !store.poseImporting && !store.poseDeleting, iconOnly = true) { deleteViewId = view.id }
                        }
                    }
                }
                page == SettingsPage.LUT -> LutManager(store)
                page == SettingsPage.DCP -> DcpManager(store)
                page == SettingsPage.POSES -> PoseManager(store) { openPackId = it }
                page == SettingsPage.DIAGNOSTICS -> DiagnosticsSettings(store)
                page == SettingsPage.FEEDBACK -> FeedbackSettings(store)
                else -> Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text("横屏方向", style = T.sectionTitle)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        listOf(true, false).forEach { direction ->
                            PbButton(
                                if (direction) "顺时针" else "逆时针",
                                Modifier.weight(1f),
                                kind = if (clockwise == direction) PbBtnKind.PRIMARY else PbBtnKind.SOFT,
                            ) { onDirectionChange(direction) }
                        }
                    }
                    SwitchRow(
                        title = "避开前摄开孔",
                        checked = avoidCutout,
                        onChange = onAvoidCutoutChange,
                    )
                    PbButton("日志与诊断", Modifier.fillMaxWidth(), kind = PbBtnKind.SOFT) {
                        page = SettingsPage.DIAGNOSTICS
                    }
                    PbButton("反馈与建议", Modifier.fillMaxWidth(), kind = PbBtnKind.SOFT) {
                        page = SettingsPage.FEEDBACK
                    }
                    Text("资源管理", style = T.sectionTitle)
                    PbButton("用户滤镜 LUT · ${store.luts.size} 款", Modifier.fillMaxWidth(), kind = PbBtnKind.SOFT) {
                        page = SettingsPage.LUT
                    }
                    PbButton("相机色彩 DCP", Modifier.fillMaxWidth(), kind = PbBtnKind.SOFT) {
                        page = SettingsPage.DCP
                    }
                    PbButton("姿势参考 · ${store.posePacks.count { !it.builtin }} 个用户包", Modifier.fillMaxWidth(), kind = PbBtnKind.SOFT) {
                        page = SettingsPage.POSES
                    }
                }
            }
        }
    }
}

@Composable
private fun LutManager(store: Store) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), store::importLuts)
    var archiveId by rememberSaveable { mutableStateOf<String?>(null) }
    LutArchiveConfirmation(store, archiveId) { archiveId = null }
    LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            PbButton("导入 LUT 文件", Modifier.fillMaxWidth(), icon = PBIcons.plus, enabled = !store.lutBusy, kind = PbBtnKind.SOFT) {
                picker.launch(arrayOf("*/*"))
            }
            Text("可多选 3D Cube、33 点曲线 LUT 和 PNG LUT", style = T.caption)
            if (store.lutBusy) Text("正在处理 LUT…", style = T.caption)
            store.lutImportSummary?.let { ResourceBatchResult(it) }
            if (store.luts.isEmpty()) Text("暂无用户 LUT", style = T.caption)
        }
        items(store.luts, key = { it.versionId }) { asset ->
            val format = when (asset.format) {
                LutFormat.CUBE -> "3D Cube"
                LutFormat.CUBE_1D -> "33 点曲线"
                LutFormat.IMAGE_STRIP -> "PNG 条带"
                LutFormat.IMAGE_TILED -> "PNG 平铺"
                LutFormat.IMAGE_HALD -> "PNG Hald"
            }
            ResourceRow(asset.name, "$format · ${asset.size}³") {
                ResourceActionButton(ResourceAction.DELETE, enabled = !store.lutBusy, iconOnly = true) { archiveId = asset.versionId }
            }
        }
        if (store.archivedLuts.isNotEmpty()) {
            item { Text("已归档", style = T.sectionTitle) }
            items(store.archivedLuts, key = { it.versionId }) { asset ->
                ResourceRow(asset.name, null) {
                    ResourceActionButton(ResourceAction.RESTORE, enabled = !store.lutBusy) {
                        store.setUserLutArchived(asset.versionId, archived = false)
                    }
                }
            }
        }
        item { Box(Modifier.padding(bottom = 12.dp)) }
    }
}

@Composable
private fun DcpManager(store: Store) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), store::importDcps)
    val profiles by produceState<List<com.photobridge.core.model.dcp.DcpAsset>?>(null, store.dcpRevision) {
        value = store.importedDcps()
    }
    val archived by produceState<List<com.photobridge.core.model.dcp.DcpAsset>>(emptyList(), store.dcpRevision) {
        value = store.importedDcps(archived = true)
    }
    var deleteHash by rememberSaveable { mutableStateOf<String?>(null) }
    profiles?.firstOrNull { it.hash == deleteHash }?.let { asset ->
        ResourceConfirmationDialog(ResourceAction.DELETE, asset.name,
            "从可选列表移除，已有 RAW 配方继续使用此配置。可在已归档中恢复。",
            !store.dcpImportBusy, { deleteHash = null }
        ) { store.setDcpArchived(asset.hash, true) }
    }
    LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            PbButton("导入 DCP 文件", Modifier.fillMaxWidth(), icon = PBIcons.plus, enabled = !store.dcpImportBusy, kind = PbBtnKind.SOFT) {
                picker.launch(arrayOf("*/*"))
            }
            Text("可多选 .dcp 文件，在 RAW 编辑页的 DCP 菜单选择匹配相机型号的配置。", style = T.caption)
            if (store.dcpImportBusy) Text("正在处理 DCP…", style = T.caption)
            store.dcpImportSummary?.let { ResourceBatchResult(it) }
            if (profiles == null) Text("正在读取 DCP…", style = T.caption)
            else if (profiles.isNullOrEmpty()) Text("暂无用户 DCP", style = T.caption)
        }
        items(profiles.orEmpty(), key = { it.versionId }) { asset ->
            ResourceRow(asset.name, asset.cameraModel) {
                ResourceActionButton(ResourceAction.DELETE, !store.dcpImportBusy, iconOnly = true) { deleteHash = asset.hash }
            }
        }
        if (archived.isNotEmpty()) {
            item { Text("已归档", style = T.sectionTitle) }
            items(archived, key = { it.versionId }) { asset ->
                ResourceRow(asset.name, asset.cameraModel) {
                    ResourceActionButton(ResourceAction.RESTORE, !store.dcpImportBusy) { store.setDcpArchived(asset.hash, false) }
                }
            }
        }
        item { Box(Modifier.padding(bottom = 12.dp)) }
    }
}

@Composable
private fun PoseManager(store: Store, openPack: (String) -> Unit) {
    val images = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        store.importPoseImages(it)
    }
    val zppose = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        store.importPoseZpposeFiles(it)
    }
    val busy = store.poseImporting || store.poseDeleting
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }
    PoseDeleteConfirmation(store, deleteId) { deleteId = null }
    LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PbButton("导入 PNG/JPG", Modifier.weight(1f), enabled = !busy, kind = PbBtnKind.SOFT) {
                    images.launch(arrayOf("image/png", "image/jpeg"))
                }
                PbButton("导入 .zppose", Modifier.weight(1f), enabled = !busy, kind = PbBtnKind.SOFT) {
                    zppose.launch(arrayOf("*/*"))
                }
            }
            Text("同一次选择的图片会组成一个姿势包；多选 .zppose 会分别导入。", style = T.caption)
            store.poseImportSummary?.let { ResourceBatchResult(it) }
            if (busy) Text(if (store.poseImporting) store.poseImportStatus else "正在删除姿势包…", style = T.caption)
        }
        items(store.posePacks, key = { it.id }) { pack ->
            ResourceRow(pack.name, "${if (pack.builtin) "内置" else "用户导入"} · ${pack.views.size} 个视角") {
                PbButton("查看") { openPack(pack.id) }
                if (!pack.builtin) ResourceActionButton(ResourceAction.DELETE, enabled = !busy) { deleteId = pack.id }
            }
        }
        item { Box(Modifier.padding(bottom = 12.dp)) }
    }
}

@Composable
private fun ResourceBatchResult(result: ResourceImportSummary) {
    Text(result.text, style = T.caption)
    result.errors.forEach { Text(it, style = T.micro.copy(color = PB.Warning)) }
    if (result.failed > result.errors.size) {
        Text("另有 ${result.failed - result.errors.size} 个文件失败", style = T.micro)
    }
}

@Composable
private fun ResourceRow(name: String, description: String?, actions: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(PB.Panel, RoundedCornerShape(10.dp)).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = T.control)
            if (description != null) Text(description, style = T.caption)
        }
        actions()
    }
}

@Composable
private fun DiagnosticsSettings(store: Store) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val revision by Diagnostics.reportRevision.collectAsState()
    var reports by remember { mutableStateOf<List<DiagnosticReportEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busyId by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<DiagnosticReportEntry?>(null) }
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }

    suspend fun refreshReports() {
        reports = withContext(Dispatchers.IO) {
            Diagnostics.problemReports(CloudLogUpload.uploadedNames(context))
        }
        loading = false
    }
    LaunchedEffect(revision) { refreshReports() }

    fun upload(entry: DiagnosticReportEntry, contact: DiagnosticContact) {
        if (busyId != null) return
        busyId = entry.id
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val file = Diagnostics.consentReport(entry, contact)
                    CloudLogUpload.uploadPending(context, only = file)
                }
                if (!result) CloudLogUpload.schedule(context)
                store.showToast(if (result) "日志上传成功" else "上传暂未成功，已保留待重试")
            } catch (error: Exception) {
                store.showToast("日志处理失败，请稍后重试", ToastTone.WARN)
            } finally {
                busyId = null
                refreshReports()
            }
        }
    }

    selected?.let { entry ->
        DiagnosticConsentDialog(
            "上传诊断日志",
            entry.kind.label + " · " + dateFormat.format(Date(entry.timestamp)),
            "是否上传这份文本诊断报告？不会上传照片。",
            sending = false,
        ) { approved, contact ->
            selected = null
            if (approved) upload(entry, contact)
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Text("诊断报告", style = T.sectionTitle)
            Text("异常报告和反馈记录会保留在这里。您可以逐份选择上传，也可以稍后再处理。", style = T.caption)
            if (loading) Text("正在读取日志…", style = T.micro)
            else if (reports.isEmpty()) Text("暂无异常报告", style = T.caption)
        }
        items(reports, key = { it.id }) { entry ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .background(PB.Panel2).padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(entry.kind.label, style = T.control.copy(color = PB.Text))
                    Text(dateFormat.format(Date(entry.timestamp)), style = T.micro)
                    Text(
                        "${entry.status.label} · ${(entry.sizeBytes / 1024.0).let { "%.1f".format(it) }} KB",
                        style = T.micro.copy(color = if (entry.status == DiagnosticReportStatus.UPLOADED) PB.Success else PB.Muted),
                    )
                }
                if (CloudLogUpload.isAvailable() && entry.status != DiagnosticReportStatus.UPLOADED) {
                    PbButton(
                        when {
                            busyId == entry.id -> "上传中…"
                            entry.status == DiagnosticReportStatus.QUEUED -> "重试"
                            else -> "上传"
                        },
                        enabled = busyId == null,
                    ) {
                        if (entry.status == DiagnosticReportStatus.QUEUED) upload(entry, DiagnosticContact())
                        else selected = entry
                    }
                }
            }
        }
    }
}

@Composable
private fun FeedbackSettings(store: Store) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var message by rememberSaveable { mutableStateOf("") }
    var contact by rememberSaveable { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text("反馈内容", style = T.control)
        PbTextField(
            message,
            { if (!sending) message = it.take(4000) },
            modifier = Modifier.heightIn(min = 110.dp),
            singleLine = false,
        )
        val canSend = CloudLogUpload.isAvailable()
        if (canSend) {
            Text("如果您愿意协助我们排查问题，可以留下联系方式，方便我们后续与您沟通。", style = T.caption)
            Text("联系方式（选填）", style = T.micro)
            PbTextField(contact, { if (!sending) contact = it.take(64) })
        }
        Text(
            if (canSend) "发送时会附带本机型号、Android 版本和应用版本等基本信息。"
            else "此构建未配置上传服务，反馈会保存在本机。",
            style = T.micro,
        )
        PbButton(
            if (sending) "处理中…" else if (canSend) "发送反馈" else "保存反馈",
            Modifier.fillMaxWidth(),
            kind = PbBtnKind.PRIMARY,
            enabled = !sending && message.isNotBlank(),
        ) {
            sending = true
            scope.launch {
                try {
                    val queued = withContext(Dispatchers.IO) {
                        if (canSend) Diagnostics.submitFeedback(message, DiagnosticContact(contact))
                        else {
                            Diagnostics.saveFeedback(message)
                            null
                        }
                    }
                    message = ""
                    contact = ""
                    if (queued == null) {
                        store.showToast("反馈已保存到日志与诊断")
                        return@launch
                    }
                    val sent = withContext(Dispatchers.IO) {
                        CloudLogUpload.uploadPending(context, only = queued)
                    }
                    if (!sent) CloudLogUpload.schedule(context)
                    store.showToast(if (sent) "反馈发送成功，感谢您的建议" else "反馈已保存，可在日志与诊断中重试")
                } catch (error: Exception) {
                    store.showToast("反馈处理失败，请检查日志与诊断或稍后重试", ToastTone.WARN)
                } finally {
                    sending = false
                }
            }
        }
    }
}
