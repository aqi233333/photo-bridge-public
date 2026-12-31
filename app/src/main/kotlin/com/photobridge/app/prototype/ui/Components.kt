package com.photobridge.app.prototype.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.LruCache
import androidx.exifinterface.media.ExifInterface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.photobridge.app.R
import com.photobridge.app.prototype.domain.PreviewAssets
import com.photobridge.app.prototype.domain.SaveStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

fun assetRes(key: String?): Int = when (key) {
    PreviewAssets.FOREST -> R.drawable.forest
    PreviewAssets.DUSK -> R.drawable.dusk
    else -> R.drawable.snow_lake
}

private object PhotoBitmapCache {
    private val cache = LruCache<String, ImageBitmap>(10)
    fun get(key: String?): ImageBitmap? = key?.let { cache.get(it) }
    fun put(key: String, bitmap: ImageBitmap) = cache.put(key, bitmap)
}

internal fun decodePhoto(context: Context, path: String, maxEdge: Int = 1600): ImageBitmap? {
    val uri = if (path.startsWith("content://")) Uri.parse(path) else null
    val resolver = context.contentResolver
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        if (uri != null) {
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        } else {
            BitmapFactory.decodeFile(path, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxEdge) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val raw =
            if (uri != null) {
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            } else {
                BitmapFactory.decodeFile(path, options)
            } ?: return null
        val orientation =
            runCatching {
                if (uri != null) {
                    resolver.openInputStream(uri)?.use {
                        ExifInterface(it).getAttributeInt(
                            ExifInterface.TAG_ORIENTATION,
                            ExifInterface.ORIENTATION_NORMAL,
                        )
                    } ?: ExifInterface.ORIENTATION_NORMAL
                } else {
                    ExifInterface(path).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL,
                    )
                }
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        applyExifOrientation(orientation, raw).asImageBitmap()
    } catch (_: Throwable) {
        null
    }
}

private fun applyExifOrientation(orientation: Int, bitmap: Bitmap): Bitmap {
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> {
            matrix.setRotate(90f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> {
            matrix.setRotate(-90f)
            matrix.postScale(-1f, 1f)
        }
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
        else -> return bitmap
    }
    return try {
        Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            .also { if (it !== bitmap) bitmap.recycle() }
    } catch (_: Throwable) {
        bitmap
    }
}

@Composable
internal fun rememberPhotoImage(src: String?, maxEdge: Int): ImageBitmap? {
    val context = LocalContext.current
    val cacheKey =
        src?.let { if (it.startsWith("content://")) "uri:$it|$maxEdge" else "$it|${File(it).lastModified()}|$maxEdge" }
    var bitmap by remember(cacheKey) { mutableStateOf(PhotoBitmapCache.get(cacheKey)) }
    LaunchedEffect(cacheKey) {
        val path = src
        if (bitmap == null && path != null && cacheKey != null) {
            val decoded = withContext(Dispatchers.IO) { decodePhoto(context, path, maxEdge) }
            if (decoded != null) {
                PhotoBitmapCache.put(cacheKey, decoded)
                bitmap = decoded
            }
        }
    }
    return bitmap
}

@Composable
fun PhotoImage(
    src: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    colorFilter: ColorFilter? = null,
    maxEdge: Int = 1600,
) {
    val image = rememberPhotoImage(src, maxEdge)
    if (image != null) {
        Image(
            bitmap = image,
            contentDescription = null,
            modifier = modifier,
            contentScale = contentScale,
            colorFilter = colorFilter,
        )
    } else {
        Box(modifier.background(PB.Panel2))
    }
}

fun fmt(value: Float, digits: Int): String =
    if (digits > 0) String.format(Locale.US, "%.${digits}f", value) else value.roundToInt().toString()

internal val LocalLiveRotation = staticCompositionLocalOf { 0 }

@Composable
fun PbIconButton(
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = 36.dp,
    iconSize: Dp = 19.dp,
    tint: Color = PB.Muted,
    background: Color = Color.Transparent,
) {
    Box(
        modifier
            .size(size)
            .clip(RoundedCornerShape(9.dp))
            .background(background)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(iconSize),
            tint = if (enabled) tint else PB.Dim.copy(alpha = 0.4f),
        )
    }
}

enum class PbBtnKind { PRIMARY, GHOST, SOFT, DANGER }

@Composable
fun PbButton(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    kind: PbBtnKind = PbBtnKind.GHOST,
    enabled: Boolean = true,
    height: Dp = 38.dp,
    iconOnly: Boolean = false,
    trailingIcon: ImageVector? = null,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    val base = modifier.height(height)
    val contentColor = when {
        !enabled -> PB.Dim
        kind == PbBtnKind.PRIMARY -> PB.OnAccent
        kind == PbBtnKind.DANGER -> PB.Danger
        else -> PB.Muted
    }
    val decorated = when {
        !enabled -> base.clip(shape).background(PB.Panel2)
        kind == PbBtnKind.PRIMARY -> base
            .clip(shape)
            .background(Brush.verticalGradient(listOf(PB.Accent, PB.AccentPressed)))
        kind == PbBtnKind.DANGER -> base
            .clip(shape)
            .background(PB.Danger.copy(alpha = 0.14f))
            .border(1.dp, PB.Danger.copy(alpha = 0.35f), shape)
        kind == PbBtnKind.SOFT -> base.clip(shape).background(PB.Panel2)
        else -> base
            .clip(shape)
            .background(Color.Transparent)
            .border(1.dp, PB.Line, shape)
    }
    Row(
        decorated.clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = if (iconOnly) 11.dp else 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = text, modifier = Modifier.size(16.dp), tint = contentColor)
            if (!iconOnly) Spacer(Modifier.width(6.dp))
        }
        if (!iconOnly) {
            Text(
                text,
                style = T.control.copy(color = contentColor, fontWeight = FontWeight.Medium),
                maxLines = 1,
            )
            if (trailingIcon != null) {
                Spacer(Modifier.width(4.dp))
                Icon(trailingIcon, contentDescription = null, modifier = Modifier.size(14.dp), tint = contentColor)
            }
        }
    }
}

@Composable
fun PbChip(text: String, modifier: Modifier = Modifier, dot: Color? = null) {
    Row(
        modifier
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.035f))
            .border(1.dp, PB.Line, CircleShape)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot != null) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.width(7.dp))
        }
        Text(text, style = T.caption.copy(color = PB.Muted))
    }
}

@Composable
fun PbSwitch(checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(width = 40.dp, height = 24.dp)
            .clip(CircleShape)
            .background(if (checked) PB.Accent else PB.Panel3)
            .clickable { onChange(!checked) }
            .padding(2.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .size(20.dp)
                .clip(CircleShape)
                .background(if (checked) PB.OnAccent else PB.Muted),
        )
    }
}

@Composable
fun PbSegmented(
    items: List<String>,
    selectedIndex: Int,
    modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit,
) {
    Row(
        modifier
            .clip(RoundedCornerShape(9.dp))
            .background(PB.Panel2)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        items.forEachIndexed { index, label ->
            val on = index == selectedIndex
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (on) Color.White.copy(alpha = 0.08f) else Color.Transparent)
                    .clickable { onSelect(index) }
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    style = T.caption.copy(color = if (on) PB.Text else PB.Muted),
                )
            }
        }
    }
}

data class ChipItem(
    val id: String,
    val label: String,
    val color: Color? = null,
    val enabled: Boolean = true,
)

@Composable
fun PbChips(
    items: List<ChipItem>,
    selected: String?,
    modifier: Modifier = Modifier,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(8.dp),
    onSelect: (ChipItem) -> Unit,
) {
    Row(
        modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items.forEach { item ->
            val on = item.enabled && item.id == selected
            Row(
                Modifier
                    .clip(shape)
                    .background(if (on) PB.Accent.copy(alpha = 0.18f) else PB.Panel2.copy(alpha = if (item.enabled) 1f else 0.45f))
                    .border(
                        1.dp,
                        if (on) PB.Accent.copy(alpha = 0.55f) else PB.Line.copy(alpha = if (item.enabled) 1f else 0.5f),
                        shape,
                    )
                    .clickable(enabled = item.enabled) { onSelect(item) }
                    .padding(horizontal = 9.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (item.color != null) {
                    Box(
                        Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(item.color.copy(alpha = if (item.enabled) 1f else 0.45f)),
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    item.label,
                    style = T.caption.copy(
                        color = when {
                            !item.enabled -> PB.Muted.copy(alpha = 0.45f)
                            on -> PB.Text
                            else -> PB.Muted
                        },
                    ),
                )
            }
        }
    }
}

class SectionAccordionState(initial: String?) {
    var selected by mutableStateOf(initial)
        private set

    fun toggle(id: String) {
        selected = if (selected == id) null else id
    }
}

val LocalSectionAccordion = staticCompositionLocalOf<SectionAccordionState?> { null }

@Composable
fun PbParamSlider(
    label: String,
    value: Float,
    min: Float,
    max: Float,
    modifier: Modifier = Modifier,
    step: Float = 1f,
    unit: String = "",
    digits: Int = 0,
    interactive: Boolean = true,
    defaultValue: Float? = null,
    onValueChange: ((Float) -> Unit)? = null,
    onValueChangeFinished: (() -> Unit)? = null,
    onReset: (() -> Unit)? = null,
) {
    val range = (max - min).takeIf { it > 0f } ?: 1f
    fun snap(raw: Float): Float {
        val clamped = raw.coerceIn(min, max)
        return if (step > 0f) {
            (min + ((clamped - min) / step).roundToInt() * step).coerceIn(min, max)
        } else clamped
    }
    val quickReset: (() -> Unit)? = when {
        !interactive -> null
        defaultValue != null && onValueChange != null -> {
            { onValueChange(snap(defaultValue)); onValueChangeFinished?.invoke() }
        }
        else -> onReset
    }
    Column(modifier.fillMaxWidth().padding(top = 11.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                label,
                style = T.body.copy(fontSize = 12.5.sp, color = PB.Text.copy(alpha = 0.8f)),
                modifier = Modifier.weight(1f),
            )
            Text(
                fmt(value, digits),
                style = T.numeric.copy(fontSize = 11.5.sp),
                modifier = Modifier.widthIn(min = 42.dp),
                textAlign = TextAlign.End,
            )
            if (unit.isNotEmpty()) {
                Spacer(Modifier.width(4.dp))
                Text(unit, style = T.micro.copy(fontSize = 10.sp))
            }
        }
        Spacer(Modifier.height(5.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            PbSliderTrack(
                value = value,
                min = min,
                max = max,
                enabled = interactive,
                modifier = Modifier.weight(1f).height(28.dp),
                onChange = { onValueChange?.invoke(snap(it)) },
                onFinished = { onValueChangeFinished?.invoke() },
                onQuickReset = quickReset,
            )
            if (onReset != null) {
                Spacer(Modifier.width(8.dp))
                PbIconButton(PBIcons.reset, onClick = onReset, size = 26.dp, iconSize = 13.dp)
            }
        }
        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = Color.White.copy(alpha = 0.045f), thickness = 1.dp)
    }
}

private val SliderRail = Color(0xFF2A3442)
private val ThumbFill = Color(0xFFF2F7FF)
private val ThumbRim = Color(0xFFB9CDDF)

@Composable
private fun PbSliderTrack(
    value: Float,
    min: Float,
    max: Float,
    enabled: Boolean,
    modifier: Modifier,
    onChange: (Float) -> Unit,
    onFinished: () -> Unit,
    onQuickReset: (() -> Unit)? = null,
) {
    var widthPx by remember { mutableFloatStateOf(1f) }
    var dragging by remember { mutableStateOf(false) }
    val range = (max - min).takeIf { it > 0f } ?: 1f
    val fraction = ((value - min) / range).coerceIn(0f, 1f)
    val latestChange by rememberUpdatedState(onChange)
    val latestFinished by rememberUpdatedState(onFinished)
    val latestReset by rememberUpdatedState(onQuickReset)
    fun emit(x: Float) = latestChange(min + (x / widthPx).coerceIn(0f, 1f) * range)

    Canvas(
        modifier
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(enabled, min, max) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onTap = { offset ->
                        emit(offset.x)
                        latestFinished()
                    },
                    onDoubleTap = { offset ->
                        latestReset?.invoke() ?: run {
                            emit(offset.x)
                            latestFinished()
                        }
                    },
                    onLongPress = { offset ->
                        latestReset?.invoke() ?: run {
                            emit(offset.x)
                            latestFinished()
                        }
                    },
                )
            }
            .pointerInput(enabled, min, max) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        dragging = true
                        emit(offset.x)
                    },
                    onDragEnd = {
                        dragging = false
                        latestFinished()
                    },
                    onDragCancel = {
                        dragging = false
                        latestFinished()
                    },
                ) { change, _ ->
                    emit(change.position.x)
                    change.consume()
                }
            },
    ) {
        val cy = size.height / 2f
        val track = 4.dp.toPx()
        val radius = CornerRadius(track / 2, track / 2)
        drawRoundRect(
            if (enabled) SliderRail else PB.Line,
            Offset(0f, cy - track / 2),
            Size(size.width, track),
            radius,
        )
        val fx = size.width * fraction
        if (fraction > 0f) {
            drawRoundRect(
                if (enabled) PB.Accent else PB.Dim,
                Offset(0f, cy - track / 2),
                Size(fx.coerceAtLeast(track), track),
                radius,
            )
        }
        val thumbR = 7.5.dp.toPx()
        if (dragging && enabled) {
            drawCircle(PB.Accent.copy(alpha = 0.16f), thumbR * 2.2f, Offset(fx, cy))
        }
        drawCircle(if (enabled) ThumbFill else PB.Panel3, thumbR, Offset(fx, cy))
        drawCircle(
            if (enabled) ThumbRim else PB.LineStrong,
            thumbR,
            Offset(fx, cy),
            style = Stroke(1.dp.toPx()),
        )
    }
}

data class DemoParamSpec(
    val label: String,
    val def: Float,
    val min: Float,
    val max: Float,
    val step: Float = 1f,
    val unit: String = "",
    val digits: Int = 0,
)

@Composable
fun DemoParam(spec: DemoParamSpec, resetKey: Int, onValueChange: ((Float) -> Unit)? = null) {
    var local by remember(spec.label, resetKey) { mutableFloatStateOf(spec.def) }
    PbParamSlider(
        label = spec.label,
        value = if (onValueChange != null) spec.def else local,
        min = spec.min,
        max = spec.max,
        step = spec.step,
        unit = spec.unit,
        digits = spec.digits,
        defaultValue = spec.def,
        onValueChange = { if (onValueChange != null) onValueChange(it) else local = it },
        onReset = if (onValueChange == null) ({ local = spec.def }) else null,
    )
}

@Composable
fun ToolSection(
    title: String,
    modifier: Modifier = Modifier,
    tag: String? = null,
    onReset: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val accordion = LocalSectionAccordion.current
    val expanded = accordion == null || accordion.selected == title
    val panel = LocalAdjustPanel.current
    val inset = if (panel == null) Modifier else Modifier.padding(horizontal = AdjustmentInset)
    val pinned = if (expanded) panel else null
    var headerHeight by remember { mutableIntStateOf(0) }
    val section = if (pinned == null) modifier else modifier.onPlaced { coordinates ->
        pinned.top = coordinates.positionInParent().y.roundToInt()
        pinned.height = coordinates.size.height
    }
    val header = if (pinned == null) Modifier else Modifier
        .zIndex(1f)
        .offset {
            IntOffset(0, pinnedHeaderOffset(pinned.scroll.value, pinned.top, pinned.height, headerHeight))
        }
        .onSizeChanged { headerHeight = it.height }
        .background(PB.Panel)
    Column(section.fillMaxWidth().padding(bottom = 16.dp)) {
        Row(
            header
                .then(inset)
                .fillMaxWidth()
                .then(if (accordion != null) Modifier.clickable {
                    panel?.top = -1
                    panel?.request = if (expanded) null else title
                    accordion.toggle(title)
                } else Modifier),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                style = T.control.copy(fontWeight = FontWeight.SemiBold, color = PB.Text),
            )
            if (tag != null) {
                Spacer(Modifier.width(6.dp))
                Box(
                    Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(PB.Warning.copy(alpha = 0.14f))
                        .padding(horizontal = 5.dp, vertical = 1.dp),
                ) {
                    Text(tag, style = T.micro.copy(fontSize = 9.sp, color = PB.Warning))
                }
            }
            Spacer(Modifier.weight(1f))
            if (onReset != null && expanded) {
                PbIconButton(PBIcons.reset, onClick = onReset, size = 26.dp, iconSize = 14.dp)
            }
            if (accordion != null) {
                Spacer(Modifier.width(2.dp))
                Icon(
                    if (expanded) PBIcons.chevronUp else PBIcons.chevronDown,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = PB.Muted,
                )
            }
        }
        if (expanded) {
            Spacer(Modifier.height(4.dp))
            if (panel == null) content() else Column(Modifier.fillMaxWidth().then(inset), content = content)
        }
    }
}

@Composable
fun DemoSection(
    title: String,
    specs: List<DemoParamSpec>,
    tag: String? = null,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    var resetKey by remember { mutableIntStateOf(0) }
    ToolSection(title, tag = tag, onReset = { resetKey++ }) {
        specs.forEach { DemoParam(it, resetKey) }
        content()
    }
}

@Composable
fun SaveBadge(status: SaveStatus) {
    val (label, color) = when (status) {
        SaveStatus.SAVING -> "保存中…" to PB.Warning
        SaveStatus.SAVED -> "已保存" to PB.Success
        SaveStatus.FAILED -> "保存失败" to PB.Danger
    }
    Row(
        Modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.10f))
            .border(1.dp, color.copy(alpha = 0.25f), CircleShape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(5.dp))
        Text(label, style = T.micro.copy(color = color))
    }
}

@Composable
fun SwitchRow(title: String, desc: String? = null, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = T.control.copy(color = PB.Text))
            if (desc != null) Text(desc, style = T.micro)
        }
        PbSwitch(checked, onChange)
    }
}
