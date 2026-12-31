package com.photobridge.app.prototype.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.remember
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.photobridge.app.prototype.domain.Selectors
import com.photobridge.ptp.MtpPhoto
import kotlinx.coroutines.flow.distinctUntilChanged
import java.util.Locale

@Composable
fun MtpScreen(store: Store) {
    val state = store.state
    val project = Selectors.currentProject(state)
    BackHandler { store.closeMtpGallery() }
    LaunchedEffect(store, state.camera.connected, state.camera.model) {
        store.loadMtpPhotos(showPrompt = true)
    }
    val listState = store.mtpListState
    val progressive = store.mtpProgressiveStatus
    val importing = store.mtpImporting
    val selectedCount = store.mtpSelected.size
    val projectName = project?.name ?: "当前项目"

    BoxWithConstraints(Modifier.fillMaxSize().background(PB.Canvas)) {
        val columns = when {
            maxWidth < 560.dp -> 2
            maxWidth < 900.dp -> 3
            else -> 4
        }
        Column(Modifier.fillMaxSize()) {
            MtpHeader(
                store = store,
                connected = state.camera.connected,
                listState = listState,
                importing = importing,
                projectName = projectName,
            )
            Box(Modifier.fillMaxWidth().weight(1f)) {
                when (listState) {
                    MtpListState.Idle, MtpListState.Loading -> MtpLoading(
                        title = "正在读取相机照片…",
                        detail = "先加载最新日期目录，其余照片会陆续补齐",
                    )
                    is MtpListState.Unavailable -> MtpNotice(
                        title = listState.message,
                        detail = "请在相机菜单中将 USB 连接设为「MTP」，连接后点击重新检测。",
                    )
                    is MtpListState.Error -> MtpNotice(
                        title = "无法读取相机照片",
                        detail = listState.message,
                    )
                    is MtpListState.Ready -> {
                        if (listState.items.isEmpty()) {
                            MtpNotice(
                                title = "相机存储卡中没有可用照片",
                                detail = "请确认相机处于 MTP 模式且存储卡中有照片后刷新。",
                            )
                        } else {
                            MtpGrid(listState, store, columns, importing, progressive)
                        }
                    }
                }
            }
            if (listState is MtpListState.Ready && listState.items.isNotEmpty()) {
                MtpBottomBar(
                    projectName = projectName,
                    selectedCount = selectedCount,
                    importing = importing,
                    progress = store.mtpImportProgress,
                    onImport = { store.importSelectedMtpPhotos() },
                )
            }
        }
    }
}

@Composable
private fun MtpHeader(
    store: Store,
    connected: Boolean,
    listState: MtpListState,
    importing: Boolean,
    projectName: String,
) {
    val loading = listState is MtpListState.Loading || listState is MtpListState.Idle
    Row(
        Modifier.fillMaxWidth().padding(start = 20.dp, end = 22.dp, top = 18.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PbIconButton(
            PBIcons.back,
            onClick = { store.closeMtpGallery() },
            enabled = !importing,
            size = 40.dp,
            background = PB.Panel,
            tint = PB.Text,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text("添加相机照片", style = T.pageTitle.copy(fontSize = 23.sp))
            val subtitle = when {
                listState is MtpListState.Ready ->
                    "MTP · ${listState.deviceName} · 导入到「$projectName」"
                listState is MtpListState.Loading -> "正在读取日期目录与最新照片…"
                else -> "导入到项目「$projectName」"
            }
            Text(subtitle, style = T.caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (importing) {
            PbChip("正在导入", dot = PB.Accent)
            Spacer(Modifier.width(8.dp))
        } else {
            PbChip(
                if (connected) "相机已连接" else "相机未连接",
                dot = if (connected) PB.Success else PB.Warning,
            )
            Spacer(Modifier.width(8.dp))
        }
        PbButton(
            if (listState is MtpListState.Unavailable) "重新检测" else "刷新",
            icon = PBIcons.reset,
            height = 34.dp,
            enabled = !loading && !importing,
            onClick = { store.refreshMtp() },
        )
    }
    HorizontalDivider(color = PB.Line, thickness = 1.dp)
}

@Composable
private fun MtpLoading(
    title: String = "正在读取相机照片…",
    detail: String = "通过 MTP 对象属性读取文件列表",
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(PBIcons.camera, null, Modifier.size(34.dp), tint = PB.Dim)
            Spacer(Modifier.height(12.dp))
            Text(title, style = T.body)
            Spacer(Modifier.height(5.dp))
            Text(detail, style = T.caption)
        }
    }
}

@Composable
private fun MtpNotice(
    title: String,
    detail: String,
) {
    Box(Modifier.fillMaxSize().padding(28.dp), contentAlignment = Alignment.Center) {
        Column(
            Modifier
                .width(420.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(PB.Panel)
                .border(1.dp, PB.Line, RoundedCornerShape(16.dp))
                .padding(horizontal = 26.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier.size(54.dp).clip(CircleShape).background(PB.Warning.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(PBIcons.alert, null, Modifier.size(26.dp), tint = PB.Warning)
            }
            Spacer(Modifier.height(14.dp))
            Text(title, style = T.sectionTitle.copy(fontSize = 17.sp), textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text(detail, style = T.caption, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun MtpGrid(
    list: MtpListState.Ready,
    store: Store,
    columns: Int,
    importing: Boolean,
    progressive: String?,
) {
    val selected = store.mtpSelected
    val allSelected = list.items.isNotEmpty() && selected.containsAll(list.items.map { it.photo.handle })
    val handles = remember(list.items) { list.items.map { it.photo.handle } }
    val gridState = rememberLazyGridState()
    LaunchedEffect(gridState, handles, columns) {
        snapshotFlow {
            val visible = gridState.layoutInfo.visibleItemsInfo
            if (visible.isEmpty() || handles.isEmpty()) return@snapshotFlow emptyList<Long>()
            val first = visible.minOf { it.index }
            val last = visible.maxOf { it.index }
            val start = (first - columns).coerceAtLeast(0)
            val end = (last + columns).coerceAtMost(handles.lastIndex)
            (start..end).map { handles[it] }
        }.distinctUntilChanged().collect { window ->
            store.updateMtpWindow(window)
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 28.dp, end = 28.dp, top = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("全部照片", style = T.sectionTitle)
            Spacer(Modifier.width(10.dp))
            Text("${list.items.size} 张 · ${list.deviceName}", style = T.caption)
            if (progressive != null) {
                Spacer(Modifier.width(10.dp))
                Text(progressive, style = T.caption.copy(color = PB.Accent), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.weight(1f))
            if (selected.isNotEmpty()) {
                Text("已选 ${selected.size} 张", style = T.caption.copy(color = PB.Accent))
                Spacer(Modifier.width(12.dp))
            }
            PbButton(
                if (allSelected) "取消全选" else "全选",
                height = 30.dp,
                enabled = !importing,
                onClick = { store.toggleMtpSelectAll() },
            )
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(start = 28.dp, end = 28.dp, bottom = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            items(list.items, key = { it.photo.handle }) { item ->
                MtpCard(
                    item = item,
                    selected = item.photo.handle in selected,
                    enabled = !importing,
                    onToggle = { store.toggleMtpSelection(item.photo.handle) },
                )
            }
        }
    }
}

@Composable
private fun MtpCard(
    item: MtpItemUi,
    selected: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
) {
    val photo = item.photo
    val shape = RoundedCornerShape(13.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(PB.Panel)
            .border(
                width = if (selected) 2.dp else 1.dp,
                color = if (selected) PB.Accent else PB.Line,
                shape = shape,
            )
            .clickable(enabled = enabled, onClick = onToggle),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.32f).background(PB.Panel2)) {
            val thumb = item.thumb
            if (thumb != null) {
                Image(
                    bitmap = thumb.asImageBitmap(),
                    contentDescription = photo.name,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        if (item.thumbFailed) PBIcons.alert else PBIcons.image,
                        contentDescription = null,
                        modifier = Modifier.size(28.dp),
                        tint = PB.Dim,
                    )
                }
            }
            if (photo.isRaw) {
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color.Black.copy(alpha = 0.62f))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    Text("RAW", style = T.micro.copy(color = Color.White, fontWeight = FontWeight.SemiBold))
                }
            }
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp)
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(if (selected) PB.Accent else Color.Black.copy(alpha = 0.46f))
                    .border(1.dp, if (selected) PB.Accent else Color.White.copy(alpha = 0.6f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Text("✓", style = T.caption.copy(color = PB.OnAccent, fontWeight = FontWeight.Bold, fontSize = 13.sp))
                }
            }
        }
        Column(Modifier.padding(horizontal = 10.dp, vertical = 9.dp)) {
            Text(
                photo.name,
                style = T.control.copy(fontWeight = FontWeight.Medium),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(3.dp))
            Text(
                if (!item.infoLoaded) "读取信息…" else mtpMetaText(photo).ifBlank { "—" },
                style = T.micro,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MtpBottomBar(
    projectName: String,
    selectedCount: Int,
    importing: Boolean,
    progress: MtpImportProgress?,
    onImport: () -> Unit,
) {
    HorizontalDivider(color = PB.Line, thickness = 1.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .background(PB.Panel)
            .padding(horizontal = 28.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            if (importing && progress != null) {
                Text(
                    "正在导入 ${progress.done}/${progress.total} · ${progress.currentName}",
                    style = T.caption.copy(color = PB.Text),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(7.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(PB.Panel2),
                ) {
                    val fraction = if (progress.total <= 0) 0f
                    else (progress.done.toFloat() / progress.total).coerceIn(0f, 1f)
                    if (fraction > 0f) {
                        Box(
                            Modifier
                                .fillMaxWidth(fraction)
                                .fillMaxHeight()
                                .background(PB.Accent),
                        )
                    }
                }
            } else {
                Text(
                    if (selectedCount == 0) "请选择要导入的照片" else "已选 $selectedCount 张照片",
                    style = T.caption,
                )
                Spacer(Modifier.height(3.dp))
                Text("照片将复制到项目「$projectName」的原片目录", style = T.micro)
            }
        }
        Spacer(Modifier.width(18.dp))
        PbButton(
            if (importing) "导入中…" else "导入到「$projectName」",
            icon = PBIcons.download,
            kind = PbBtnKind.PRIMARY,
            enabled = selectedCount > 0 && !importing,
            height = 42.dp,
            onClick = onImport,
        )
    }
}

private fun mtpMetaText(photo: MtpPhoto): String {
    val parts = ArrayList<String>(3)
    if (photo.width > 0 && photo.height > 0) parts += "${photo.width}×${photo.height}"
    parts += formatMtpSize(photo.size)
    val date = mtpDateText(photo.createdAt)
    if (date.isNotBlank()) parts += date
    return parts.joinToString(" · ")
}

private fun mtpDateText(raw: String): String {
    val text = raw.trim()
    val compact = Regex("^(\\d{4})(\\d{2})(\\d{2})[T ](\\d{2})(\\d{2}).*").matchEntire(text)
    if (compact != null) {
        val g = compact.groupValues
        return "${g[1]}-${g[2]}-${g[3]} ${g[4]}:${g[5]}"
    }
    if (text.length < 10) return text
    val date = text.take(10).replace(':', '-')
    return if (text.length >= 16) "$date ${text.substring(11, 16)}" else date
}

private fun formatMtpSize(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f GB", bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
    bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}
