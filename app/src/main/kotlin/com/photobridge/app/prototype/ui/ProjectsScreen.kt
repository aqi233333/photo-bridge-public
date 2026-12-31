package com.photobridge.app.prototype.ui

import android.content.Intent
import android.provider.DocumentsContract
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.photobridge.app.prototype.data.PhotoLibrary
import com.photobridge.app.prototype.domain.Action
import com.photobridge.app.prototype.domain.AppState
import com.photobridge.app.prototype.domain.Project

@Composable
fun ProjectsScreen(store: Store) {
    val state = store.state
    val context = LocalContext.current
    val onOpenSourceDir: () -> Unit = {
        val uri = DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents",
            "primary:${PhotoLibrary.displayPath()}",
        )
        val base = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, DocumentsContract.Document.MIME_TYPE_DIR)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val opened = listOf("com.google.android.documentsui", "com.android.documentsui").any { pkg ->
            runCatching { context.startActivity(Intent(base).setPackage(pkg)) }.isSuccess
        }
        if (!opened) {
            runCatching { context.startActivity(base) }
                .onFailure { store.showToast("无法打开来源目录", ToastTone.WARN) }
        }
    }

    var confirmDelete by remember { mutableStateOf<Project?>(null) }
    var deleteTarget by remember { mutableStateOf<Project?>(null) }
    var linkTarget by remember { mutableStateOf<Project?>(null) }
    val pickLocalPhotos =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            val target = linkTarget
            linkTarget = null
            if (target != null) store.importLinkedPhotos(target, uris)
        }
    val deletePicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            val target = deleteTarget
            deleteTarget = null
            if (target == null) return@rememberLauncherForActivityResult
            if (uri == null) {
                store.showToast("未授权项目目录，项目未删除", ToastTone.WARN)
                return@rememberLauncherForActivityResult
            }
            if (store.linkProjectTree(uri, target.id)) store.deleteProject(target)
        }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val narrow = maxWidth < 620.dp
        Column(Modifier.fillMaxSize()) {
            ProjectsHeader(state, narrow, store)
            LazyVerticalGrid(
                columns = if (narrow) GridCells.Fixed(1) else GridCells.Fixed(4),
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(start = 28.dp, end = 28.dp, bottom = 28.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 2.dp)) {
                        Text("全部项目", style = T.sectionTitle)
                        Spacer(Modifier.height(5.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "来源：${PhotoLibrary.displayPath()}",
                                style = T.micro.copy(color = PB.Dim),
                            )
                            if (store.libraryLoading) {
                                Spacer(Modifier.width(8.dp))
                                Text("扫描中…", style = T.micro.copy(color = PB.Accent))
                            }
                            Spacer(Modifier.width(12.dp))
                            PbButton("打开", height = 28.dp, onClick = onOpenSourceDir)
                        }
                    }
                }
                item(key = "create-project") { CreateCard(store) }
                items(state.projects, key = { it.id }) { project ->
                    ProjectCard(
                        project,
                        store,
                        onDelete = { confirmDelete = project },
                        onAddLocal = {
                            linkTarget = project
                            pickLocalPhotos.launch(arrayOf("image/*"))
                        },
                    )
                }
            }
        }
    }

    val target = confirmDelete
    if (target != null) {
        PbDialog(onDismiss = { confirmDelete = null }) {
            Text("删除项目？", style = T.sectionTitle.copy(fontSize = 18.sp))
            Spacer(Modifier.height(8.dp))
            Text(
                "将删除内部存储「${PhotoLibrary.displayPath()}/${target.name}」整个文件夹及其中的照片与编辑配方，此操作无法撤销。",
                style = T.caption,
            )
            Spacer(Modifier.height(18.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PbButton(
                    if (store.projectSync) "删除项目" else "选择项目目录并删除",
                    Modifier.fillMaxWidth(),
                    kind = PbBtnKind.DANGER,
                ) {
                    confirmDelete = null
                    if (store.projectSync) {
                        store.deleteProject(target)
                    } else {
                        deleteTarget = target
                        deletePicker.launch(null)
                    }
                }
                PbButton("取消", Modifier.fillMaxWidth()) { confirmDelete = null }
            }
        }
    }
}

@Composable
private fun ProjectsHeader(state: AppState, narrow: Boolean, store: Store) {
    Row(
        Modifier.fillMaxWidth().padding(start = 28.dp, end = 22.dp, top = 22.dp, bottom = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Brush.verticalGradient(listOf(PB.Accent, PB.AccentPressed))),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "PB",
                style = androidx.compose.ui.text.TextStyle(
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = PB.OnAccent,
                ),
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text("PhotoBridge", style = T.pageTitle)
            Text("选择一个项目，直接进入编辑或拍摄", style = T.caption)
        }
        if (!narrow) {
            PbChip(
                if (state.camera.connected) "相机已连接 · ${state.camera.model}" else "相机未连接",
                dot = if (state.camera.connected) PB.Success else PB.Warning,
            )
            Spacer(Modifier.width(10.dp))
        }
        if (store.mediaAccess == MediaAccess.PARTIAL) {
            PbButton("重选照片", height = 32.dp) { store.requestPermission() }
            Spacer(Modifier.width(6.dp))
        }
        PbButton(
            if (store.libraryLoading) "扫描中…" else "刷新",
            icon = PBIcons.reset,
            height = 32.dp,
            enabled = !store.libraryLoading,
        ) { store.refreshLibrary() }
        Spacer(Modifier.width(6.dp))
        PbButton("设置", height = 32.dp) { store.dispatch(Action.OpenSettings) }
    }
}

@Composable
private fun ProjectCard(
    project: Project,
    store: Store,
    onDelete: () -> Unit,
    onAddLocal: () -> Unit,
) {
    val generation = store.coverGeneration
    var resolved by remember(project, generation) { mutableStateOf(project.cover) }
    var loading by remember(project, generation) { mutableStateOf(true) }
    LaunchedEffect(project, generation) {
        resolved = store.loadCover(project, generation)
        loading = false
    }
    val cover = resolved
    var menu by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)

    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(PB.Panel)
            .border(1.dp, PB.Line, shape)
            .clickable { store.dispatch(Action.OpenProject(project.id)) },
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.6f)) {
            if (cover != null) {
                PhotoImage(
                    src = cover.src,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    maxEdge = 640,
                )
            } else {
                Box(Modifier.fillMaxSize().background(PB.Panel2), contentAlignment = Alignment.Center) {
                    if (!loading) Text("空项目", style = T.caption)
                }
            }
            Box(Modifier.align(Alignment.TopEnd).padding(8.dp)) {
                Box(
                    Modifier
                        .size(30.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = 0.42f))
                        .clickable { menu = true },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("⋯", color = PB.Text, fontSize = 17.sp)
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("添加相机照片", style = T.control) },
                        leadingIcon = { Icon(PBIcons.camera, null, Modifier.size(16.dp), tint = PB.Muted) },
                        onClick = {
                            menu = false
                            store.openMtpGallery(project.id)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("添加本地照片", style = T.control) },
                        leadingIcon = { Icon(PBIcons.image, null, Modifier.size(16.dp), tint = PB.Muted) },
                        onClick = {
                            menu = false
                            onAddLocal()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("重命名", style = T.control) },
                        leadingIcon = { Icon(PBIcons.pencil, null, Modifier.size(16.dp), tint = PB.Muted) },
                        onClick = {
                            menu = false
                            store.showToast("只读模式：请在文件管理器中重命名项目文件夹")
                        },
                    )
                    HorizontalDivider(color = PB.Line)
                    DropdownMenuItem(
                        text = { Text("删除项目", style = T.control.copy(color = PB.Danger)) },
                        leadingIcon = { Icon(PBIcons.trash, null, Modifier.size(16.dp), tint = PB.Danger) },
                        onClick = {
                            menu = false
                            onDelete()
                        },
                    )
                }
            }
        }
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(project.name, style = T.body.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(3.dp))
            Text(
                cover?.name ?: if (loading) "读取封面中…" else "还没有照片，把照片放进「${PhotoLibrary.ORIGINALS_FOLDER}」后刷新",
                style = T.caption,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CreateCard(store: Store) {
    var draft by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    draft?.let { value ->
        val name = value.trim()
        val valid = PhotoLibrary.isValidProjectName(name)
        PbDialog(onDismiss = { draft = null }) {
            Text("新建项目", style = T.sectionTitle)
            Spacer(Modifier.height(16.dp))
            Text("文件夹名称", style = T.caption)
            Spacer(Modifier.height(6.dp))
            PbTextField(value, { draft = it.take(60) }, singleLine = true)
            Spacer(Modifier.height(8.dp))
            Text(if (valid) "同名文件夹会自动追加序号" else "请输入有效名称，避免特殊字符或首尾的点号", style = T.caption)
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                PbButton("取消") { draft = null }
                PbButton("创建", kind = PbBtnKind.PRIMARY, enabled = valid && !store.creatingProject) {
                    draft = null
                    store.createProject(name)
                }
            }
        }
    }
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(PB.Panel)
            .border(1.dp, PB.LineStrong, shape)
            .clickable(enabled = !store.creatingProject) { draft = java.time.LocalDate.now().toString() },
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1.6f).background(PB.Panel2),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(PB.Panel3),
                contentAlignment = Alignment.Center,
            ) {
                Icon(PBIcons.plus, null, Modifier.size(20.dp), tint = PB.Accent)
            }
        }
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text("新建项目", style = T.body.copy(fontWeight = FontWeight.SemiBold))
            Spacer(Modifier.height(3.dp))
            Text("点击命名项目文件夹", style = T.caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
