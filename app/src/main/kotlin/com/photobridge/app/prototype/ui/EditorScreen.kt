package com.photobridge.app.prototype.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.animation.core.tween
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.photobridge.app.prototype.data.FrameLayout
import com.photobridge.app.prototype.data.LutPreview
import com.photobridge.app.prototype.data.RecipeCodec
import com.photobridge.app.prototype.domain.Action
import com.photobridge.app.prototype.domain.AdjustKey
import com.photobridge.app.prototype.domain.ColorCast
import com.photobridge.app.prototype.domain.CropRect
import com.photobridge.app.prototype.domain.DeGrey
import com.photobridge.app.prototype.domain.DeGreyAnalysis
import com.photobridge.app.prototype.domain.Page
import com.photobridge.app.prototype.domain.Photo
import com.photobridge.app.prototype.domain.Recipe
import com.photobridge.app.prototype.domain.SaveStatus
import com.photobridge.app.prototype.domain.Selectors
import com.photobridge.app.prototype.domain.ShapeParam
import com.photobridge.app.prototype.domain.SkinParam
import com.photobridge.app.prototype.domain.ToneCurves
import com.photobridge.app.prototype.domain.Tool
import com.photobridge.app.prototype.domain.UiState
import com.photobridge.app.prototype.domain.isRaw
import com.photobridge.app.prototype.domain.valueOf
import com.photobridge.core.model.KelvinTintWhitePoint
import com.photobridge.core.model.LutAsset
import com.photobridge.core.model.LutCodec
import com.photobridge.core.model.PortraitAnalysisData
import com.photobridge.core.model.PortraitCodec
import com.photobridge.core.model.PortraitShapeCodec
import com.photobridge.core.model.ToneCurve
import com.photobridge.core.model.ViewportSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import com.photobridge.core.model.dcp.DcpReference
import kotlinx.coroutines.CancellationException

@Composable
fun EditorScreen(store: Store) {
    val state = store.state
    val project = Selectors.currentProject(state) ?: return
    val photo = Selectors.currentPhoto(state)
    val photos = Selectors.photosOf(state, project.id)

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val stacked = maxWidth < 880.dp
        val compact = maxWidth < 820.dp
        val narrow = maxWidth < 620.dp
        Column(Modifier.fillMaxSize()) {
            EditorTopBar(state.page, project.name, photo, compact, narrow, store)
            if (photo == null) {
                EmptyEditor(Modifier.weight(1f), store)
            } else {
                if (stacked) {
                    Column(Modifier.weight(1f)) {
                        Stage(photo, state.ui, Modifier.fillMaxWidth().weight(0.52f), store)
                        if (state.ui.panelOpen) {
                            ToolPanel(photo, state.ui, Modifier.fillMaxWidth().weight(0.48f), store)
                        } else {
                            PanelRail(Modifier.fillMaxWidth().height(44.dp), store, horizontal = true)
                        }
                        ThumbStrip(state, photos, store)
                    }
                } else {
                    Row(Modifier.weight(1f)) {
                        Column(Modifier.weight(1f).fillMaxHeight()) {
                            Stage(photo, state.ui, Modifier.weight(1f).fillMaxWidth(), store)
                            ThumbStrip(state, photos, store)
                        }
                        if (state.ui.panelOpen) {
                            ToolPanel(
                                photo,
                                state.ui,
                                Modifier.width(340.dp).fillMaxHeight(),
                                store,
                            )
                        } else {
                            PanelRail(
                                Modifier.width(46.dp).fillMaxHeight(),
                                store,
                                horizontal = false,
                            )
                        }
                    }
                }
            }
        }
        if (state.ui.exportOpen && photo != null) {
            ExportSheet(photo, store)
        }
        if (state.ui.previewResOpen && photo != null) {
            PreviewResSheet(store)
        }
    }
}

@Composable
private fun DcpMenu(photo: Photo, store: Store) {
    var expanded by remember(photo.id) { mutableStateOf(false) }
    val selected = store.rawDevelopSpec()?.profile
    Box {
        PbButton(
            "DCP",
            height = 26.dp,
            trailingIcon = PBIcons.chevronDown,
        ) {
            if (store.state.ui.crop.active) store.dispatch(Action.CropCancel)
            expanded = true
        }
        if (expanded) {
            val profiles by produceState<Result<List<DcpReference>>?>(null, photo.id, photo.src, store.dcpRevision) {
                value = try {
                    Result.success(store.dcpProfiles(photo))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Result.failure(error)
                }
            }
            DropdownMenu(expanded = true, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(
                    text = { Text(if (selected == null) "✓ 默认显影（LibRaw）" else "默认显影（LibRaw）") },
                    onClick = {
                        expanded = false
                        store.selectDcp(photo.id, null)
                    },
                )
                val options = profiles?.getOrNull().orEmpty()
                if (options.isEmpty()) {
                    val message = when {
                        profiles == null -> "正在读取相机配置…"
                        profiles?.isFailure == true -> "无法读取 RAW 的相机配置"
                        else -> "暂无与此相机匹配的 DCP"
                    }
                    DropdownMenuItem(text = { Text(message) }, enabled = false, onClick = {})
                }
                for (profile in options) {
                    DropdownMenuItem(
                        text = { Text(if (profile.versionId == selected?.versionId) "✓ ${profile.name}" else profile.name) },
                        onClick = {
                            expanded = false
                            store.selectDcp(photo.id, profile)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun EditorTopBar(
    page: Page,
    projectName: String,
    photo: Photo?,
    compact: Boolean,
    narrow: Boolean,
    store: Store,
) {
    Column(Modifier.fillMaxWidth().background(PB.Panel)) {
        Row(
            Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PbIconButton(
                PBIcons.back,
                onClick = { store.dispatch(Action.BackToProjects) },
                size = 28.dp,
                iconSize = 15.dp,
            )
            Spacer(Modifier.width(4.dp))
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f, fill = false)) {
                    Text(
                        projectName,
                        style = T.control.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        photo?.name ?: "还没有照片",
                        style = T.micro,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (photo?.isRaw == true) {
                    Spacer(Modifier.width(8.dp))
                    DcpMenu(photo, store)
                    Spacer(Modifier.width(6.dp))
                }
            }
            if (photo != null && !narrow) {
                SaveBadge(photo.save)
                Spacer(Modifier.width(6.dp))
            }
            PbIconButton(
                PBIcons.undo,
                onClick = { store.dispatch(Action.Undo) },
                enabled = photo != null && photo.past.isNotEmpty(),
                size = 28.dp,
                iconSize = 15.dp,
            )
            PbIconButton(
                PBIcons.redo,
                onClick = { store.dispatch(Action.Redo) },
                enabled = photo != null && photo.future.isNotEmpty(),
                size = 28.dp,
                iconSize = 15.dp,
            )
            Spacer(Modifier.width(4.dp))
            PreviewResPill(store.state.ui, compact, store)
            Spacer(Modifier.width(4.dp))
            HoldCompareButton(compact, enabled = photo != null, store = store)
            Spacer(Modifier.width(4.dp))
            PbButton(
                "重置全部",
                icon = PBIcons.reset,
                iconOnly = compact,
                height = 26.dp,
                enabled = photo != null,
            ) { store.dispatch(Action.ResetAll) }
            Spacer(Modifier.width(4.dp))
            PbButton(
                "实时取景",
                icon = PBIcons.camera,
                iconOnly = compact,
                height = 26.dp,
            ) { store.dispatch(Action.GoLive) }
            Spacer(Modifier.width(4.dp))
            PbButton(
                "导出",
                icon = PBIcons.download,
                kind = PbBtnKind.PRIMARY,
                iconOnly = compact,
                height = 26.dp,
                enabled = photo != null && photo.save == SaveStatus.SAVED,
            ) { store.dispatch(Action.ToggleExportSheet(true)) }
        }
        HorizontalDivider(color = PB.Line, thickness = 1.dp)
    }
}

@Composable
private fun HoldCompareButton(compact: Boolean, enabled: Boolean, store: Store) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier
            .height(26.dp)
            .clip(shape)
            .border(1.dp, PB.Line, shape)
            .pointerInput(enabled) {
                if (enabled) {
                    detectTapGestures(
                        onPress = {
                            store.dispatch(Action.SetCompare(true))
                            tryAwaitRelease()
                            store.dispatch(Action.SetCompare(false))
                        },
                    )
                }
            }
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            PBIcons.eye,
            contentDescription = null,
            modifier = Modifier.size(13.dp),
            tint = if (enabled) PB.Muted else PB.Dim,
        )
        if (!compact) {
            Spacer(Modifier.width(5.dp))
            Text("按住对比", style = T.micro.copy(color = if (enabled) PB.Muted else PB.Dim))
        }
    }
}

@Composable
private fun Stage(
    photo: Photo,
    ui: UiState,
    modifier: Modifier,
    store: Store,
) {
    Box(modifier.background(PB.Canvas)) {
        CanvasFrame(photo, ui, store, Modifier.fillMaxSize().padding(18.dp))
        if (!ui.histogramDocked) {
            HistogramCard(
                ui,
                store,
                floating = true,
                modifier = Modifier.align(Alignment.TopStart).padding(18.dp),
            )
        }
        if (store.previewRendering) {
            PreviewStatus("渲染中…", Modifier.align(Alignment.BottomStart).padding(18.dp))
        }
        store.previewError?.let { error ->
            PreviewStatus(error, Modifier.align(Alignment.BottomStart).padding(18.dp))
        }
    }
}

@Composable
private fun PreviewStatus(text: String, modifier: Modifier) {
    Text(
        text,
        modifier =
            modifier
                .clip(CircleShape)
                .background(PB.Panel.copy(alpha = 0.92f))
                .border(1.dp, PB.Line, CircleShape)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        style = T.micro.copy(color = PB.Text),
    )
}

@Composable
private fun PreviewResPill(ui: UiState, compact: Boolean, store: Store) {
    val portrait = RecipeCodec.hasEnabledPortrait(Selectors.currentPhoto(store.state)?.recipe?.document)
    val value = if (portrait) RecipeCodec.PORTRAIT_MAX_SIDE.toString() else when (ui.previewRes) {
        "full" -> "原始"
        "custom" -> ui.previewCustom.ifBlank { "自定义" }
        else -> ui.previewRes
    }
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier
            .height(26.dp)
            .clip(shape)
            .border(1.dp, PB.Line, shape)
            .clickable(enabled = !portrait) { store.dispatch(Action.TogglePreviewSheet(true)) }
            .padding(horizontal = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(PBIcons.image, null, Modifier.size(13.dp), tint = PB.Muted)
        Spacer(Modifier.width(5.dp))
        Text(
            if (compact) value else "预览 · $value",
            style = T.micro.copy(color = PB.Muted),
        )
    }
}

@Composable
private fun CanvasFrame(photo: Photo, ui: UiState, store: Store, modifier: Modifier) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val cropActive = ui.crop.active
        val editFrame = store.previewFrame?.takeIf { store.previewPhotoId == photo.id }
        val compareFrame =
            store.compareFrame?.takeIf { ui.compare && store.comparePhotoId == photo.id }
        val frame = compareFrame ?: editFrame
        val fallback = if (frame == null && store.previewPhotoId == photo.id && store.previewError != null) {
            rememberPhotoImage(photo.src, 1600)
        } else null
        val image = frame?.bitmap?.asImageBitmap() ?: fallback ?: return@BoxWithConstraints
        val showingOriginal = ui.compare && compareFrame != null
        val debugAnalysis =
            remember(photo.id, store.debugPortraitOverlay) {
                if (store.debugPortraitOverlay) store.portraitDebugData(photo) else null
            }
        val watermark = photo.recipe.watermark
        val framed = frame?.bitmap?.takeIf { !ui.compare && !cropActive && debugAnalysis == null && watermark.active }
        val imageWidth = image.width
        val imageHeight = image.height
        val layout = if (framed != null) FrameLayout.calculate(imageWidth, imageHeight, watermark.template, watermark.settings) else null
        val frameW = layout?.width ?: imageWidth
        val frameH = layout?.height ?: imageHeight
        val ar = if (frameW > 0 && frameH > 0) frameW.toFloat() / frameH.toFloat() else 4f / 3f
        var w = maxWidth
        var h = w / ar
        if (h > maxHeight) {
            h = maxHeight
            w = h * ar
        }
        var viewZoom by remember(photo.id) { mutableFloatStateOf(1f) }
        var viewOffset by remember(photo.id) { mutableStateOf(Offset.Zero) }
        Box(
            Modifier
                .fillMaxSize()
                .clipToBounds()
                .pointerInput(photo.id, cropActive) {
                    if (cropActive) return@pointerInput
                    detectTransformGestures { _, pan, zoomChange, _ ->
                        viewZoom = (viewZoom * zoomChange).coerceIn(0.5f, 4f)
                        val z = viewZoom * (ui.zoom / 100f)
                        val maxX = abs(z - 1f) * size.width / 2f
                        val maxY = abs(z - 1f) * size.height / 2f
                        viewOffset = Offset(
                            (viewOffset.x + pan.x).coerceIn(-maxX, maxX),
                            (viewOffset.y + pan.y).coerceIn(-maxY, maxY),
                        )
                    }
                },
        ) {
            Box(
                Modifier
                    .align(Alignment.Center)
                    .size(w, h)
                    .clip(RoundedCornerShape(3.dp))
                    .background(Color.Black),
            )
            val zoomTotal = ui.zoom / 100f * (if (cropActive) 1f else viewZoom)
            Box(
                Modifier
                    .align(Alignment.Center)
                    .size(w, h)
                    .graphicsLayer {
                        scaleX = zoomTotal
                        scaleY = zoomTotal
                        translationX = if (cropActive) 0f else viewOffset.x
                        translationY = if (cropActive) 0f else viewOffset.y
                    }
                    .clip(if (zoomTotal <= 1.001f) RoundedCornerShape(3.dp) else RectangleShape),
            ) {
                if (framed != null) {
                    FramePresentation(photo, framed, store, Modifier.fillMaxSize())
                } else {
                    Image(
                        bitmap = image,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                }
                if (debugAnalysis != null) {
                    val debugViewport =
                        when {
                            showingOriginal || frame == null -> ViewportSpec()
                            cropActive -> RecipeCodec.committedViewport(photo.recipe).uncropped()
                            else -> RecipeCodec.committedViewport(photo.recipe)
                        }
                    PortraitDebugOverlay(debugAnalysis, debugViewport, Modifier.fillMaxSize())
                }
            }
            Box(Modifier.align(Alignment.Center).size(w, h)) {
                if (ui.compare) {
                    Box(
                        Modifier
                            .align(Alignment.TopStart)
                            .padding(start = 12.dp, top = 10.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.55f))
                            .padding(horizontal = 10.dp, vertical = 3.dp),
                    ) {
                        Text("原片", style = T.micro.copy(color = PB.Text))
                    }
                }
                if (cropActive && ui.crop.rect != null) {
                    CropOverlay(ui, store)
                }
            }
        }
    }
}

private val DEFAULT_CROP = CropRect(0.07f, 0.07f, 0.86f, 0.86f)

private fun moveCrop(r: CropRect, dx: Float, dy: Float): CropRect = r.copy(
    x = (r.x + dx).coerceIn(0f, 1f - r.w),
    y = (r.y + dy).coerceIn(0f, 1f - r.h),
)

private fun resizeCrop(r: CropRect, mode: String, dx: Float, dy: Float, locked: Boolean): CropRect {
    var l = r.x
    var t = r.y
    var rt = r.x + r.w
    var b = r.y + r.h
    when (mode) {
        "tl" -> { l += dx; t += dy }
        "tr" -> { rt += dx; t += dy }
        "bl" -> { l += dx; b += dy }
        "br" -> { rt += dx; b += dy }
    }
    val minS = 0.08f
    if (locked) {
        val ratio = r.h / r.w
        var nw = (rt - l).coerceAtLeast(minS)
        var nh = nw * ratio
        when (mode) {
            "tl" -> { l = rt - nw; t = b - nh }
            "tr" -> { rt = l + nw; t = b - nh }
            "bl" -> { l = rt - nw; b = t + nh }
            else -> { rt = l + nw; b = t + nh }
        }
        if (l < 0f) { l = 0f; nw = rt - l; nh = nw * ratio; t = b - nh }
        if (t < 0f) { t = 0f; nh = b - t; nw = nh / ratio; l = rt - nw }
        if (rt > 1f) { rt = 1f; nw = rt - l; nh = nw * ratio; t = b - nh }
        if (b > 1f) { b = 1f; nh = b - t; nw = nh / ratio; l = rt - nw }
        if (l < 0f || t < 0f) return r
    } else {
        l = l.coerceIn(0f, rt - minS)
        t = t.coerceIn(0f, b - minS)
        rt = rt.coerceIn(l + minS, 1f)
        b = b.coerceIn(t + minS, 1f)
    }
    return CropRect(l, t, rt - l, b - t)
}

@Composable
private fun CropOverlay(ui: UiState, store: Store) {
    val latestRect by rememberUpdatedState(ui.crop.rect)
    val latestRatio by rememberUpdatedState(ui.crop.ratio)
    var dragRect by remember { mutableStateOf<CropRect?>(null) }
    var mode by remember { mutableStateOf("") }
    Canvas(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                val handle = 30.dp.toPx()
                fun hit(p: Offset, r: CropRect): String {
                    val l = r.x * size.width
                    val t = r.y * size.height
                    val rr = (r.x + r.w) * size.width
                    val b = (r.y + r.h) * size.height
                    fun near(px: Float, py: Float) = (p - Offset(px, py)).getDistance() <= handle
                    return when {
                        near(l, t) -> "tl"
                        near(rr, t) -> "tr"
                        near(l, b) -> "bl"
                        near(rr, b) -> "br"
                        p.x in l..rr && p.y in t..b -> "move"
                        else -> ""
                    }
                }
                detectDragGestures(
                    onDragStart = { offset ->
                        val r = latestRect ?: DEFAULT_CROP
                        mode = hit(offset, r)
                        dragRect = r
                    },
                    onDragEnd = {
                        dragRect = null
                        mode = ""
                    },
                    onDragCancel = {
                        dragRect = null
                        mode = ""
                    },
                ) { change, delta ->
                    change.consume()
                    val r = dragRect ?: return@detectDragGestures
                    if (mode.isEmpty()) return@detectDragGestures
                    val dx = delta.x / size.width
                    val dy = delta.y / size.height
                    val next = if (mode == "move") moveCrop(r, dx, dy)
                    else resizeCrop(r, mode, dx, dy, latestRatio != "free")
                    dragRect = next
                    store.dispatch(Action.CropSet(next))
                }
            },
    ) {
        val r = dragRect ?: ui.crop.rect ?: DEFAULT_CROP
        val left = size.width * r.x
        val top = size.height * r.y
        val bw = size.width * r.w
        val bh = size.height * r.h
        val dim = Color.Black.copy(alpha = 0.55f)
        drawRect(dim, Offset.Zero, Size(size.width, top))
        drawRect(dim, Offset(0f, top + bh), Size(size.width, size.height - top - bh))
        drawRect(dim, Offset(0f, top), Size(left, bh))
        drawRect(dim, Offset(left + bw, top), Size(size.width - left - bw, bh))
        drawRect(
            Color.White.copy(alpha = 0.9f),
            Offset(left, top),
            Size(bw, bh),
            style = Stroke(width = 1.5f),
        )
        val line = Color.White.copy(alpha = 0.5f)
        for (i in 1..2) {
            val x = left + bw * i / 3f
            val y = top + bh * i / 3f
            drawLine(line, Offset(x, top), Offset(x, top + bh), strokeWidth = 1f)
            drawLine(line, Offset(left, y), Offset(left + bw, y), strokeWidth = 1f)
        }
        val hs = 9.dp.toPx()
        listOf(
            Offset(left, top), Offset(left + bw, top),
            Offset(left, top + bh), Offset(left + bw, top + bh),
        ).forEach { p ->
            drawRect(Color.White, Offset(p.x - hs / 2, p.y - hs / 2), Size(hs, hs))
        }
    }
}

private class HistogramData(
    val l: IntArray,
    val bands: Array<IntArray>,
    val r: IntArray,
    val g: IntArray,
    val b: IntArray,
    val analysis: DeGreyAnalysis,
) {
    fun channel(channel: Int): IntArray = when (channel) {
        0 -> r
        1 -> g
        2 -> b
        else -> l
    }
}

private val HSL_HUES = intArrayOf(0, 30, 60, 120, 180, 240, 280, 320)

private fun hueBand(rr: Int, gg: Int, bb: Int): Int? {
    val max = maxOf(rr, gg, bb)
    val delta = max - minOf(rr, gg, bb)
    if (max < 24 || delta * 20 < max * 3) return null
    val hue = when (max) {
        rr -> (60f * (gg - bb) / delta + 360f) % 360f
        gg -> 60f * (bb - rr) / delta + 120f
        else -> 60f * (rr - gg) / delta + 240f
    }
    var best = 0
    var bestDist = 360f
    for (i in HSL_HUES.indices) {
        var d = hue - HSL_HUES[i]
        if (d < 0f) d = -d
        if (d > 180f) d = 360f - d
        if (d < bestDist) {
            bestDist = d
            best = i
        }
    }
    return best
}

private fun computeHistogram(bitmap: Bitmap): HistogramData {
    val width = bitmap.width
    val height = bitmap.height
    val step = max(1, sqrt((width.toDouble() * height / 200_000.0)).toInt())
    val l = IntArray(64)
    val rHist = IntArray(64)
    val gHist = IntArray(64)
    val bHist = IntArray(64)
    val bands = Array(HSL_HUES.size) { IntArray(64) }
    val shadowSums = DoubleArray(3)
    val highlightSums = DoubleArray(3)
    var shadowCount = 0
    var highlightCount = 0
    val row = IntArray(width)
    var total = 0
    var y = 0
    while (y < height) {
        bitmap.getPixels(row, 0, width, 0, y, width, 1)
        var x = 0
        while (x < width) {
            val p = row[x]
            val rr = (p shr 16) and 0xFF
            val gg = (p shr 8) and 0xFF
            val bb = p and 0xFF
            val bucket = (rr * 54 + gg * 183 + bb * 19) shr 10
            l[bucket]++
            rHist[rr shr 2]++
            gHist[gg shr 2]++
            bHist[bb shr 2]++
            hueBand(rr, gg, bb)?.let { bands[it][bucket]++ }
            val rf = rr / 255f
            val gf = gg / 255f
            val bf = bb / 255f
            val luma = rf * 0.2126f + gf * 0.7152f + bf * 0.0722f
            if (DeGrey.isShadowSample(luma)) {
                shadowSums[0] += rf
                shadowSums[1] += gf
                shadowSums[2] += bf
                shadowCount++
            } else if (DeGrey.isHighlightSample(luma)) {
                highlightSums[0] += rf
                highlightSums[1] += gf
                highlightSums[2] += bf
                highlightCount++
            }
            total++
            x += step
        }
        y += step
    }
    val (black, white) = DeGrey.toneLimits(l, total)
    val analysis = DeGreyAnalysis(
        blackPoint = black,
        whitePoint = white,
        shadow = ColorCast.from(shadowSums, shadowCount),
        highlight = ColorCast.from(highlightSums, highlightCount),
    )
    return HistogramData(l, bands, rHist, gHist, bHist, analysis)
}

@Composable
private fun rememberHistogram(store: Store): HistogramData? {
    val frame = store.previewFrame
    var histogram by remember(store.previewPhotoId) { mutableStateOf<HistogramData?>(null) }
    LaunchedEffect(frame) {
        val bitmap = frame?.bitmap ?: return@LaunchedEffect
        histogram = withContext(Dispatchers.Default) { computeHistogram(bitmap) }
    }
    return histogram
}

private val HISTOGRAM_TABS = listOf("亮度", "R", "G", "B")
private val HISTOGRAM_COLORS =
    listOf(PB.Accent, Color(0xFFFF6B6B), Color(0xFF58D68D), Color(0xFF5B9BFF))

@Composable
private fun HistogramActionButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(7.dp)
    Box(
        Modifier
            .height(24.dp)
            .clip(shape)
            .background(PB.Panel2)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = T.micro.copy(
                fontSize = 10.5.sp,
                color = if (enabled) PB.Text else PB.Dim,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun HistogramCard(ui: UiState, store: Store, floating: Boolean, modifier: Modifier) {
    val histogram = rememberHistogram(store)
    val photo = Selectors.currentPhoto(store.state)
    var channelTab by remember(photo?.id) { mutableIntStateOf(0) }
    val channel = channelTab - 1
    val selectedCurve =
        if (photo == null) {
            null
        } else if (channel < 0) {
            photo.recipe.toneCurve
        } else {
            photo.recipe.channelCurve(channel)
        }
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier
            .then(if (floating) Modifier.width(228.dp) else Modifier.fillMaxWidth())
            .clip(shape)
            .background(PB.Panel.copy(alpha = 0.92f))
            .border(1.dp, PB.Line, shape)
            .padding(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            PbIconButton(
                if (ui.histogramOpen) PBIcons.minus else PBIcons.histogram,
                onClick = { store.dispatch(Action.ToggleHistogram) },
                size = 24.dp,
                iconSize = 14.dp,
                modifier = Modifier.padding(start = 2.dp),
            )
            if (ui.histogramOpen) {
                Spacer(Modifier.width(3.dp))
                val analysis = histogram?.analysis
                val actionsEnabled = photo != null && !store.previewRendering
                HistogramActionButton(
                    "一键去灰",
                    enabled = actionsEnabled && analysis != null && analysis.usable && analysis.toneStretch,
                ) {
                    if (photo != null && analysis != null) applyDeGrey(store, photo, analysis)
                }
                Spacer(Modifier.width(4.dp))
                HistogramActionButton(
                    "一键去色偏",
                    enabled = actionsEnabled && analysis != null && analysis.hasCast,
                ) {
                    if (photo != null && analysis != null) applyColorCast(store, photo, analysis)
                }
            }
            Spacer(Modifier.weight(1f))
            if (ui.histogramOpen && photo != null && selectedCurve != null &&
                selectedCurve != ToneCurve.IDENTITY
            ) {
                PbIconButton(
                    PBIcons.reset,
                    onClick = { resetToneCurve(store, photo, channel) },
                    size = 24.dp,
                    iconSize = 12.dp,
                )
            }
            PbIconButton(
                if (floating) PBIcons.chevronRight else PBIcons.chevronLeft,
                onClick = { store.dispatch(Action.ToggleHistogramDock) },
                size = 24.dp,
                iconSize = 13.dp,
                modifier = Modifier.padding(end = 2.dp),
            )
        }
        if (ui.histogramOpen) {
            PbSegmented(
                HISTOGRAM_TABS,
                channelTab,
                Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 4.dp),
            ) { channelTab = it }
            val plotModifier =
                Modifier
                    .then(if (floating) Modifier.width(216.dp) else Modifier.fillMaxWidth())
                    .height(96.dp)
                    .padding(horizontal = 4.dp, vertical = 6.dp)
            val data = histogram
            if (data == null) {
                Box(plotModifier, contentAlignment = Alignment.Center) {
                    Text(
                        if (store.previewRendering) "统计中…" else "暂无预览",
                        style = T.micro,
                    )
                }
            } else if (photo != null) {
                ToneCurveHistogram(
                    photo,
                    data.channel(channel),
                    store,
                    plotModifier,
                    channel = channel,
                    color = HISTOGRAM_COLORS[channelTab],
                )
            }
        }
    }
}

private fun applyDeGrey(store: Store, photo: Photo, analysis: DeGreyAnalysis) {
    val current = Selectors.currentPhoto(store.state)
    if (current == null || current.id != photo.id) return
    val base = current.recipe
    val next = DeGrey.applyTone(base, analysis)
    if (next == base) {
        store.showToast("暗部与亮部已在两端", ToastTone.INFO)
    } else {
        store.dispatch(Action.ApplyRecipe(photo.id, next, base))
        store.showToast(
            "已一键去灰：黑场 %.2f / 白场 %.2f".format(
                Locale.US,
                next.blackPoint,
                next.whitePoint,
            ),
            ToastTone.OK,
        )
    }
}

private fun applyColorCast(store: Store, photo: Photo, analysis: DeGreyAnalysis) {
    val current = Selectors.currentPhoto(store.state)
    if (current == null || current.id != photo.id) return
    val base = current.recipe
    val next = DeGrey.applyCast(base, analysis)
    if (next == base) {
        store.showToast("暗部与高光已接近中性", ToastTone.INFO)
    } else {
        store.dispatch(Action.ApplyRecipe(photo.id, next, base))
        val regions = buildList {
            if (analysis.shadow?.neutral == false) add("暗部")
            if (analysis.highlight?.neutral == false) add("高光")
        }
        store.showToast("已一键去除${regions.joinToString("与")}色偏", ToastTone.OK)
    }
}


@Composable
private fun EmptyEditor(modifier: Modifier, store: Store) {
    Column(
        modifier.fillMaxWidth().background(PB.Canvas),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.size(58.dp).clip(RoundedCornerShape(16.dp)).background(PB.Panel2),
            contentAlignment = Alignment.Center,
        ) {
            Icon(PBIcons.image, null, Modifier.size(26.dp), tint = PB.Muted)
        }
        Spacer(Modifier.height(16.dp))
        Text(if (store.libraryLoading) "正在刷新照片…" else "这个项目还没有照片", style = T.sectionTitle)
        Spacer(Modifier.height(6.dp))
        Text("可用顶部相机按钮拍摄，或从项目菜单添加照片。", style = T.caption)
    }
}


private val TOOL_TABS = listOf(
    Tool.PRESET to "预设",
    Tool.ADJUST to "调整",
    Tool.PORTRAIT to "人像",
    Tool.STYLE to "滤镜",
    Tool.FRAME to "画框水印",
    Tool.CROP to "裁剪旋转",
    Tool.EXPERIMENT to "实验",
)

private const val BUILTIN_FILTER_SECTION = "内置滤镜"

internal fun firstSectionOf(tool: Tool, portraitTab: String): String? = when (tool) {
    Tool.PRESET -> "预设库"
    Tool.ADJUST -> "光线"
    Tool.STYLE -> BUILTIN_FILTER_SECTION
    Tool.PORTRAIT -> if (portraitTab == "shape") "脸型" else "肤色"
    Tool.FRAME -> "水印"
    Tool.EXPERIMENT -> "调试"
    else -> null
}

@Composable
private fun ToolPanel(photo: Photo, ui: UiState, modifier: Modifier, store: Store) {
    Box(modifier.background(PB.Panel)) {
        Column(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().height(46.dp)) {
                    TOOL_TABS.take(4).forEach { (tool, label) ->
                        ToolTab(tool, label, ui.tool, Modifier.weight(1f).fillMaxHeight(), store)
                    }
                }
                HorizontalDivider(color = Color.White.copy(alpha = 0.045f), thickness = 1.dp)
                Row(Modifier.fillMaxWidth().height(46.dp)) {
                    TOOL_TABS.drop(4).forEach { (tool, label) ->
                        ToolTab(tool, label, ui.tool, Modifier.weight(1f).fillMaxHeight(), store)
                    }
                    Spacer(Modifier.weight(1f))
                }
            }
            HorizontalDivider(color = PB.Line, thickness = 1.dp)
            val accordion = remember(ui.tool, ui.portraitTab) {
                SectionAccordionState(firstSectionOf(ui.tool, ui.portraitTab))
            }
            val toolScroll = rememberScrollState()
            val scroll = if (ui.tool == Tool.STYLE) rememberScrollState() else toolScroll
            if (ui.tool == Tool.ADJUST) {
                AdjustmentPanel(photo, ui, store, accordion, Modifier.weight(1f).fillMaxWidth())
            } else Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(scroll)
                    .padding(horizontal = 18.dp)
                    .padding(top = 8.dp, bottom = 24.dp),
            ) {
                CompositionLocalProvider(LocalSectionAccordion provides accordion) {
                    when (ui.tool) {
                        Tool.PRESET -> PresetTool(store)
                        Tool.ADJUST -> Unit
                        Tool.PORTRAIT -> PortraitTool(photo, ui, store)
                        Tool.STYLE -> StyleTool(photo, store)
                        Tool.FRAME -> FrameTool(photo, store)
                        Tool.CROP -> CropTool(photo, ui, store)
                        Tool.EXPERIMENT -> ExperimentTool(store)
                    }
                }
            }
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(PB.Line).align(Alignment.TopStart))
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .size(width = 20.dp, height = 52.dp)
                .clip(RoundedCornerShape(topEnd = 8.dp, bottomEnd = 8.dp))
                .background(PB.Panel2)
                .clickable { store.dispatch(Action.TogglePanel) },
            contentAlignment = Alignment.Center,
        ) {
            Icon(PBIcons.chevronRight, null, Modifier.size(13.dp), tint = PB.Muted)
        }
    }
}

@Composable
private fun ToolTab(tool: Tool, label: String, current: Tool, modifier: Modifier, store: Store) {
    val on = tool == current
    Box(
        modifier.clickable { if (!on) store.dispatch(Action.SetTool(tool)) },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = T.caption.copy(
                color = if (on) PB.Text else PB.Muted,
                fontSize = 12.sp,
            ),
            maxLines = 1,
        )
        if (on) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 7.dp)
                    .size(width = 24.dp, height = 2.dp)
                    .clip(RoundedCornerShape(1.dp))
                    .background(PB.Accent),
            )
        }
    }
}

@Composable
private fun PanelRail(modifier: Modifier, store: Store, horizontal: Boolean) {
    Box(modifier.background(PB.Panel), contentAlignment = Alignment.Center) {
        PbIconButton(
            if (horizontal) PBIcons.chevronUp else PBIcons.chevronLeft,
            onClick = { store.dispatch(Action.TogglePanel) },
            size = 30.dp,
            iconSize = 16.dp,
        )
    }
}

@Composable
private fun PresetTool(store: Store) {
    var saveOpen by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var deleteId by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<String?>(null) }
    val selectedPresetId = selected?.takeIf { id -> store.presets.any { it.id == id } }
    ToolSection("预设库") {
        Text("预设只保存全局影调与 LUT 风格；人像、裁剪与 RAW 显影保持不动。", style = T.micro)
        Spacer(Modifier.height(10.dp))
        if (store.presets.isEmpty()) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(PB.Panel2)
                    .padding(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(PBIcons.image, null, Modifier.size(22.dp), tint = PB.Dim)
                Spacer(Modifier.height(8.dp))
                Text("暂无预设", style = T.control.copy(color = PB.Muted))
                Spacer(Modifier.height(4.dp))
                Text("把当前影调与滤镜保存为预设，可一键套用到其他照片。", style = T.micro)
            }
        } else {
            store.presets.forEach { preset ->
                val on = preset.id == selected
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = 6.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(if (on) PB.Panel3 else PB.Panel2)
                        .border(1.dp, if (on) PB.Accent else Color.Transparent, RoundedCornerShape(9.dp))
                        .clickable(enabled = preset.supported) { selected = preset.id }
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(preset.name, style = T.control.copy(color = if (preset.supported) PB.Text else PB.Muted), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!preset.supported) {
                            Text(
                                preset.issue ?: "版本不受支持",
                                style = T.micro.copy(color = PB.Warning),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    ResourceActionButton(ResourceAction.DELETE, enabled = !store.presetBusy, iconOnly = true) {
                        deleteId = preset.id
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            PbParamSlider(
                label = "套用强度",
                value = store.state.ui.presetStrength.toFloat(),
                min = 0f,
                max = 100f,
                step = 1f,
                unit = "%",
                defaultValue = 100f,
                onValueChange = { store.dispatch(Action.SetPresetStrength(it.roundToInt())) },
            )
            Spacer(Modifier.height(6.dp))
            PbButton(
                "套用选中预设",
                Modifier.fillMaxWidth(),
                kind = PbBtnKind.PRIMARY,
                enabled = selectedPresetId != null && !store.presetBusy,
            ) {
                selectedPresetId?.let(store::applyPreset)
            }
        }
        Spacer(Modifier.height(10.dp))
        PbButton(
            if (store.presetBusy) "正在处理预设…" else "保存当前为预设",
            Modifier.fillMaxWidth(),
            kind = PbBtnKind.SOFT,
            enabled = !store.presetBusy,
        ) {
            name = ""
            saveOpen = true
        }
    }
    if (saveOpen) {
        PbDialog(onDismiss = { saveOpen = false }, width = 380.dp) {
            Text("保存预设", style = T.sectionTitle.copy(fontSize = 18.sp))
            Spacer(Modifier.height(8.dp))
            Text("仅保存当前影调与 LUT 风格。", style = T.caption)
            Spacer(Modifier.height(10.dp))
            PbTextField(name, { name = it })
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PbButton("取消", Modifier.weight(1f)) { saveOpen = false }
                PbButton("保存", Modifier.weight(1f), kind = PbBtnKind.PRIMARY) {
                    store.savePreset(
                        name.ifBlank {
                            "预设 " + SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date())
                        },
                    )
                    saveOpen = false
                }
            }
        }
    }
    PresetDeleteConfirmation(store, deleteId) { deleteId = null }
}

internal val AdjustmentInset = 18.dp

internal class AdjustPanelState(val scroll: ScrollState) {
    var request by mutableStateOf<String?>(null)
    var top by mutableIntStateOf(-1)
    var height by mutableIntStateOf(0)
}

internal val LocalAdjustPanel = staticCompositionLocalOf<AdjustPanelState?> { null }

internal fun pinnedHeaderOffset(scroll: Int, top: Int, height: Int, header: Int): Int =
    if (top < 0) 0 else (scroll - top).coerceIn(0, (height - header).coerceAtLeast(0))

@Composable
private fun AdjustmentPanel(
    photo: Photo,
    ui: UiState,
    store: Store,
    accordion: SectionAccordionState,
    modifier: Modifier,
) {
    val scroll = rememberScrollState()
    val panel = remember(accordion, scroll) { AdjustPanelState(scroll) }
    val selected = accordion.selected
    LaunchedEffect(selected) {
        if (selected == null || panel.request != selected) return@LaunchedEffect
        val target = snapshotFlow { panel.top }
            .first { it >= 0 }
        snapshotFlow { scroll.maxValue }.first { it >= target && it != Int.MAX_VALUE }
        panel.request = null
        scroll.animateScrollTo(target, tween(220))
    }
    BoxWithConstraints(modifier) {
        val viewport = maxHeight
        val extra = with(LocalDensity.current) { panel.top.coerceAtLeast(0).toDp() }
        Box(Modifier.fillMaxSize().verticalScroll(scroll)) {
            Column(
                Modifier.fillMaxWidth().heightIn(min = viewport + extra),
            ) {
                Spacer(Modifier.height(8.dp))
                CompositionLocalProvider(LocalSectionAccordion provides accordion, LocalAdjustPanel provides panel) {
                    AdjustTool(photo, ui, store)
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun AdjustTool(photo: Photo, ui: UiState, store: Store) {
    Column(Modifier.fillMaxWidth().padding(horizontal = AdjustmentInset)) {
        if (ui.histogramDocked) {
            HistogramCard(ui, store, floating = false, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(10.dp))
        }
        Text("19 项影调、HSL 8 色带、主曲线与 RGB 通道曲线由引擎实时渲染；直方图可切换亮度/R/G/B，并支持一键去灰。", style = T.micro)
        Spacer(Modifier.height(12.dp))
    }
    ToolSection("光线") {
        RealParam(photo, "曝光", AdjustKey.EXPOSURE, store, step = 0.1f, unit = "EV", digits = 1)
        RealParam(photo, "对比度", AdjustKey.CONTRAST, store)
        RealParam(photo, "高光", AdjustKey.HIGHLIGHTS, store)
        RealParam(photo, "阴影", AdjustKey.SHADOWS, store)
        RealParam(photo, "白场", AdjustKey.WHITE_POINT, store, step = 0.01f, digits = 2)
        RealParam(photo, "黑场", AdjustKey.BLACK_POINT, store, step = 0.01f, digits = 2)
        RealParam(photo, "中间调", AdjustKey.GAMMA, store, step = 0.01f, digits = 2)
    }
    ToolSection("色彩") {
        RealParam(photo, "色温", AdjustKey.TEMPERATURE, store)
        RealParam(photo, "色调", AdjustKey.TINT, store)
        RealParam(photo, "自然饱和度", AdjustKey.VIBRANCE, store)
        RealParam(photo, "饱和度", AdjustKey.SATURATION, store)
        SwitchRow(
            "黑白",
            "单色输出（色彩数值保留）",
            checked = photo.recipe.bw,
            onChange = { store.dispatch(Action.SetBw(it)) },
        )
    }
    ToolSection("质感") {
        RealParam(photo, "清晰度", AdjustKey.CLARITY, store)
        RealParam(photo, "去雾", AdjustKey.DEHAZE, store)
        RealParam(photo, "褪色", AdjustKey.FADE, store, step = 0.01f, digits = 2)
        RealParam(photo, "暗角", AdjustKey.VIGNETTE, store)
        RealParam(photo, "锐化", AdjustKey.SHARPEN, store)
        RealParam(photo, "降噪", AdjustKey.DENOISE, store)
        RealParam(photo, "补光", AdjustKey.LIGHT_LIFT, store)
    }
    if (photo.isRaw) {
        RawDevelopTool(photo, store)
    }
    ToolSection("HSL 色彩") {
        HslSection(photo, store)
    }
    Spacer(Modifier.height(4.dp))
    Box(Modifier.padding(horizontal = AdjustmentInset)) {
        PbButton("重置调整", icon = PBIcons.reset) { store.dispatch(Action.ResetAdjust) }
    }
}

@Composable
private fun RawDevelopTool(photo: Photo, store: Store) {
    ToolSection("RAW 显影") {
        val spec = store.rawDevelopSpec()
        if (spec == null) {
            Text("无法读取 RAW 显影参数", style = T.micro)
            return@ToolSection
        }
        EngineSlider(
            label = "显影曝光",
            value = spec.exposureEv.toFloat(),
            min = -3f,
            max = 3f,
            step = 0.05f,
            digits = 2,
            defaultValue = 0f,
            photo = photo,
            store = store,
        ) { store.setRawEv(it.toDouble()) }
        val kelvin = spec.kelvin
        if (kelvin == null) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "白平衡 · 机内（R %.2f / G %.2f / B %.2f）".format(Locale.US, spec.red, spec.green, spec.blue),
                    style = T.micro,
                    modifier = Modifier.weight(1f),
                )
                PbButton("转 Kelvin", height = 32.dp) { store.setRawKelvin(5500.0, 0) }
            }
        } else {
            val tintUi = (kelvin.tint / KelvinTintWhitePoint.TINT_UI_SCALE).roundToInt().coerceIn(-100, 100)
            EngineSlider(
                label = "色温",
                value = kelvin.kelvin.toFloat(),
                min = KelvinTintWhitePoint.MIN_KELVIN.toFloat(),
                max = KelvinTintWhitePoint.MAX_KELVIN.toFloat(),
                step = 50f,
                digits = 0,
                defaultValue = 5500f,
                photo = photo,
                store = store,
            ) { store.setRawKelvin(it.toDouble(), tintUi) }
            EngineSlider(
                label = "色调",
                value = tintUi.toFloat(),
                min = -100f,
                max = 100f,
                step = 1f,
                digits = 0,
                defaultValue = 0f,
                photo = photo,
                store = store,
            ) { store.setRawKelvin(kelvin.kelvin, it.roundToInt()) }
            PbButton("回到机内白平衡", Modifier.fillMaxWidth(), height = 32.dp) {
                store.setRawCameraRelative()
            }
        }
        SwitchRow(
            "低光显影",
            "libraw 低光模式，改善暗部噪点",
            checked = spec.lowLight,
            onChange = { store.setRawLowLight(it) },
        )
        Spacer(Modifier.height(6.dp))
        Text("相机色彩配置可在编辑页左上角的 DCP 菜单切换。", style = T.micro)
    }
}

@Composable
private fun RealParam(
    photo: Photo,
    label: String,
    key: AdjustKey,
    store: Store,
    step: Float = 1f,
    digits: Int = 0,
    unit: String = "",
) {
    var base by remember { mutableStateOf<Recipe?>(null) }
    PbParamSlider(
        label = label,
        value = photo.recipe.valueOf(key),
        min = key.min,
        max = key.max,
        step = step,
        unit = unit,
        digits = digits,
        defaultValue = key.default,
        onValueChange = {
            if (base == null) base = photo.recipe
            store.dispatch(Action.SetAdjust(key, it))
        },
        onValueChangeFinished = {
            base?.let { store.dispatch(Action.CommitAdjust(it)) }
            base = null
        },
        onReset = {
            val snapshot = photo.recipe
            store.dispatch(Action.SetAdjust(key, key.default))
            store.dispatch(Action.CommitAdjust(snapshot))
        },
    )
}

private val HSL_BANDS = listOf("红", "橙", "黄", "绿", "青", "蓝", "紫", "洋红")
private val HSL_COLORS = listOf(
    Color(0xFFE4574C), Color(0xFFE8933F), Color(0xFFE3C94F), Color(0xFF58C06B),
    Color(0xFF49C2C7), Color(0xFF4E86E8), Color(0xFF9065E0), Color(0xFFD95BA8),
)

@Composable
private fun HslHistogram(
    histogram: HistogramData?,
    channel: Int,
    luminance: Float,
    anchors: List<Float>,
    onAnchorsChange: (List<Float>) -> Unit,
    rendering: Boolean,
    onLuminanceStart: () -> Unit,
    onLuminanceChange: (Float) -> Unit,
    onLuminanceEnd: () -> Unit,
    onLuminanceReset: () -> Unit,
    modifier: Modifier,
) {
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier
            .clip(shape)
            .background(PB.Panel3)
            .border(1.dp, PB.Line, shape)
            .padding(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(HSL_COLORS[channel]),
            )
            Spacer(Modifier.width(6.dp))
            Text("${HSL_BANDS[channel]}色直方图", style = T.micro.copy(color = PB.Text))
            Spacer(Modifier.weight(1f))
            Text("点按加点 · 拖动联动明度", style = T.micro)
        }
        val plotModifier =
            Modifier
                .fillMaxWidth()
                .height(84.dp)
                .padding(horizontal = 4.dp, vertical = 6.dp)
        val values = histogram?.bands?.get(channel)
        when {
            values == null ->
                Box(plotModifier, contentAlignment = Alignment.Center) {
                    Text(if (rendering) "统计中…" else "暂无预览", style = T.micro)
                }
            values.all { it == 0 } ->
                Box(plotModifier, contentAlignment = Alignment.Center) {
                    Text("该色带暂无像素", style = T.micro)
                }
            else -> HslCurveHistogram(
                values = values,
                color = HSL_COLORS[channel],
                amount = luminance,
                anchors = anchors,
                onAnchorsChange = onAnchorsChange,
                modifier = plotModifier,
                onDragStart = onLuminanceStart,
                onAmountChange = onLuminanceChange,
                onDragEnd = onLuminanceEnd,
                onReset = onLuminanceReset,
            )
        }
    }
}

@Composable
private fun HslSection(photo: Photo, store: Store) {
    var channel by remember { mutableStateOf(0) }
    var base by remember(photo.id, channel) { mutableStateOf<Recipe?>(null) }
    var anchors by remember(photo.id, channel) { mutableStateOf(DefaultCurveAnchors) }
    HslHistogram(
        histogram = rememberHistogram(store),
        channel = channel,
        luminance = photo.recipe.hsl[channel * 3 + 2],
        anchors = anchors,
        onAnchorsChange = { anchors = it },
        rendering = store.previewRendering,
        onLuminanceStart = { base = photo.recipe },
        onLuminanceChange = { value ->
            if (photo.id == store.state.photoId) store.dispatch(Action.SetHsl(channel, 2, value))
        },
        onLuminanceEnd = {
            base?.let { if (photo.id == store.state.photoId) store.dispatch(Action.CommitAdjust(it)) }
            base = null
        },
        onLuminanceReset = {
            anchors = DefaultCurveAnchors
            if (photo.id == store.state.photoId) {
                val snapshot = photo.recipe
                if (snapshot.hsl[channel * 3 + 2] != 0f) store.dispatch(Action.SetHsl(channel, 2, 0f))
                store.dispatch(Action.CommitAdjust(snapshot))
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(10.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        HSL_BANDS.forEachIndexed { index, name ->
            val selected = channel == index
            Box(
                Modifier
                    .weight(1f)
                    .height(26.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (selected) HSL_COLORS[index] else PB.Panel3)
                    .clickable { channel = index },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    name,
                    style = T.micro.copy(color = if (selected) Color(0xFF10130F) else PB.Muted),
                )
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    androidx.compose.runtime.key(photo.id, channel) {
        HslParam(photo, channel, 0, "色相", store)
        HslParam(photo, channel, 1, "饱和度", store)
        HslParam(photo, channel, 2, "明度", store)
    }
}

@Composable
private fun HslParam(
    photo: Photo,
    channel: Int,
    component: Int,
    label: String,
    store: Store,
) {
    var base by remember(channel, component) { mutableStateOf<Recipe?>(null) }
    val value = photo.recipe.hsl[channel * 3 + component]
    PbParamSlider(
        label = "$label · ${HSL_BANDS[channel]}",
        value = value,
        min = -100f,
        max = 100f,
        step = 1f,
        digits = 0,
        defaultValue = 0f,
        onValueChange = {
            if (base == null) base = photo.recipe
            store.dispatch(Action.SetHsl(channel, component, it))
        },
        onValueChangeFinished = {
            base?.let { store.dispatch(Action.CommitAdjust(it)) }
            base = null
        },
        onReset = {
            val snapshot = photo.recipe
            store.dispatch(Action.SetHsl(channel, component, 0f))
            store.dispatch(Action.CommitAdjust(snapshot))
        },
    )
}

@Composable
private fun EngineSlider(
    label: String,
    value: Float,
    min: Float,
    max: Float,
    step: Float,
    digits: Int,
    defaultValue: Float,
    photo: Photo,
    store: Store,
    onChange: (Float) -> Unit,
) {
    var base by remember(label) { mutableStateOf<Recipe?>(null) }
    PbParamSlider(
        label = label,
        value = value,
        min = min,
        max = max,
        step = step,
        digits = digits,
        defaultValue = defaultValue,
        onValueChange = {
            if (base == null) base = photo.recipe
            onChange(it)
        },
        onValueChangeFinished = {
            base?.let { store.commitNodes(it) }
            base = null
        },
        onReset = {
            val snapshot = photo.recipe
            onChange(defaultValue)
            store.commitNodes(snapshot)
        },
    )
}

@Composable
private fun PortraitTool(photo: Photo, ui: UiState, store: Store) {
    val document = photo.recipe.document
    val skin = remember(document) {
        document?.let { runCatching { PortraitCodec.read(it) }.getOrNull() }
    }
    val shape = remember(document) {
        document?.let { runCatching { PortraitShapeCodec.read(it) }.getOrNull() }
    }
    val status = store.portraitStatus()

    PbSegmented(
        items = listOf("美肤", "塑形"),
        selectedIndex = if (ui.portraitTab == "shape") 1 else 0,
        modifier = Modifier.fillMaxWidth(),
    ) { index ->
        store.dispatch(Action.SetPortraitTab(if (index == 1) "shape" else "skin"))
    }
    Spacer(Modifier.height(10.dp))

    if (photo.isRaw) {
        ToolSection("人像分析") {
            Text("RAW 照片暂不支持人像分析：检测与渲染必须共享同一线性解拜耳基准。", style = T.micro)
            Spacer(Modifier.height(8.dp))
            PbButton("开始分析", Modifier.fillMaxWidth(), kind = PbBtnKind.PRIMARY, enabled = false) {}
        }
        return
    }

    if (skin == null) {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(PB.Panel2)
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(PB.Muted))
            Spacer(Modifier.width(7.dp))
            Text("尚未进行人脸分析", style = T.caption, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        Text("人像分析和预览长边上限为 2560，导出时按所选尺寸重新渲染。", style = T.micro)
        Spacer(Modifier.height(10.dp))
        PbButton(
            if (store.portraitBusy) "分析中…" else "开始分析",
            Modifier.fillMaxWidth(),
            kind = PbBtnKind.PRIMARY,
            enabled = !store.portraitBusy,
        ) {
            store.analyzePortrait()
        }
        return
    }

    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(PB.Panel2)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val tone = when {
            status?.stale == true -> PB.Warning
            else -> PB.Success
        }
        Box(Modifier.size(7.dp).clip(CircleShape).background(tone))
        Spacer(Modifier.width(7.dp))
        Text(
            "已分析 ${status?.faceCount ?: skin.bindings.size} 张人脸 · ${status?.createdLabel ?: ""}",
            style = T.caption,
            modifier = Modifier.weight(1f),
        )
    }
    if (status?.stale == true) {
        Spacer(Modifier.height(6.dp))
        Text("原片或显影基准已变化，请重新分析后再渲染人像。", style = T.micro.copy(color = PB.Warning))
    }
    Spacer(Modifier.height(10.dp))

    if (skin.bindings.size > 1) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(skin.bindings.size) { index ->
                val on = index == ui.portraitFace.coerceIn(0, skin.bindings.size - 1)
                Box(
                    Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (on) PB.Accent else PB.Panel2)
                        .clickable { store.dispatch(Action.SetPortraitFace(index)) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        "人脸 ${index + 1}",
                        style = T.micro.copy(color = if (on) Color(0xFF10130F) else PB.Muted),
                    )
                }
            }
        }
        Spacer(Modifier.height(10.dp))
    }

    val faceIndex = ui.portraitFace.coerceIn(0, skin.bindings.size - 1)
    val skinParameters = skin.bindings[faceIndex].parameters
    val shapeIndex = shape?.bindings?.indices?.let { faceIndex.coerceIn(0, it.last) }
    val shapeParameters = if (shapeIndex != null) shape?.bindings?.get(shapeIndex)?.parameters else null

    if (ui.portraitTab == "shape") {
        if (shape == null || shapeParameters == null) {
            Text("该配方缺少塑形基准，请重新分析后使用塑形。", style = T.micro)
        } else {
            SwitchRow(
                "塑形启用",
                "调整任意塑形项会自动启用；全部归零后自动关闭",
                checked = shape.enabled,
                onChange = { store.setShapeEnabled(it) },
            )
            Spacer(Modifier.height(6.dp))
            ShapeParam.entries.forEach { param ->
                EngineSlider(
                    label = param.label,
                    value = shapeParameters.valueOf(param).toFloat(),
                    min = param.min.toFloat(),
                    max = param.max.toFloat(),
                    step = 0.01f,
                    digits = 2,
                    defaultValue = 0f,
                    photo = photo,
                    store = store,
                ) { store.updateShape(param, it.toDouble()) }
            }
        }
    } else {
        SwitchRow(
            "美肤启用",
            "对当前选中的人脸生效",
            checked = skin.enabled,
            onChange = { store.setSkinEnabled(it) },
        )
        Spacer(Modifier.height(6.dp))
        SkinParam.entries.forEach { param ->
            EngineSlider(
                label = param.label,
                value = skinParameters.valueOf(param).toFloat(),
                min = param.min.toFloat(),
                max = param.max.toFloat(),
                step = 0.01f,
                digits = 2,
                defaultValue = param.default.toFloat(),
                photo = photo,
                store = store,
            ) { store.updateSkin(param, it.toDouble()) }
        }
    }

    Spacer(Modifier.height(10.dp))
    PbButton(
        if (store.portraitBusy) "分析中…" else "重新分析",
        Modifier.fillMaxWidth(),
        icon = PBIcons.reset,
        enabled = !store.portraitBusy,
    ) {
        store.analyzePortrait()
    }
}

@Composable
private fun StyleTool(photo: Photo, store: Store) {
    val document = photo.recipe.document
    val instances = remember(document) {
        document?.let { runCatching { LutCodec.instances(it) }.getOrNull() } ?: emptyList()
    }
    val selectedBuiltin =
        remember(document) {
            document?.let { runCatching { LutCodec.selectedBuiltinId(it) }.getOrNull() }
        }
    val selectedUser = instances.firstOrNull { it.instanceId == LutCodec.USER_INSTANCE }
    val current = selectedUser ?: instances.firstOrNull { it.instanceId == LutCodec.BUILTIN_INSTANCE }
    if (current != null) {
        val archived = store.archivedLuts.firstOrNull { it.versionId == selectedUser?.versionId }
        val selectedName = when {
            store.editorFilterLoading -> "正在加载滤镜…"
            archived != null -> "已归档 · ${archived.name}"
            selectedUser != null -> store.luts.firstOrNull { it.versionId == selectedUser.versionId }?.name ?: "用户 LUT"
            else -> store.builtinFilterList.firstOrNull { it.id == selectedBuiltin }?.name ?: BUILTIN_FILTER_SECTION
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(selectedName, Modifier.weight(1f), style = T.control, maxLines = 1, overflow = TextOverflow.Ellipsis)
            PbButton("原图", icon = PBIcons.reset, height = 32.dp) {
                store.selectUserLut(null)
            }
        }
        val accordion = LocalSectionAccordion.current
        val builtinExpanded = accordion == null || accordion.selected == BUILTIN_FILTER_SECTION
        if (!builtinExpanded) {
            EngineSlider(
                label = "强度",
                value = current.amount.toFloat(),
                min = 0f,
                max = 1f,
                step = 0.01f,
                digits = 2,
                defaultValue = 1f,
                photo = photo,
                store = store,
            ) { store.lutAmount(current.instanceId, it.toDouble()) }
        }
        Spacer(Modifier.height(8.dp))
    } else if (store.editorFilterLoading) {
        PbButton("取消加载滤镜", height = 32.dp) { store.cancelEditorFilterLoad() }
        Spacer(Modifier.height(8.dp))
    }
    val builtinAll = store.builtinFilterList
    var builtinGroup by remember(builtinAll) { mutableStateOf<String?>(null) }
    ToolSection(BUILTIN_FILTER_SECTION, tag = "${builtinAll.size} 款") {
        if (builtinAll.isEmpty()) {
            Text("此版本不内置滤镜预设，请在下方「用户 LUT」导入 .cube / PNG LUT。", style = T.micro)
        } else {
            val groups = remember(builtinAll) { builtinAll.map { it.group }.distinct() }
            val visible = remember(builtinAll, builtinGroup) {
                builtinGroup?.let { group -> builtinAll.filter { it.group == group } } ?: builtinAll
            }
            PbChips(
                items = listOf(ChipItem("", "全部分组")) + groups.map { ChipItem(it, it) },
                selected = builtinGroup ?: "",
            ) { picked -> builtinGroup = picked.id.ifEmpty { null } }
            Spacer(Modifier.height(8.dp))
            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                modifier = Modifier.fillMaxWidth().height(300.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(visible.size) { index ->
                    val entry = visible[index]
                    BuiltinFilterCell(entry.name, entry.thumb, selectedBuiltin == entry.id) {
                        store.selectBuiltinFilter(entry.id)
                    }
                }
            }
        }
    }
    ToolSection("用户 LUT", tag = if (store.luts.isEmpty()) null else "${store.luts.size} 款") {
        if (store.luts.isEmpty()) {
            Text("暂无用户 LUT", style = T.control.copy(color = PB.Muted))
            Spacer(Modifier.height(4.dp))
            Text("请在项目首页的「设置 → 用户滤镜 LUT」中导入。", style = T.micro)
            Spacer(Modifier.height(8.dp))
        } else {
            val context = LocalContext.current
            val decoded by
                produceState<Bitmap?>(initialValue = null, photo.id, photo.src) {
                    value =
                        withContext(Dispatchers.IO) {
                            decodePhoto(context, photo.src, 800)?.asAndroidBitmap()
                        }
                }
            val source = decoded ?: store.previewFrame?.takeIf { store.previewPhotoId == photo.id }?.bitmap
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val sizePx =
                    with(LocalDensity.current) {
                        ((maxWidth - 8.dp * 3) / 4 - 4.dp).roundToPx().coerceAtLeast(24)
                    }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 300.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(store.luts.size, key = { store.luts[it].versionId }) { index ->
                        val asset = store.luts[index]
                        UserLutCell(
                            label = asset.name.substringBeforeLast('.', asset.name),
                            lut = asset,
                            source = source,
                            sizePx = sizePx,
                            selected = selectedUser?.versionId == asset.versionId,
                            store = store,
                        ) { store.selectUserLut(asset) }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun UserLutCell(
    label: String,
    lut: LutAsset,
    source: Bitmap?,
    sizePx: Int,
    selected: Boolean,
    store: Store,
    onClick: () -> Unit,
) {
    val bitmap by
        produceState<Bitmap?>(initialValue = null, source, lut.versionId, sizePx) {
            val base = source
            value =
                if (base == null) {
                    null
                } else {
                    withContext(Dispatchers.Default) {
                        runCatching {
                            val cube = store.resolveUserLut(lut)
                            LutPreview.thumbnail(base, cube, sizePx)
                        }.getOrNull()
                    }
                }
        }
    Column(
        Modifier
            .clip(RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .padding(2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(7.dp))
                .background(PB.Panel2)
                .then(
                    if (selected) {
                        Modifier.border(2.dp, PB.Accent, RoundedCornerShape(7.dp))
                    } else {
                        Modifier.border(1.dp, PB.Line, RoundedCornerShape(7.dp))
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = bitmap
            if (bmp != null) {
                Image(
                    bmp.asImageBitmap(),
                    contentDescription = label,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        Spacer(Modifier.height(3.dp))
        Text(
            label,
            style = T.micro.copy(color = if (selected) PB.Accent else PB.Muted),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun BuiltinFilterCell(
    label: String,
    thumb: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val bitmap by
        produceState<Bitmap?>(initialValue = null, thumb) {
            value =
                if (thumb == null) {
                    null
                } else {
                    withContext(Dispatchers.IO) {
                        runCatching { context.assets.open(thumb).use { BitmapFactory.decodeStream(it) } }.getOrNull()
                    }
                }
        }
    Column(
        Modifier
            .clip(RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .padding(2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(7.dp))
                .background(PB.Panel2)
                .then(
                    if (selected) {
                        Modifier.border(2.dp, PB.Accent, RoundedCornerShape(7.dp))
                    } else {
                        Modifier.border(1.dp, PB.Line, RoundedCornerShape(7.dp))
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            val bmp = bitmap
            if (bmp != null) {
                Image(
                    bmp.asImageBitmap(),
                    contentDescription = label,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        Spacer(Modifier.height(3.dp))
        Text(
            label,
            style = T.micro.copy(color = if (selected) PB.Accent else PB.Muted),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ExperimentTool(store: Store) {
    val photo = Selectors.currentPhoto(store.state)
    val analysis =
        remember(photo?.id, store.debugPortraitOverlay) {
            if (store.debugPortraitOverlay && photo != null) store.portraitDebugData(photo) else null
        }
    ToolSection("调试", tag = "人像资产") {
        SwitchRow(
            "显示人像识别资产",
            "在画布叠加人脸轮廓、478 点网格与皮肤分割",
            checked = store.debugPortraitOverlay,
            onChange = store::toggleDebugPortraitOverlay,
        )
        Spacer(Modifier.height(8.dp))
        when {
            !store.debugPortraitOverlay ->
                Text("打开后直接显示在当前照片上，并随画布缩放/平移。", style = T.micro)
            analysis == null ->
                Text("当前照片没有人像分析资产：先到「人像」页执行一次分析。", style = T.micro.copy(color = PB.Warning))
            else -> {
                Text(
                    "已加载 ${analysis.faces.size} 张人脸 · 每脸 478 点 · " +
                        "分割 ${analysis.segmentation.width}×${analysis.segmentation.height} · 基准 ${analysis.baseWidth}×${analysis.baseHeight}",
                    style = T.micro,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "绿=脸部轮廓 青=眼睛 玫瑰=嘴唇 橙=眉毛 紫=鼻梁 蓝=虹膜 白=网格点 彩色半透明=分割类别",
                    style = T.micro.copy(color = PB.Muted),
                )
            }
        }
    }
    Spacer(Modifier.height(12.dp))
    ToolSection("实验功能") {
        val project = Selectors.currentProject(store.state)
        Text(
            "离线合成工具：「曝光包围」可对多张照片做平均、变亮混合；其余模式用于多帧对齐/堆栈。双重曝光在取景页「功能拍摄」中手动拍两张并自动合成。",
            style = T.micro.copy(color = PB.Muted),
        )
        Spacer(Modifier.height(6.dp))
        ProjectMultiframeTools(store, project, project?.let { Selectors.photosOf(store.state, it.id) }.orEmpty())
    }
}

private val DEBUG_FACE_OVAL =
    intArrayOf(
        10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288,
        397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136,
        172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109,
    )
private val DEBUG_LEFT_EYE =
    intArrayOf(33, 7, 163, 144, 145, 153, 154, 155, 133, 173, 157, 158, 159, 160, 161, 246)
private val DEBUG_RIGHT_EYE =
    intArrayOf(263, 249, 390, 373, 374, 380, 381, 382, 362, 398, 384, 385, 386, 387, 388, 466)
private val DEBUG_LEFT_BROW = intArrayOf(70, 63, 105, 66, 107, 55, 65, 52, 53, 46)
private val DEBUG_RIGHT_BROW = intArrayOf(300, 293, 334, 296, 336, 285, 295, 282, 283, 276)
private val DEBUG_LIPS_OUTER =
    intArrayOf(61, 146, 91, 181, 84, 17, 314, 405, 321, 375, 291, 409, 270, 269, 267, 0, 37, 39, 40, 185)
private val DEBUG_LIPS_INNER =
    intArrayOf(78, 95, 88, 178, 87, 14, 317, 402, 318, 324, 308, 415, 310, 311, 312, 13, 82, 81, 80, 191)
private val DEBUG_NOSE = intArrayOf(168, 6, 197, 195, 5, 4, 1, 2)
private val DEBUG_LEFT_IRIS = intArrayOf(468, 469, 470, 471, 472)
private val DEBUG_RIGHT_IRIS = intArrayOf(473, 474, 475, 476, 477)

@Composable
private fun PortraitDebugOverlay(
    data: PortraitAnalysisData,
    viewport: ViewportSpec,
    modifier: Modifier,
) {
    val segmentationImage =
        remember(data, viewport) {
            val segmentation = data.segmentation
            val classes = segmentation.copyClasses()
            val rotatedWidth = if (viewport.turns % 2 == 0) segmentation.width else segmentation.height
            val rotatedHeight = if (viewport.turns % 2 == 0) segmentation.height else segmentation.width
            val outWidth = max(1, (rotatedWidth * (viewport.right - viewport.left)).roundToInt())
            val outHeight = max(1, (rotatedHeight * (viewport.bottom - viewport.top)).roundToInt())
            val colors = intArrayOf(0, 0x664A7BFF, 0x66FFB300, 0x6637D67A, 0x66E040C0, 0x669A9AA5)
            val pixels = IntArray(outWidth * outHeight)
            for (oy in 0 until outHeight) {
                val vy = (oy + 0.5f) / outHeight
                for (ox in 0 until outWidth) {
                    val vx = (ox + 0.5f) / outWidth
                    val base = viewportToBase(viewport, vx, vy)
                    val sx = (base.x * segmentation.width).toInt().coerceIn(0, segmentation.width - 1)
                    val sy = (base.y * segmentation.height).toInt().coerceIn(0, segmentation.height - 1)
                    val category = classes[sy * segmentation.width + sx].toInt()
                    pixels[oy * outWidth + ox] = if (category in 1..5) colors[category] else 0
                }
            }
            Bitmap
                .createBitmap(pixels, outWidth, outHeight, Bitmap.Config.ARGB_8888)
                .asImageBitmap()
        }
    val meshes = remember(data) { data.faces.map { it.mesh.copyCoordinates() } }
    Canvas(modifier) {
        drawImage(
            image = segmentationImage,
            srcOffset = IntOffset.Zero,
            srcSize = IntSize(segmentationImage.width, segmentationImage.height),
            dstOffset = IntOffset.Zero,
            dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
            filterQuality = FilterQuality.None,
        )
        val w = size.width
        val h = size.height
        val pointRadius = 1.3.dp.toPx()
        val stroke = 1.5.dp.toPx()
        val pointColor = Color.White.copy(alpha = 0.55f)

        fun screen(xyz: FloatArray, index: Int): Offset {
            val mapped = baseToViewport(viewport, xyz[index * 3], xyz[index * 3 + 1])
            return Offset(mapped.x * w, mapped.y * h)
        }

        fun contour(
            xyz: FloatArray,
            indices: IntArray,
            color: Color,
            closed: Boolean,
            strokeWidth: Float = stroke,
        ) {
            val count = if (closed) indices.size else indices.size - 1
            for (k in 0 until count) {
                val a = indices[k]
                val b = indices[(k + 1) % indices.size]
                drawLine(
                    color,
                    screen(xyz, a),
                    screen(xyz, b),
                    strokeWidth = strokeWidth,
                )
            }
        }

        for (xyz in meshes) {
            for (i in 0 until xyz.size / 3) {
                val mapped = baseToViewport(viewport, xyz[i * 3], xyz[i * 3 + 1])
                if (mapped.x in 0f..1f && mapped.y in 0f..1f) {
                    drawCircle(pointColor, pointRadius, Offset(mapped.x * w, mapped.y * h))
                }
            }
            contour(xyz, DEBUG_FACE_OVAL, Color(0xFF37D67A), closed = true, strokeWidth = stroke * 1.4f)
            contour(xyz, DEBUG_LEFT_EYE, Color(0xFF35D0E0), closed = true)
            contour(xyz, DEBUG_RIGHT_EYE, Color(0xFF35D0E0), closed = true)
            contour(xyz, DEBUG_LEFT_BROW, Color(0xFFFFB300), closed = false)
            contour(xyz, DEBUG_RIGHT_BROW, Color(0xFFFFB300), closed = false)
            contour(xyz, DEBUG_LIPS_OUTER, Color(0xFFFF6E8E), closed = true)
            contour(xyz, DEBUG_LIPS_INNER, Color(0xFFFF6E8E), closed = true)
            contour(xyz, DEBUG_NOSE, Color(0xFFC792EA), closed = false)
            contour(xyz, DEBUG_LEFT_IRIS, Color(0xFF4A7BFF), closed = true)
            contour(xyz, DEBUG_RIGHT_IRIS, Color(0xFF4A7BFF), closed = true)
        }
    }
}

@Composable
private fun CropTool(photo: Photo, ui: UiState, store: Store) {
    val recipe = photo.recipe
    val pending = ui.crop.rect != recipe.crop
    Text("拖动裁剪框或四角缩放；应用后写入配方。", style = T.micro)
    Spacer(Modifier.height(12.dp))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("比例", Modifier.weight(1f), style = T.micro)
        PbButton(
            "旋转裁剪框",
            height = 32.dp,
            enabled = ui.crop.canRotateFrame,
        ) { store.dispatch(Action.CropRotateFrame) }
    }
    Spacer(Modifier.height(6.dp))
    PbChips(
        items = listOf(ChipItem("none", "无"), ChipItem("free", "自由")) +
            listOf("1:1", "4:3", "16:9", "19:10").map { ChipItem(it, it) },
        selected = ui.crop.ratio,
    ) { store.dispatch(Action.CropRatio(it.id)) }
    Spacer(Modifier.height(12.dp))
    Text("旋转与翻转", style = T.micro)
    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("左转 90°", "右转 90°", "水平翻转", "垂直翻转").forEachIndexed { index, label ->
            val on = when (index) {
                2 -> recipe.flipH
                3 -> recipe.flipV
                else -> false
            }
            Box(
                Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (on) PB.Accent.copy(alpha = 0.16f) else PB.Panel2)
                    .border(1.dp, if (on) PB.Accent.copy(alpha = 0.5f) else PB.Line, RoundedCornerShape(9.dp))
                    .clickable {
                        when (index) {
                            0 -> store.dispatch(Action.CropRotate(-90))
                            1 -> store.dispatch(Action.CropRotate(90))
                            2 -> store.dispatch(Action.CropFlip(true))
                            else -> store.dispatch(Action.CropFlip(false))
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text(label, style = T.micro.copy(color = if (on) PB.Text else PB.Muted), maxLines = 1)
            }
        }
    }
    Spacer(Modifier.height(6.dp))
    Text(
        "旋转 ${recipe.rotation}°" + when {
            recipe.flipH && recipe.flipV -> " · 水平+垂直镜像"
            recipe.flipH -> " · 水平镜像"
            recipe.flipV -> " · 垂直镜像"
            else -> ""
        },
        style = T.micro,
    )
    if (pending) {
        Spacer(Modifier.height(8.dp))
        Text("裁剪未应用", style = T.caption.copy(color = PB.Warning))
    }
    Spacer(Modifier.height(14.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PbButton(if (pending) "放弃裁剪" else "关闭") { store.dispatch(Action.CropCancel) }
        PbButton("应用裁剪", kind = PbBtnKind.PRIMARY, enabled = pending) { store.dispatch(Action.CropApply) }
    }
}

@Composable
private fun ThumbStrip(
    state: com.photobridge.app.prototype.domain.AppState,
    photos: List<Photo>,
    store: Store,
) {
    var deleteTarget by remember { mutableStateOf<Photo?>(null) }
    deleteTarget?.let { target ->
        PbDialog(onDismiss = { deleteTarget = null }) {
            Text("删除照片？", style = T.sectionTitle)
            Spacer(Modifier.height(8.dp))
            Text(if (target.linked) "从项目移除「${target.name}」的链接？原文件会保留。" else "删除「${target.name}」？删除后无法恢复。", style = T.caption)
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PbButton("取消") { deleteTarget = null }
                PbButton("删除", kind = PbBtnKind.DANGER) {
                    deleteTarget = null
                    store.deletePhoto(target)
                }
            }
        }
    }
    val open = state.ui.thumbnailsOpen
    val listState = rememberLazyListState()
    val newestId = photos.firstOrNull()?.id
    val photo = Selectors.currentPhoto(state)
    val dimensions by produceState<Pair<Int, Int>?>(null, photo?.id, photo?.createdAt, photo?.sizeBytes) {
        value = null
        value = photo?.let { store.originalDimensions(it) }
    }
    Column(Modifier.fillMaxWidth().background(PB.Panel)) {
        HorizontalDivider(color = PB.Line, thickness = 1.dp)
        Box(Modifier.fillMaxWidth().height(24.dp)) {
            Row(
                Modifier.fillMaxSize().padding(start = 12.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("缩略图", style = T.micro.copy(color = PB.Text))
                Spacer(Modifier.width(6.dp))
                Text("${photos.size} 张" + if (store.libraryLoading) "…" else "", style = T.micro)
                dimensions?.let { (width, height) ->
                    Spacer(Modifier.width(8.dp))
                    Text("${width}×${height}", style = T.micro)
                }
                Spacer(Modifier.weight(1f))
            }
            PbIconButton(
                if (open) PBIcons.chevronDown else PBIcons.chevronUp,
                onClick = { store.dispatch(Action.ToggleThumbnails) },
                modifier = Modifier.align(Alignment.Center),
                size = 20.dp,
                iconSize = 13.dp,
            )
        }
        if (open) {
            LaunchedEffect(newestId, state.photoId) {
                if (newestId != null && newestId == state.photoId) {
                    listState.scrollToItem(0)
                }
            }
            LazyRow(
                Modifier.fillMaxWidth().height(88.dp),
                state = listState,
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 2.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(photos, key = { it.id }) { photo ->
                    Thumb(
                        photo,
                        photo.id == state.photoId,
                        onClick = { if (photo.id != state.photoId) store.dispatch(Action.OpenPhoto(photo.id)) },
                        onLongClick = { deleteTarget = photo },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Thumb(photo: Photo, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    Box(
        Modifier
            .width(108.dp)
            .height(72.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(PB.Panel2)
            .border(
                if (selected) 2.dp else 1.dp,
                if (selected) PB.Accent else PB.Line,
                RoundedCornerShape(8.dp),
            )
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        PhotoImage(
            src = photo.src,
            modifier = Modifier.fillMaxSize(),
            maxEdge = 384,
            contentScale = ContentScale.Crop,
        )
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(24.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.62f)))),
        )
        Text(
            photo.name,
            style = T.micro.copy(fontSize = 9.5.sp, color = Color.White),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 6.dp, end = 6.dp, bottom = 4.dp),
        )
    }
}


private val EXPORT_EDGES = listOf(
    "full" to "原图",
    "1920" to "1080p",
    "2560" to "2K",
    "3840" to "4K",
    "custom" to "自定义",
)

private val EXPORT_META = listOf("camera" to "仅相机", "none" to "不含", "gps" to "含 GPS")
private val EXPORT_PLACES = listOf("local" to "本地", "album" to "系统相册", "folder" to "指定文件夹")

@Composable
private fun SheetLabel(text: String) {
    Text(text, style = T.micro.copy(color = PB.Muted))
    Spacer(Modifier.height(5.dp))
}

@Composable
private fun ExportSheet(photo: Photo, store: Store) {
    val ui = store.state.ui
    val isPng = ui.exportFormat == "png"
    val naturalEdge = store.exportLongEdge(photo)
    val selectedEdge = ui.exportEdge
    val edgeOver = selectedEdge != null && selectedEdge > naturalEdge
    val canExport = photo.save == SaveStatus.SAVED && selectedEdge != null && !edgeOver && !store.exporting
    LaunchedEffect(photo.id, ui.exportSize, naturalEdge) {
        if (ui.exportSize != "custom" && edgeOver) {
            store.dispatch(Action.SetExportSize("full"))
        }
    }
    Dialog(
        onDismissRequest = { store.dispatch(Action.ToggleExportSheet(false)) },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .avoidDisplayCutout()
                .background(Color.Black.copy(alpha = 0.62f))
                .clickable(
                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                    indication = null,
                ) { store.dispatch(Action.ToggleExportSheet(false)) },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier
                    .width(440.dp)
                    .heightIn(max = 620.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(PB.Panel)
                    .border(1.dp, PB.Line, RoundedCornerShape(16.dp))
                    .clickable(
                        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                        indication = null,
                    ) {}
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("导出照片", style = T.sectionTitle.copy(fontSize = 18.sp))
                    Spacer(Modifier.weight(1f))
                    PbIconButton(PBIcons.close, onClick = { store.dispatch(Action.ToggleExportSheet(false)) })
                }
                Spacer(Modifier.height(4.dp))
                Text("导出使用当前编辑配方；原片保持只读。照片保存中不可导出。", style = T.caption)
                Spacer(Modifier.height(12.dp))
                SheetLabel("格式")
                PbSegmented(
                    items = listOf("JPEG", "PNG"),
                    selectedIndex = if (isPng) 1 else 0,
                    modifier = Modifier.fillMaxWidth(),
                ) { index ->
                    store.dispatch(Action.SetExportFormat(if (index == 1) "png" else "jpeg"))
                }
                Spacer(Modifier.height(10.dp))
                SheetLabel("长边")
                PbChips(
                    items = EXPORT_EDGES.map { (id, label) ->
                        val preset = id.toIntOrNull()
                        ChipItem(
                            id,
                            label,
                            enabled = preset == null || preset <= naturalEdge,
                        )
                    },
                    selected = ui.exportSize,
                    modifier = Modifier.fillMaxWidth(),
                ) { store.dispatch(Action.SetExportSize(it.id)) }
                if (ui.exportSize == "custom") {
                    Spacer(Modifier.height(6.dp))
                    PbTextField(ui.exportCustom, { store.dispatch(Action.SetExportCustom(it)) })
                    if (selectedEdge == null) Text("请输入长边像素数（1–32768）", style = T.micro)
                }
                Spacer(Modifier.height(5.dp))
                Text(
                    if (photo.recipe.watermark.template != null) {
                        "长边按包含画框的成片计算，原尺寸约 $naturalEdge px。"
                    } else {
                        "原图长边 $naturalEdge px；超过该值的档位不会放大，已禁用。"
                    },
                    style = T.micro.copy(color = PB.Muted),
                )
                if (edgeOver) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "所选档位超过原图长边（$naturalEdge px），请选择更小档位。",
                        style = T.micro.copy(color = PB.Danger),
                    )
                }
                Spacer(Modifier.height(10.dp))
                SheetLabel("质量")
                PbParamSlider(
                    label = if (isPng) "PNG 质量" else "JPEG 压缩质量",
                    value = if (isPng) 100f else ui.exportQuality.toFloat(),
                    min = 1f,
                    max = 100f,
                    step = 1f,
                    digits = 0,
                    interactive = !isPng,
                    defaultValue = 92f,
                    onValueChange = { store.dispatch(Action.SetExportQuality(it.roundToInt())) },
                )
                if (isPng) {
                    Text("PNG 固定质量 100。", style = T.micro)
                    Spacer(Modifier.height(4.dp))
                }
                SheetLabel("元数据")
                if (isPng) {
                    Text("不含（PNG 固定）", style = T.caption)
                } else {
                    PbSegmented(
                        items = EXPORT_META.map { it.second },
                        selectedIndex = EXPORT_META.indexOfFirst { it.first == ui.exportMeta }.coerceAtLeast(0),
                        modifier = Modifier.fillMaxWidth(),
                    ) { index ->
                        store.dispatch(Action.SetExportMeta(EXPORT_META[index].first))
                    }
                }
                Spacer(Modifier.height(10.dp))
                SheetLabel("背景色")
                Text(
                    if (isPng) "PNG 保留透明通道，不需要填充色。" else "透明图导出 JPEG 时使用该填充色。",
                    style = T.micro,
                )
                if (!isPng) {
                    Spacer(Modifier.height(5.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            "none" to ("无" to null),
                            "white" to ("白" to Color.White),
                            "black" to ("黑" to Color.Black),
                            "gray" to ("灰" to Color(0xFF808080)),
                        ).forEach { (id, info) ->
                            val on = ui.exportBg == id
                            Row(
                                Modifier
                                    .weight(1f)
                                    .height(32.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (on) PB.Accent.copy(alpha = 0.14f) else PB.Panel2)
                                    .border(
                                        1.dp,
                                        if (on) PB.Accent.copy(alpha = 0.5f) else PB.Line,
                                        RoundedCornerShape(8.dp),
                                    )
                                    .clickable { store.dispatch(Action.SetExportBg(id)) }
                                    .padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val swatch = info.second
                                if (swatch != null) {
                                    Box(
                                        Modifier
                                            .size(11.dp)
                                            .clip(CircleShape)
                                            .background(swatch)
                                            .border(1.dp, PB.LineStrong, CircleShape),
                                    )
                                    Spacer(Modifier.width(5.dp))
                                }
                                Text(
                                    info.first,
                                    style = T.micro.copy(color = if (on) PB.Text else PB.Muted),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
                SheetLabel("保存位置")
                PbSegmented(
                    items = EXPORT_PLACES.map { it.second },
                    selectedIndex = EXPORT_PLACES.indexOfFirst { it.first == ui.exportLocation }.coerceAtLeast(0),
                    modifier = Modifier.fillMaxWidth(),
                ) { index ->
                    store.dispatch(Action.SetExportLocation(EXPORT_PLACES[index].first))
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    if (isPng) {
                        "PNG 只能「质量 100 + 不含元数据 + 无背景色」。"
                    } else {
                        "JPEG 支持质量与元数据策略；PNG 固定质量 100 且不含元数据。"
                    },
                    style = T.micro,
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PbButton(
                        if (store.exporting) "导出中，关闭面板后继续" else "导出",
                        Modifier.weight(1f),
                        icon = PBIcons.download,
                        kind = PbBtnKind.PRIMARY,
                        enabled = canExport,
                    ) { store.startExport() }
                }
            }
        }
    }
}

private val PREVIEW_RES = listOf(
    "1280" to "1280",
    "1920" to "1920",
    "2560" to "2560",
    "3840" to "3840",
    "full" to "原始",
    "custom" to "自定义",
)

@Composable
private fun PreviewResSheet(store: Store) {
    val ui = store.state.ui
    val customValid = ui.previewRes != "custom" || ui.previewCustomEdge != null
    Dialog(
        onDismissRequest = { store.dispatch(Action.TogglePreviewSheet(false)) },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .avoidDisplayCutout()
                .background(Color.Black.copy(alpha = 0.62f))
                .clickable(
                    interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                    indication = null,
                ) { store.dispatch(Action.TogglePreviewSheet(false)) },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier
                    .width(440.dp)
                    .heightIn(max = 560.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(PB.Panel)
                    .border(1.dp, PB.Line, RoundedCornerShape(16.dp))
                    .clickable(
                        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                        indication = null,
                    ) {}
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("预览分辨率", style = T.sectionTitle.copy(fontSize = 18.sp))
                    Spacer(Modifier.weight(1f))
                    PbIconButton(PBIcons.close, onClick = { store.dispatch(Action.TogglePreviewSheet(false)) })
                }
                Spacer(Modifier.height(4.dp))
                Text("预览分辨率用于编辑预览；启用美肤/塑形时固定 2560 长边基准。导出尺寸在导出面板单独设置。", style = T.caption)
                Spacer(Modifier.height(12.dp))
                PbChips(
                    items = PREVIEW_RES.map { ChipItem(it.first, it.second) },
                    selected = ui.previewRes,
                    modifier = Modifier.fillMaxWidth(),
                ) { store.dispatch(Action.SetPreviewRes(it.id)) }
                if (ui.previewRes == "custom") {
                    Spacer(Modifier.height(6.dp))
                    PbTextField(ui.previewCustom, { store.dispatch(Action.SetPreviewCustom(it)) })
                    Spacer(Modifier.height(4.dp))
                    Text(
                        if (customValid) "长边 1–8192 px，原始分辨率请选「原始」" else "请输入 1–8192 的整数",
                        style = T.micro.copy(color = if (customValid) PB.Muted else PB.Danger),
                    )
                }
            }
        }
    }
}
