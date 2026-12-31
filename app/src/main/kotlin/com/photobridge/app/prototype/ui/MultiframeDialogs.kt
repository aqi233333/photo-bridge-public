package com.photobridge.app.prototype.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.photobridge.app.prototype.data.CaptureField
import com.photobridge.app.prototype.data.FocusSweep
import com.photobridge.app.prototype.data.MultiframeCapturePlan
import com.photobridge.app.prototype.data.MultiframeInputSize
import com.photobridge.app.prototype.data.MultiframeMode
import com.photobridge.app.prototype.data.MultiframeOptions
import com.photobridge.app.prototype.data.composeProjectMultiframe
import com.photobridge.app.prototype.data.exposureBlendLabel
import com.photobridge.app.prototype.data.sonyScratch
import com.photobridge.app.prototype.data.multiframeBudget
import com.photobridge.app.prototype.data.multiframeFailure
import com.photobridge.app.prototype.data.probeMultiframeInput
import com.photobridge.app.prototype.domain.Photo
import com.photobridge.app.prototype.domain.Project
import com.photobridge.stitch.AstroBlend
import com.photobridge.stitch.ExposureBlend
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ProjectMultiframeTools(store: Store, project: Project?, photos: List<Photo>) {
    var mode by remember(project?.id) { mutableStateOf<MultiframeMode?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (item in MultiframeMode.entries.filterNot { it == MultiframeMode.DOUBLE_EXPOSURE }) {
            PbButton(item.label, Modifier.fillMaxWidth(), height = 34.dp,
                enabled = project != null && photos.isNotEmpty()) { mode = item }
        }
    }
    if (project == null || photos.isEmpty()) Text("当前项目没有可选照片。", style = T.micro)
    val selectedMode = mode
    if (selectedMode != null && project != null) {
        ProjectMultiframeDialog(
            project,
            photos,
            selectedMode,
            savedOptions = store.multiframeCapturePlan?.takeIf { it.mode == selectedMode }?.options,
            onClose = { mode = null },
        ) {
            store.showToast("合成结果已保存到「${project.name}」的成片目录")
            store.refreshLibrary()
            mode = null
        }
    }
}

private val liveCaptureModes = MultiframeMode.entries.filterNot { it == MultiframeMode.PIXEL_SHIFT }

private fun captureModeDescription(mode: MultiframeMode): String = when (mode) {
    MultiframeMode.PANORAMA -> "逐张移动相机，保留相邻画面的重叠区域。拍完自动拼接，适合宽幅风景或高耸建筑。"
    MultiframeMode.EXPOSURE -> "固定光圈和 ISO，按设定的曝光间隔改变快门速度。拍完可自动平均或变亮混合，适合高反差场景和灯轨。"
    MultiframeMode.DOUBLE_EXPOSURE -> "用普通快门拍两张。第一张会叠到取景中辅助第二张构图，收到第二张后自动混合。"
    MultiframeMode.FOCUS -> "先拍中心自动对焦帧，再按设定步进改变焦点。自动合成更大清晰范围，适合微距和静物。"
    MultiframeMode.PIXEL_SHIFT -> "用多张像素位移原片合成细节更丰富的照片。"
    MultiframeMode.LUNAR -> "连续拍摄月面，保留原片。可在编辑页的离线合成工具中对齐堆栈，改善月面细节。"
    MultiframeMode.STARS -> "按设定的快门和 ISO 拍摄多张星空原片。之后可通过离线堆栈减轻噪点。"
}

@Composable
private fun CaptureModeList(savedMode: MultiframeMode?, onSelect: (MultiframeMode) -> Unit) {
    Column(
        Modifier.fillMaxWidth().heightIn(max = dialogBodyHeight(145)).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (mode in liveCaptureModes) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(9.dp))
                    .background(PB.Panel2)
                    .selectable(selected = mode == savedMode, role = Role.Button) { onSelect(mode) }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(mode.label, style = T.control.copy(color = PB.Text))
                    Text(captureModeDescription(mode), style = T.micro)
                }
                if (mode == savedMode) Text("已配置", style = T.micro.copy(color = PB.Accent))
            }
        }
    }
}

@Composable
private fun ProjectMultiframeDialog(
    project: Project,
    photos: List<Photo>,
    mode: MultiframeMode,
    savedOptions: MultiframeOptions? = null,
    onClose: () -> Unit,
    onSaved: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val budget = remember(context) { multiframeBudget(context) }
    val sizes = remember { mutableStateMapOf<String, MultiframeInputSize>() }
    val shift = mode == MultiframeMode.PIXEL_SHIFT
    val originals = remember(photos) { photos.filter { it.name.endsWith(".arw", true) } }
    val candidates = photos
    var selection by remember {
        mutableStateOf(if (shift && originals.size in listOf(4, 16)) originals else emptyList<Photo>())
    }
    val sony = shift && selection.any { it in originals }
    val limit = when {
        shift && (selection.isEmpty() || sony) -> 16
        else -> mode.maxFrames
    }
    val mixed = sony && selection.any { it !in originals }
    var options by remember(mode) { mutableStateOf(mode.normalizeOptions(savedOptions)) }
    var params by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(selection) {
        error = null
        if (sony) return@LaunchedEffect
        for (photo in selection) {
            if (photo.id !in sizes) sizes[photo.id] = withContext(Dispatchers.IO) { probeMultiframeInput(context, photo) }
        }
    }

    val pixels = selection.map { sizes[it.id]?.pixels }
    val total = pixels.sumOf { it ?: 0L }
    val invalid = selection.firstOrNull { sizes[it.id]?.pixels == null && it.id in sizes }
    val overFrame = pixels.any { (it ?: 0L) > budget.inputFramePixels }
    val outputBudget = budget.outputPixelsAfter(total)
    val overStorage = if (sony) budget.scratchBytes < sonyScratch(selection.size) else outputBudget <= 0
    val ready = if (sony) !mixed && selection.size in listOf(4, 16) && !overStorage else selection.size in mode.minFrames..mode.maxFrames && pixels.all { it != null } && !overStorage

    when {
        job != null -> PbDialog(onDismiss = { if (!saving) job?.cancel() }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    if (saving) "正在保存到项目…"
                    else if (sony) "正在分片重建 RAW…"
                    else if (mode == MultiframeMode.PANORAMA) "正在全景拼接…"
                    else "正在 GPU 合成…",
                    style = T.body,
                )
                Text("${mode.label} · ${selection.size} 张", style = T.micro)
                if (!saving) PbButton("取消合成") { job?.cancel() }
            }
        }
        params -> MultiframeParametersDialog(mode, options, onChange = { options = it }, confirm = "开始合成", sonyCount = if (sony) selection.size else 0,
            onBack = { params = false }, onConfirm = {
                if (ready) {
                    val selected = selection.toList()
                    val requested = options
                    params = false
                    error = null
                    job = scope.launch {
                        try {
                            composeProjectMultiframe(
                            context, project, mode, selected, requested,
                        ) {
                                withContext(Dispatchers.Main) { saving = true }
                            }
                            onSaved()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            error = multiframeFailure(failure)
                        } finally {
                            saving = false
                            job = null
                        }
                    }
                }
            })
        else -> PbDialog(onDismiss = onClose, width = 660.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${mode.label} · ${project.name}", style = T.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (sony) "已选 ${selection.size} 张 ARW · Sony A7R IV · JPG · 质量 97%"
                    else "已选 ${selection.size}/$limit 张 · 原图 ${mp(total)} · 暂存 ${gib(budget.inputBytes(total))} GiB",
                    style = T.micro.copy(color = if (overStorage) PB.Warning else PB.Muted),
                )
                val notice = when {
                    mixed -> "请勿混选 ARW 和其他格式"
                    sony && selection.size !in listOf(4, 16) -> "请选择同一组 4 张或 16 张 ARW"
                    sony && overStorage -> "存储空间不足，请预留 4 GiB 空间"
                    sony -> error ?: "自动核对组号与帧序 · 请选择静止场景"
                    shift && selection.isEmpty() -> "支持 A7R IV 同组 4 或 16 张 ARW，也可选择 2–8 张普通照片"
                    invalid != null -> "无法读取 ${invalid.name}，请取消选择。"
                    overStorage -> "剩余缓存空间无法容纳成片，请减少选图或释放空间。"
                    pixels.any { it == null } -> "正在读取所选图片的尺寸…"
                    overFrame && error == null -> "大图将自动分片解码，保留原始分辨率"
                    else -> error ?: "至少选择 ${mode.minFrames} 张 · 当前缓存可容纳约 ${mp(outputBudget)} 的成片"
                }
                Text(notice, style = T.micro.copy(color = if (invalid != null || overStorage || error != null) PB.Warning else PB.Muted))
                if (mode.blendChoices.isNotEmpty()) {
                    Text("混合模式 · ${exposureBlendLabel(options.exposureBlend)}（在合成参数中调整）", style = T.micro)
                }
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(86.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(max = dialogBodyHeight(165)),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(candidates, key = { it.id }) { photo ->
                        val order = selection.indexOfFirst { it.id == photo.id }
                        Box(
                            Modifier.aspectRatio(1f).clip(RoundedCornerShape(8.dp))
                                .selectable(order >= 0, role = Role.Checkbox) {
                                    if (order >= 0) selection = selection.filterNot { it.id == photo.id }
                                    else if (selection.size < limit) selection = selection + photo
                                }
                                .border(1.dp, if (order >= 0) PB.Accent else PB.Line, RoundedCornerShape(8.dp)),
                        ) {
                            PhotoImage(photo.src, Modifier.fillMaxSize(), maxEdge = 192)
                            Text(
                                photo.name, style = T.micro.copy(color = Color.White), maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                                    .background(Color.Black.copy(alpha = 0.65f)).padding(4.dp),
                            )
                            if (order >= 0) Text(
                                "${order + 1}", style = T.micro.copy(color = PB.OnAccent),
                                modifier = Modifier.align(Alignment.TopEnd).background(PB.Accent).padding(5.dp),
                            )
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    PbButton("关闭", onClick = onClose)
                    PbButton("合成参数", kind = PbBtnKind.PRIMARY, enabled = ready) { params = true }
                }
            }
        }
    }
}

@Composable
internal fun LiveMultiframeDialog(store: Store, onClose: () -> Unit) {
    val saved = store.multiframeCapturePlan
    var mode by remember { mutableStateOf<MultiframeMode?>(null) }
    val selected = mode
    if (selected == null) {
        PbDialog(onDismiss = onClose, width = 520.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("功能拍摄", style = T.body)
                CaptureModeList(saved?.mode) { mode = it }
                PbButton("关闭", onClick = onClose)
            }
        }
    } else {
        CaptureModeDialog(
            selected, saved?.takeIf { it.mode == selected }, onBack = { mode = null },
            onStart = { if (store.startMultiframeCapture(it)) onClose() },
            onSaved = {
                store.saveMultiframeCapturePlan(it)
                store.showToast("已保存「${it.mode.label}」拍摄与合成配置")
                onClose()
            },
        )
    }
}

@Composable
private fun CaptureModeDialog(
    mode: MultiframeMode,
    saved: MultiframeCapturePlan?,
    onBack: () -> Unit,
    onStart: (MultiframeCapturePlan) -> Unit,
    onSaved: (MultiframeCapturePlan) -> Unit,
) {
    val fields = if (mode == MultiframeMode.DOUBLE_EXPOSURE) emptyList() else mode.captureFields + CaptureField.INTERVAL
    val directions = when (mode) {
        MultiframeMode.PANORAMA -> listOf("横向", "纵向")
        else -> emptyList()
    }
    var values by remember(mode) { mutableStateOf(fields.associateWith { saved?.fields?.get(it) ?: it.initial.toDouble() }) }
    var frameCount by remember(mode) {
        mutableStateOf<Int?>(
            when (mode) {
                MultiframeMode.FOCUS -> (saved?.frameCount ?: 3).coerceIn(mode.minFrames, mode.maxFrames)
                MultiframeMode.DOUBLE_EXPOSURE -> mode.minFrames
                else -> saved?.frameCount ?: 3
            },
        )
    }
    var sweep by remember(mode) { mutableStateOf(saved?.sweep?.takeIf { it in directions } ?: directions.firstOrNull().orEmpty()) }
    var focusSweep by remember(mode) { mutableStateOf(saved?.focusSweep ?: FocusSweep.NEAR_TO_FAR) }
    var params by remember(mode) { mutableStateOf(false) }
    var options by remember(mode) { mutableStateOf(mode.normalizeOptions(saved?.options)) }
    val plannedFrames = when (mode) {
        MultiframeMode.FOCUS -> (frameCount ?: 3).coerceIn(mode.minFrames, mode.maxFrames)
        MultiframeMode.DOUBLE_EXPOSURE -> mode.minFrames
        else -> frameCount
    }
    val plan = MultiframeCapturePlan(mode, plannedFrames, values, sweep, options, focusSweep)

    if (params) {
        MultiframeParametersDialog(mode, options, onChange = { options = it }, confirm = "保存配置",
            onBack = { params = false }, onConfirm = { onSaved(plan) })
    } else {
        PbDialog(onDismiss = onBack, width = 560.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${mode.label} · 参数配置", style = T.body)
                Column(
                    Modifier.heightIn(max = dialogBodyHeight(200)).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (mode == MultiframeMode.FOCUS) {
                        CaptureChoice(
                            "拍摄张数",
                            (mode.minFrames..mode.maxFrames).toList(),
                            frameCount ?: 3,
                            { "$it 张（含中心 AF 帧）" },
                        ) { frameCount = it }
                        Text("扫描方向", style = T.micro)
                        ChoiceChips(FocusSweep.entries, focusSweep, label = { it.label }) { focusSweep = it }
                        Text("细节步进 / 镜头位置单位", style = T.micro)
                    } else if (mode.blendChoices.isNotEmpty()) {
                        if (mode == MultiframeMode.DOUBLE_EXPOSURE) {
                            Text("固定拍摄 2 张：不修改相机参数，直接用正常快门拍第 1 张；收到第 1 张后作为取景水印并提示拍第 2 张；收到第 2 张后自动合成并退出。", style = T.micro)
                        } else {
                            val counts: List<Int?> = (mode.minFrames..mode.maxFrames).toList()
                            CaptureChoice("拍摄张数", counts, frameCount, { "$it 张" }) { frameCount = it }
                        }
                        Text("混合模式 · ${exposureBlendLabel(options.exposureBlend)}（在合成参数中调整）", style = T.micro)
                    } else {
                        val counts: List<Int?> = (mode.minFrames..mode.maxFrames).toList()
                        val choices = if (mode.supportsUnlimitedCapture) listOf(null) + counts else counts
                        CaptureChoice("拍摄张数", choices, frameCount, { it?.let { count -> "$count 张" } ?: "不限" }) {
                            frameCount = it
                        }
                    }
                    for (field in fields) {
                        val selected = values.getValue(field)
                        val choices = (field.choices + selected).distinct().sorted()
                        CaptureChoice(field.label, choices, selected, ::numberText) {
                            values = values + (field to it)
                        }
                    }
                    if (directions.isNotEmpty()) {
                        Text("扫描方向", style = T.micro)
                        ChoiceChips(directions, sweep) { sweep = it }
                    }
                    Text(
                        if (mode == MultiframeMode.DOUBLE_EXPOSURE) "相机需处于 USB PC Remote 且能正常回传 JPEG 照片；开始后不会修改任何相机参数。"
                        else "相机需处于 USB PC Remote、M、单张和仅 JPEG。",
                        style = T.micro,
                    )
                    val guidance = when (mode) {
                        MultiframeMode.PANORAMA -> "拍完第一张后，移动相机并在取景页手动触发下一张；结束后自动拼接并保存到成片目录。"
                        MultiframeMode.EXPOSURE -> "固定光圈与 ISO，以当前快门为中心，每张只改 EV（快门速度）；拍完自动按「${exposureBlendLabel(options.exposureBlend)}」混合并保存到成片目录。"
                        MultiframeMode.DOUBLE_EXPOSURE -> "开始后不修改任何相机参数；用普通快门拍第 1 张，收到后自动作为半透明水印叠在取景画面；再拍第 2 张，收到后自动退出并合成保存。"
                        MultiframeMode.FOCUS -> "将对焦框对准主体。App 先拍 AF-S 中心帧，再切到 MF，按所选方向和步进拍摄偏移帧；拍完尝试恢复 AF，并自动景深合成保存到成片目录。"
                        MultiframeMode.PIXEL_SHIFT -> "固定曝光连续取样，轻微移动相机，保持画面大部分重叠。"
                        MultiframeMode.LUNAR, MultiframeMode.STARS -> "曝光时间和 ISO 将写入相机，拍完后尝试恢复；原片导入后需手动合成。"
                    }
                    Text(guidance, style = T.micro)
                    Text(
                        when {
                            mode == MultiframeMode.DOUBLE_EXPOSURE -> "拍完后将两张原片导入当前项目，并自动保存成片到成片目录。"
                            mode.autoComposeInLive -> "拍完后将原片导入当前项目，并自动合成保存到成片目录。"
                            else -> "拍完后将原片导入当前项目；请到编辑页的「实验」→「离线合成工具」中手动合成。"
                        },
                        style = T.micro,
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    PbButton("返回", onClick = onBack)
                    PbButton("合成参数") { params = true }
                    PbButton("开始拍摄", kind = PbBtnKind.PRIMARY) { onStart(plan) }
                }
            }
        }
    }
}

@Composable
private fun <T> CaptureChoice(label: String, items: List<T>, selected: T, text: (T) -> String, onSelect: (T) -> Unit) {
    Text(label, style = T.micro)
    if (items.size <= 4) {
        ChoiceChips(items, selected, text, onSelect)
    } else {
        var expanded by remember { mutableStateOf(false) }
        Box {
            PbButton(text(selected), Modifier.fillMaxWidth(), trailingIcon = PBIcons.chevronDown) { expanded = true }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }, modifier = Modifier.heightIn(max = 260.dp)) {
                for (item in items) {
                    DropdownMenuItem(
                        text = { Text(if (item == selected) "✓ ${text(item)}" else text(item)) },
                        onClick = {
                            expanded = false
                            onSelect(item)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun MultiframeParametersDialog(
    mode: MultiframeMode,
    options: MultiframeOptions,
    onChange: (MultiframeOptions) -> Unit,
    confirm: String,
    sonyCount: Int = 0,
    onBack: () -> Unit,
    onConfirm: () -> Unit,
) {
    PbDialog(onDismiss = onBack, width = 540.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("${mode.label} · 合成参数", style = T.body)
            Column(Modifier.heightIn(max = dialogBodyHeight(155)).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (sonyCount > 0) {
                    val size = if (sonyCount == 16) "19008 × 12672" else "9504 × 6336"
                    Text("Sony A7R IV · $sonyCount 张 RAW · $size", style = T.body)
                    Text("按相机帧序重建 · 分片处理 · JPG · 质量 97%", style = T.micro)
                } else {
                if (mode != MultiframeMode.DOUBLE_EXPOSURE) {
                    Text("配准长边（仅用于对齐）", style = T.micro)
                    ChoiceChips(listOf(1024, 1536, 2048), options.workingLongEdge, label = { "$it px" }) {
                        onChange(options.copy(workingLongEdge = it))
                    }
                }
                when (mode) {
                    MultiframeMode.PANORAMA -> {
                        Text("最小接缝羽化", style = T.micro)
                        ChoiceChips(listOf(0.0, 6.0, 12.0, 24.0), options.featherMinPx, label = { "${it.toInt()} px" }) {
                            onChange(options.copy(featherMinPx = it))
                        }
                    }
                    MultiframeMode.EXPOSURE, MultiframeMode.DOUBLE_EXPOSURE -> {
                        Text("混合模式", style = T.micro)
                        ChoiceChips(mode.blendChoices, options.exposureBlend, label = ::exposureBlendLabel) {
                            onChange(options.copy(exposureBlend = it))
                        }
                        Text(blendDescription(mode, options.exposureBlend), style = T.micro)
                    }
                    MultiframeMode.LUNAR, MultiframeMode.STARS -> {
                        Text("堆栈算法", style = T.micro)
                        ChoiceChips(AstroBlend.entries, options.astroBlend, label = {
                            when (it) {
                                AstroBlend.MEAN -> "均值"
                                AstroBlend.MEDIAN -> "中值"
                                AstroBlend.SIGMA_CLIP -> "Sigma 裁剪"
                            }
                        }) { onChange(options.copy(astroBlend = it)) }
                    }
                    MultiframeMode.FOCUS -> Text("自动融合各帧的清晰区域", style = T.micro)
                    MultiframeMode.PIXEL_SHIFT -> Text("对齐后合成，保持参考帧尺寸", style = T.micro)
                }
                Text(when (mode) {
                    MultiframeMode.PANORAMA -> "自动排序 · 保留完整画布 · 空白填黑 · JPG 质量 97%"
                    MultiframeMode.STARS -> "自动匹配星点与大位移 · JPG 质量 97%"
                    MultiframeMode.DOUBLE_EXPOSURE -> "第 1 张为主图 · 第 2 张居中对齐 · sRGB 直接混合 · JPG 质量 97%"
                    else -> "GPU 合成 · 原始分辨率 · JPG 质量 97%"
                }, style = T.micro)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                PbButton("返回", onClick = onBack)
                PbButton(confirm, kind = PbBtnKind.PRIMARY, onClick = onConfirm)
            }
        }
    }
}

@Composable
private fun <T> ChoiceChips(items: List<T>, selected: T, label: (T) -> String = { it.toString() }, onSelect: (T) -> Unit) {
    PbChips(items.mapIndexed { index, item -> ChipItem(index.toString(), label(item)) }, items.indexOf(selected).toString()) {
        onSelect(items[it.id.toInt()])
    }
}

private fun blendDescription(mode: MultiframeMode, blend: ExposureBlend): String = when (blend) {
    ExposureBlend.AVERAGE ->
        if (mode == MultiframeMode.DOUBLE_EXPOSURE) "两张等权平均，第 1 张与第 2 张各占 50%"
        else "自动均衡曝光后取平均，保留最多细节"
    ExposureBlend.LIGHTEN ->
        if (mode == MultiframeMode.DOUBLE_EXPOSURE) "每个像素取第 1 张与第 2 张中较亮的值"
        else "每个像素取最亮的一帧，适合夜景/星轨叠加"
    ExposureBlend.SCREEN -> "滤色叠加：亮部叠加变亮，暗部保留第 1 张，经典双重曝光效果"
    ExposureBlend.WEIGHTED_65_35 ->
        if (mode == MultiframeMode.DOUBLE_EXPOSURE) "第 1 张主图占 65%，第 2 张叠加占 35%"
        else "主图占 65%，其余帧共占 35%，突出主图同时保留叠加内容"
    ExposureBlend.MULTIPLY -> "正片叠底：两张都亮才亮，适合纹理/剪影叠加"
}

@Composable
private fun dialogBodyHeight(reserve: Int) = (LocalConfiguration.current.screenHeightDp - reserve).coerceIn(92, 380).dp

private fun mp(value: Long) = String.format(Locale.US, "%.2f MP", value / 1_000_000.0)
private fun gib(value: Long) = String.format(Locale.US, "%.2f", value / (1024.0 * 1024 * 1024))
private fun numberText(value: Double) = if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
