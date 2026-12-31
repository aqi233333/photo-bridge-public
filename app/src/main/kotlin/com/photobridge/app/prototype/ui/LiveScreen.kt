package com.photobridge.app.prototype.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.view.Surface
import android.view.WindowManager
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.photobridge.app.prototype.domain.Action
import com.photobridge.app.prototype.domain.AppState
import com.photobridge.app.prototype.domain.Photo
import com.photobridge.app.prototype.domain.Selectors
import com.photobridge.app.prototype.data.CameraController
import com.photobridge.app.prototype.data.FALSE_COLOR_CLIP
import com.photobridge.app.prototype.data.FALSE_COLOR_DARK
import com.photobridge.app.prototype.data.FALSE_COLOR_HIGH
import com.photobridge.app.prototype.data.FALSE_COLOR_MID
import com.photobridge.app.prototype.data.FALSE_COLOR_SHADOW
import com.photobridge.app.prototype.data.LiveHistogram
import com.photobridge.app.prototype.data.LiveLookSource
import com.photobridge.app.prototype.data.LiveMonitorMode
import com.photobridge.app.prototype.data.LiveMonitorSettings
import com.photobridge.app.prototype.data.frameAspectPresets
import com.photobridge.app.prototype.data.LiveOrientationTracker
import com.photobridge.app.prototype.data.MonitorRect
import com.photobridge.app.prototype.data.PoseAlphaLevel
import com.photobridge.app.prototype.data.PoseArtwork
import com.photobridge.app.prototype.data.PoseArtworkLoader
import com.photobridge.app.prototype.data.PoseColor
import com.photobridge.app.prototype.data.PoseOverlaySettings
import com.photobridge.app.prototype.data.PosePack
import com.photobridge.app.prototype.data.PoseView
import com.photobridge.app.prototype.data.SafeShutter
import com.photobridge.app.prototype.data.SafeShutterPolicy
import com.photobridge.app.prototype.data.monitorAspectRect
import com.photobridge.ptp.ExposureReadout
import com.photobridge.ptp.SonyLiveView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val POSE_OVERLAY_MAX_SIDE = 960

private fun shutterButtonLabel(camera: CameraController?): String = when {
    camera?.waitingForNextFrame == true -> "拍摄下一张"
    camera?.capturing == true -> "拍摄中…"
    else -> "拍摄"
}

private fun shutterButtonEnabled(connected: Boolean, camera: CameraController?): Boolean =
    connected && (camera?.capturing != true || camera?.waitingForNextFrame == true)
private const val POSE_THUMB_MAX_SIDE = 128

private enum class LiveSidebarTab { RECENT, POSE, LOOK }

private const val LIVE_LOOK_USER_CATEGORY = "__user_lut__"

private fun displayRotationOf(context: Context): Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        context.display?.rotation ?: Surface.ROTATION_0
    } else {
        @Suppress("DEPRECATION")
        (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.rotation
    }

@Composable
private fun rememberDeviceLiveRotation(): Int {
    val context = LocalContext.current
    var rotation by remember { mutableIntStateOf(0) }
    DisposableEffect(context) {
        val manager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val sensor = manager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
            ?: manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val tracker = LiveOrientationTracker()
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (event.values.size < 3) return
                val next = tracker.update(
                    event.values[0],
                    event.values[1],
                    event.values[2],
                    displayRotationOf(context),
                )
                if (next != rotation) rotation = next
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (manager != null && sensor != null) {
            manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        }
        onDispose { manager?.unregisterListener(listener) }
    }
    return rotation
}

private val GUIDE_LABELS = mapOf(
    "none" to "关闭",
    "thirds" to "三分线",
    "grid" to "网格",
    "diagonal" to "对角线",
    "center" to "中心十字",
)

private data class FitRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
) {
    val right get() = left + width
    val bottom get() = top + height
}

private fun fitRect(
    sourceWidth: Float,
    sourceHeight: Float,
    containerWidth: Float,
    containerHeight: Float,
): FitRect {
    if (sourceWidth <= 0f || sourceHeight <= 0f || containerWidth <= 0f || containerHeight <= 0f) {
        return FitRect(0f, 0f, containerWidth.coerceAtLeast(0f), containerHeight.coerceAtLeast(0f))
    }
    val scale = min(containerWidth / sourceWidth, containerHeight / sourceHeight)
    val width = sourceWidth * scale
    val height = sourceHeight * scale
    return FitRect((containerWidth - width) / 2f, (containerHeight - height) / 2f, width, height)
}

private fun FitRect.containsTap(x: Float, y: Float): Boolean =
    x >= left && x <= right && y >= top && y <= bottom

private fun overlayFitRect(sourceSize: IntSize?, containerWidth: Float, containerHeight: Float): FitRect =
    if (sourceSize == null) {
        FitRect(0f, 0f, containerWidth.coerceAtLeast(0f), containerHeight.coerceAtLeast(0f))
    } else {
        fitRect(sourceSize.width.toFloat(), sourceSize.height.toFloat(), containerWidth, containerHeight)
    }

private fun poseOverlayLabel(overlay: PoseOverlaySettings, packs: List<PosePack>): String? {
    if (!overlay.active) return null
    val pack = packs.firstOrNull { it.id == overlay.packId } ?: return null
    val view = pack.views.firstOrNull { it.id == overlay.viewId } ?: return null
    return view.label
}

private fun monitorAspectLabel(aspect: Float): String? =
    frameAspectPresets.entries.firstOrNull { abs(it.value - aspect) < 0.02f }?.key
        ?: when {
            abs(aspect - 3f / 4f) < 0.02f -> "3:4"
            abs(aspect - 9f / 16f) < 0.02f -> "9:16"
            else -> null
        }

private fun monitorSummary(settings: LiveMonitorSettings): String {
    val parts = ArrayList<String>()
    when (settings.mode) {
        LiveMonitorMode.ZEBRA -> parts += "斑马纹 ${(settings.zebraThreshold * 100f).roundToInt()}%"
        LiveMonitorMode.FALSE_COLOR -> parts += "伪色"
        null -> Unit
    }
    settings.aspectMask?.let { parts += monitorAspectLabel(it) ?: "遮罩" }
    return if (parts.isEmpty()) "关闭" else parts.joinToString(" · ")
}

@Composable
fun LiveScreen(store: Store) {
    val state = store.state
    val project = Selectors.currentProject(state)
    val photos = project?.let { Selectors.photosOf(state, it.id) } ?: emptyList()
    val sensorRotation = rememberDeviceLiveRotation()
    var orientationLocked by remember { mutableStateOf(false) }
    var lockedRotation by remember { mutableIntStateOf(0) }
    val liveRotation = if (orientationLocked) lockedRotation else sensorRotation
    val toggleOrientationLock: () -> Unit = {
        if (!orientationLocked) lockedRotation = sensorRotation
        orientationLocked = !orientationLocked
    }
    var sidebarMode by remember { mutableStateOf(LiveSidebarTab.RECENT) }
    var poseFolderId by remember { mutableStateOf<String?>(null) }
    val switchSidebarMode: (LiveSidebarTab) -> Unit = { next ->
        if (next != sidebarMode) {
            sidebarMode = next
            poseFolderId = null
        }
    }
    val openPoseFolder: (String?) -> Unit = { poseFolderId = it }

    DisposableEffect(store) {
        onDispose { store.cameraController?.finishUnlimitedSeries() }
    }

    DisposableEffect(store, state.camera.connected) {
        store.setCameraLiveView(state.camera.connected)
        onDispose { store.setCameraLiveView(false) }
    }

    CompositionLocalProvider(LocalLiveRotation provides liveRotation) {
        BoxWithConstraints(Modifier.fillMaxSize().background(PB.Canvas)) {
            val stacked = maxWidth < 700.dp
            if (stacked) {
                Column(Modifier.fillMaxSize()) {
                    Viewfinder(
                        state,
                        Modifier.fillMaxWidth().weight(0.5f),
                        overlayParams = false,
                        orientationLocked = orientationLocked,
                        onToggleOrientationLock = toggleOrientationLock,
                        store = store,
                    )
                    HorizontalDivider(color = PB.Line, thickness = 1.dp)
                    ParamsBar(
                        profileOf(state.ui.sceneId),
                        if (state.camera.connected) store.cameraController?.exposure else null,
                        focusPointSelected = state.camera.connected && store.cameraController?.exposure?.spotFocus == true,
                        focusPointEnabled = state.camera.connected && store.cameraController?.let { !it.capturing && !it.halfPressHeld && !it.focusPointBusy } == true,
                        onToggleFocusPoint = { store.cameraController?.setFocusPointMode(store.cameraController?.exposure?.spotFocus != true) },
                        orientationLocked = orientationLocked,
                        onToggleOrientationLock = toggleOrientationLock,
                        safeShutterWarning = if (state.camera.connected) {
                            store.safeShutterWarning(store.cameraController?.exposure)
                        } else {
                            null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    LiveSidebar(
                        state,
                        project?.name ?: "实时取景",
                        photos,
                        Modifier.fillMaxWidth().weight(0.5f),
                        stacked = true,
                        store = store,
                        sidebarMode = sidebarMode,
                        onSidebarMode = switchSidebarMode,
                        poseFolderId = poseFolderId,
                        onPoseFolder = openPoseFolder,
                    )
                }
            } else {
                Row(Modifier.fillMaxSize()) {
                    Viewfinder(
                        state,
                        Modifier.weight(1f).fillMaxHeight().padding(start = 12.dp, top = 12.dp, bottom = 12.dp, end = 10.dp),
                        overlayParams = true,
                        orientationLocked = orientationLocked,
                        onToggleOrientationLock = toggleOrientationLock,
                        store = store,
                    )
                    LiveSidebar(
                        state,
                        project?.name ?: "实时取景",
                        photos,
                        Modifier.width(192.dp).fillMaxHeight(),
                        stacked = false,
                        store = store,
                        sidebarMode = sidebarMode,
                        onSidebarMode = switchSidebarMode,
                        poseFolderId = poseFolderId,
                        onPoseFolder = openPoseFolder,
                    )
                }
            }
        }
        state.ui.livePanel?.let { panel -> LivePanelDialog(panel, state, store) }
    }
}

@Composable
private fun Viewfinder(
    state: AppState,
    modifier: Modifier,
    overlayParams: Boolean,
    orientationLocked: Boolean,
    onToggleOrientationLock: () -> Unit,
    store: Store,
) {
    val profile = profileOf(state.ui.sceneId)
    val connected = state.camera.connected
    val camera = store.cameraController
    val liveFrame = camera?.liveFrame
    val frameSourceSize = liveFrame?.bitmap?.let { IntSize(it.width, it.height) }
    val previewBitmap = camera?.liveLookPreview ?: liveFrame?.bitmap
    val safeShutterWarning = if (connected) store.safeShutterWarning(camera?.exposure) else null
    val liveStatus = camera?.liveStatus
    val fetchingPhoto = connected && liveStatus?.startsWith("正在取图") == true
    val monitor = state.ui.liveMonitor
    val monitorOutput = camera?.liveMonitorOutput?.takeIf { liveFrame != null && it.mode == monitor.mode }
    val shape = RoundedCornerShape(8.dp)
    val spotSelected = connected && camera?.exposure?.spotFocus == true
    val spotEnabled = connected && camera?.let { !it.capturing && !it.halfPressHeld && !it.focusPointBusy } == true
    Box(modifier) {
        Box(
            Modifier
                .fillMaxSize()
                .clip(shape)
                .background(Color(0xFF10151C))
                .border(1.dp, Color.White.copy(alpha = 0.16f), shape)
                .then(
                    if (state.ui.poseOverlay.active) {
                        Modifier.pointerInput(state.ui.poseOverlay.packId, state.ui.poseOverlay.viewId) {
                            val scope = this
                            detectTransformGestures { centroid, pan, zoom, _ ->
                                val current = store.state.ui.poseOverlay
                                if (!current.active) return@detectTransformGestures
                                val width = scope.size.width.toFloat()
                                val height = scope.size.height.toFloat()
                                val next = current.transformedByGesture(
                                    viewWidth = width,
                                    viewHeight = height,
                                    centroidX = centroid.x,
                                    centroidY = centroid.y,
                                    panX = pan.x,
                                    panY = pan.y,
                                    zoom = zoom,
                                )
                                if (next != current) store.dispatch(Action.SetPoseOverlay(next))
                            }
                        }
                    } else {
                        Modifier
                    },
                ),
        ) {
            if (liveFrame != null) {
                Image(
                    bitmap = (previewBitmap ?: liveFrame.bitmap).asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (spotSelected) {
                                Modifier.pointerInput(camera) {
                                    detectTapGestures { offset ->
                                        val activeCamera = camera ?: return@detectTapGestures
                                        val frame = activeCamera.liveFrame ?: return@detectTapGestures
                                        val sourceWidth = frame.bitmap.width.toFloat()
                                        val sourceHeight = frame.bitmap.height.toFloat()
                                        if (sourceWidth <= 0f || sourceHeight <= 0f) return@detectTapGestures
                                        val shown = fitRect(sourceWidth, sourceHeight, size.width.toFloat(), size.height.toFloat())
                                        if (shown.width <= 0f || shown.height <= 0f) return@detectTapGestures
                                        if (!shown.containsTap(offset.x, offset.y)) return@detectTapGestures
                                        val nx = ((offset.x - shown.left) / shown.width).coerceIn(0f, 1f)
                                        val ny = ((offset.y - shown.top) / shown.height).coerceIn(0f, 1f)
                                        activeCamera.touchFocus(nx, ny)
                                    }
                                }
                            } else {
                                Modifier
                            },
                        ),
                    contentScale = ContentScale.Fit,
                )
            } else {
                Image(
                    painter = painterResource(assetRes(profile.src)),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
            if (liveFrame != null) {
                if (monitor.mode != null && monitorOutput != null) {
                    Image(
                        bitmap = monitorOutput.overlay.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                }
                if (monitor.aspectMask != null) {
                    AspectMaskOverlay(monitor.aspectMask, frameSourceSize)
                }
            }
            camera?.doubleExposureGhost?.let { ghost ->
                Image(
                    bitmap = ghost.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = 0.5f },
                    contentScale = ContentScale.Fit,
                )
            }
            GuideOverlay(state.ui.guideId, frameSourceSize)
            PosesOverlay(state.ui.poseOverlay, store.posePacks, store.poseLoader)

            val rotation = LocalLiveRotation.current
            if (connected && (liveFrame == null || fetchingPhoto)) {
                val message = if (fetchingPhoto) {
                    "正在取图，请稍等…"
                } else {
                    liveStatus?.takeIf { it.isNotBlank() } ?: "等待实时取景"
                }
                RotatedLiveOverlay(rotation, Modifier.align(Alignment.Center)) {
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.Black.copy(alpha = 0.55f))
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text(
                            message,
                            style = T.caption.copy(color = Color.White.copy(alpha = 0.92f)),
                        )
                    }
                }
            }

            val hasFocus = connected && liveFrame != null && liveFrame.focus.isNotEmpty()
            if (hasFocus) {
                FocusOverlay(liveFrame, liveFrame.focused)
            }

            if (connected && liveFrame != null) {
                camera?.liveHistogram?.let { histogram ->
                    val histogramModifier = when (rotation) {
                        90 -> Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 12.dp)
                        -90 -> Modifier.align(Alignment.TopStart).padding(start = 12.dp, top = 12.dp)
                        else -> Modifier.align(Alignment.TopEnd).padding(top = 12.dp, end = 12.dp)
                    }
                    RotatedLiveOverlay(rotation, histogramModifier) {
                        LiveHistogramOverlay(histogram)
                    }
                }
            }

            if (overlayParams) {
                val paramsModifier = when (rotation) {
                    90 -> Modifier.align(Alignment.TopCenter).padding(top = 12.dp)
                    -90 -> Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)
                    else -> Modifier.align(Alignment.CenterStart).padding(start = 12.dp)
                }
                RotatedLiveOverlay(rotation, paramsModifier) {
                    ParamsOverlay(
                        profile,
                        if (connected) camera?.exposure else null,
                        focusPointSelected = spotSelected,
                        focusPointEnabled = spotEnabled,
                        onToggleFocusPoint = { camera?.setFocusPointMode(camera?.exposure?.spotFocus != true) },
                        orientationLocked = orientationLocked,
                        onToggleOrientationLock = onToggleOrientationLock,
                        safeShutterWarning = safeShutterWarning,
                    )
                }
            }

            if (!connected) {
                Box(
                    Modifier.fillMaxSize().background(Color(0xFF0B0F15).copy(alpha = 0.92f)),
                    contentAlignment = Alignment.Center,
                ) {
                    RotatedLiveOverlay(rotation) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(PBIcons.unlink, null, Modifier.size(30.dp), tint = PB.Warning)
                            Spacer(Modifier.height(10.dp))
                        Text("相机未连接", style = T.sectionTitle.copy(color = Color.White))
                        Spacer(Modifier.height(4.dp))
                        Text("检查连接后，点控制栏的连接按钮。", style = T.caption.copy(color = Color.White.copy(alpha = 0.7f)))
                        }
                    }
                }
            }
            if (camera?.unlimitedSeries == true) {
                RotatedLiveOverlay(
                    rotation,
                    Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 12.dp),
                ) {
                    PbButton(
                        "已完成退出",
                        kind = PbBtnKind.PRIMARY,
                        enabled = !camera.finishingSeries,
                        onClick = camera::finishUnlimitedSeries,
                    )
                }
            }
        }
    }
}

@Composable
private fun FocusPointButton(
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val shape = RoundedCornerShape(if (compact) 14.dp else 7.dp)
    Row(
        modifier
            .then(if (compact) Modifier.height(28.dp) else Modifier)
            .clip(shape)
            .background(if (selected) Color(0xFF0A0E14) else Color.White.copy(alpha = 0.12f))
            .border(
                1.dp,
                if (selected) Color.White.copy(alpha = 0.6f) else Color.White.copy(alpha = 0.24f),
                shape,
            )
            .clickable(enabled = enabled) { onClick() }
            .padding(
                horizontal = if (compact) 10.dp else 9.dp,
                vertical = if (compact) 0.dp else 5.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "手动对焦点",
            style = T.micro.copy(
                fontSize = if (compact) 11.sp else 10.5.sp,
                color = if (selected) Color.White else Color.White.copy(alpha = 0.55f),
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            ),
        )
    }
}

@Composable
private fun OrientationLockButton(
    locked: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val shape = RoundedCornerShape(if (compact) 14.dp else 7.dp)
    val contentColor = if (locked) PB.OnAccent else Color.White.copy(alpha = 0.72f)
    Row(
        modifier
            .then(if (compact) Modifier.height(28.dp) else Modifier)
            .clip(shape)
            .background(if (locked) PB.Accent else Color.White.copy(alpha = 0.12f))
            .border(1.dp, if (locked) PB.Accent else Color.White.copy(alpha = 0.24f), shape)
            .clickable { onToggle() }
            .padding(
                horizontal = if (compact) 10.dp else 9.dp,
                vertical = if (compact) 0.dp else 5.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            if (locked) PBIcons.lock else PBIcons.unlock,
            contentDescription = "固定方向",
            modifier = Modifier.size(if (compact) 13.dp else 12.dp),
            tint = contentColor,
        )
        Spacer(Modifier.width(4.dp))
        Text(
            "固定方向",
            style = T.micro.copy(
                fontSize = if (compact) 11.sp else 10.5.sp,
                color = contentColor,
                fontWeight = if (locked) FontWeight.SemiBold else FontWeight.Normal,
            ),
        )
    }
}

@Composable
private fun FocusOverlay(frame: CameraController.LiveFrame, focused: Boolean) {
    Canvas(Modifier.fillMaxSize()) {
        val shown = fitRect(frame.bitmap.width.toFloat(), frame.bitmap.height.toFloat(), size.width, size.height)
        fun boxOf(rect: SonyLiveView.FocusRect): Pair<Offset, Size> {
            val topLeft = Offset(shown.left + rect.left * shown.width, shown.top + rect.top * shown.height)
            val bounds = Size((rect.right - rect.left) * shown.width, (rect.bottom - rect.top) * shown.height)
            return topLeft to bounds
        }
        val halo = Color.Black.copy(alpha = 0.7f)
        frame.focus.forEach { rect ->
            val (topLeft, bounds) = boxOf(rect)
            val width = when (rect.kind) {
                SonyLiveView.FocusKind.PHASE -> 2.dp.toPx()
                SonyLiveView.FocusKind.OTHER -> 3.dp.toPx()
                else -> 4.dp.toPx()
            }
            drawRect(halo, topLeft, bounds, style = Stroke(width))
        }
        frame.focus.forEach { rect ->
            val (topLeft, bounds) = boxOf(rect)
            val width = when (rect.kind) {
                SonyLiveView.FocusKind.PHASE -> 1.25.dp.toPx()
                SonyLiveView.FocusKind.OTHER -> 1.5.dp.toPx()
                else -> 2.dp.toPx()
            }
            val color = if (rect.focused || focused) PB.Success else Color.White
            drawRect(color, topLeft, bounds, style = Stroke(width))
        }
    }
}

@Composable
private fun LiveHistogramOverlay(histogram: LiveHistogram, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(7.dp)
    Column(
        modifier
            .clip(shape)
            .background(Color.Black.copy(alpha = 0.42f))
            .border(1.dp, Color.White.copy(alpha = 0.24f), shape)
            .padding(horizontal = 7.dp, vertical = 5.dp),
    ) {
        Text(
            "亮度直方图",
            style = T.micro.copy(fontSize = 9.sp, color = Color.White.copy(alpha = 0.78f)),
        )
        Spacer(Modifier.height(3.dp))
        Canvas(Modifier.width(112.dp).height(44.dp)) {
            val w = size.width
            val h = size.height
            val grid = Color.White.copy(alpha = 0.12f)
            for (i in 1..3) {
                val fx = w * i / 4f
                drawLine(grid, Offset(fx, 0f), Offset(fx, h), strokeWidth = 1f)
            }
            drawLine(grid, Offset(0f, h * 0.5f), Offset(w, h * 0.5f), strokeWidth = 1f)
            val values = histogram.luma
            if (values.isEmpty()) return@Canvas
            val peak = (values.maxOrNull() ?: 1).coerceAtLeast(1).toFloat()
            val path = Path()
            path.moveTo(0f, h)
            for (i in values.indices) {
                val x = w * i / (values.size - 1).toFloat()
                val y = h * (1f - sqrt(values[i] / peak))
                path.lineTo(x, y)
            }
            path.lineTo(w, h)
            path.close()
            drawPath(path, Color.White.copy(alpha = 0.74f))
        }
    }
}

@Composable
private fun RotatedLiveOverlay(
    rotation: Int,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    if (rotation == 0) {
        Box(modifier) { content() }
        return
    }
    Layout(content = content, modifier = modifier) { measurables, constraints ->
        val placeable = measurables.first().measure(constraints.copy(minWidth = 0, minHeight = 0))
        val width = placeable.width
        val height = placeable.height
        layout(height, width) {
            placeable.placeWithLayer(
                x = (height - width) / 2,
                y = (width - height) / 2,
            ) {
                rotationZ = rotation.toFloat()
                transformOrigin = TransformOrigin.Center
            }
        }
    }
}

@Composable
private fun ParamsOverlay(
    profile: SceneProfile,
    exposure: ExposureReadout?,
    focusPointSelected: Boolean,
    focusPointEnabled: Boolean,
    onToggleFocusPoint: () -> Unit,
    orientationLocked: Boolean,
    onToggleOrientationLock: () -> Unit,
    safeShutterWarning: String? = null,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(7.dp)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (safeShutterWarning != null) {
            Row(
                Modifier
                    .clip(shape)
                    .background(PB.Warning.copy(alpha = 0.22f))
                    .border(1.dp, PB.Warning.copy(alpha = 0.7f), shape)
                    .padding(horizontal = 9.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "安全快门 · $safeShutterWarning",
                    style = T.micro.copy(fontSize = 10.5.sp, color = PB.Warning, fontWeight = FontWeight.Medium),
                )
            }
        }
        paramRows(profile, exposure).forEach { (label, value) ->
            Row(
                Modifier
                    .clip(shape)
                    .background(Color.Black.copy(alpha = 0.26f))
                    .border(1.dp, Color.White.copy(alpha = 0.24f), shape)
                    .padding(horizontal = 9.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, style = T.micro.copy(fontSize = 10.5.sp, color = Color.White.copy(alpha = 0.72f)))
                Spacer(Modifier.width(10.dp))
                Text(value, style = T.micro.copy(fontSize = 10.5.sp, color = Color.White.copy(alpha = 0.72f)))
            }
        }
        FocusPointButton(
            selected = focusPointSelected,
            enabled = focusPointEnabled,
            onClick = onToggleFocusPoint,
        )
        OrientationLockButton(
            locked = orientationLocked,
            onToggle = onToggleOrientationLock,
        )
    }
}

private fun paramRows(profile: SceneProfile, exposure: ExposureReadout?): List<Pair<String, String>> {
    fun live(text: String?): String? = text?.takeIf { it != "—" }
    return listOf(
        "快门" to (live(exposure?.shutterText) ?: profile.shutter),
        "光圈" to (live(exposure?.apertureText) ?: profile.aperture),
        "ISO" to (live(exposure?.isoText) ?: profile.iso),
        "焦距" to (live(exposure?.focalLengthText) ?: "—"),
        "白平衡" to (live(exposure?.whiteBalanceText) ?: profile.wb),
        "创意风格" to (live(exposure?.creativeStyleText) ?: profile.style),
    )
}

@Composable
private fun ParamsBar(
    profile: SceneProfile,
    exposure: ExposureReadout?,
    focusPointSelected: Boolean,
    focusPointEnabled: Boolean,
    onToggleFocusPoint: () -> Unit,
    orientationLocked: Boolean,
    onToggleOrientationLock: () -> Unit,
    safeShutterWarning: String? = null,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.background(PB.Panel).padding(horizontal = 12.dp, vertical = 8.dp)
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        paramRows(profile, exposure).forEach { (label, value) ->
            Row(
                Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(Color.Black.copy(alpha = 0.18f))
                    .border(1.dp, Color.White.copy(alpha = 0.24f), RoundedCornerShape(7.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    label,
                    style = T.micro.copy(fontSize = 9.5.sp, color = Color.White.copy(alpha = 0.62f)),
                )
                Spacer(Modifier.width(6.dp))
                Text(value, style = T.numeric.copy(fontSize = 10.5.sp, color = Color.White))
            }
        }
        if (safeShutterWarning != null) {
            Row(
                Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(PB.Warning.copy(alpha = 0.2f))
                    .border(1.dp, PB.Warning.copy(alpha = 0.7f), RoundedCornerShape(7.dp))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("安全快门", style = T.micro.copy(fontSize = 9.5.sp, color = PB.Warning))
                Spacer(Modifier.width(6.dp))
                Text(safeShutterWarning, style = T.numeric.copy(fontSize = 10.5.sp, color = PB.Warning))
            }
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalAlignment = Alignment.Start,
        ) {
            FocusPointButton(
                selected = focusPointSelected,
                enabled = focusPointEnabled,
                onClick = onToggleFocusPoint,
                compact = true,
            )
            OrientationLockButton(
                locked = orientationLocked,
                onToggle = onToggleOrientationLock,
                compact = true,
            )
        }
    }
}

@Composable
private fun GuideOverlay(guideId: String, sourceSize: IntSize?) {
    if (guideId == "none") return
    Canvas(Modifier.fillMaxSize()) {
        val shown = overlayFitRect(sourceSize, size.width, size.height)
        val line = Color.White.copy(alpha = 0.34f)
        val sw = 1f
        when (guideId) {
            "thirds" -> {
                for (i in 1..2) {
                    val x = shown.left + shown.width * i / 3f
                    val y = shown.top + shown.height * i / 3f
                    drawLine(line, Offset(x, shown.top), Offset(x, shown.bottom), sw)
                    drawLine(line, Offset(shown.left, y), Offset(shown.right, y), sw)
                }
            }
            "grid" -> {
                for (i in 1..5) {
                    val x = shown.left + shown.width * i / 6f
                    val y = shown.top + shown.height * i / 6f
                    drawLine(line, Offset(x, shown.top), Offset(x, shown.bottom), sw)
                    drawLine(line, Offset(shown.left, y), Offset(shown.right, y), sw)
                }
            }
            "diagonal" -> {
                drawLine(line, Offset(shown.left, shown.top), Offset(shown.right, shown.bottom), sw)
                drawLine(line, Offset(shown.right, shown.top), Offset(shown.left, shown.bottom), sw)
            }
            "center" -> {
                val centerX = shown.left + shown.width / 2f
                val centerY = shown.top + shown.height / 2f
                drawLine(line, Offset(centerX, shown.top), Offset(centerX, shown.bottom), sw)
                drawLine(line, Offset(shown.left, centerY), Offset(shown.right, centerY), sw)
                drawCircle(line, radius = min(shown.width, shown.height) * 0.16f, center = Offset(centerX, centerY), style = Stroke(sw))
            }
        }
    }
}

@Composable
private fun AspectMaskOverlay(aspect: Float, sourceSize: IntSize?) {
    Canvas(Modifier.fillMaxSize()) {
        val shown = overlayFitRect(sourceSize, size.width, size.height)
        val area = MonitorRect(shown.left, shown.top, shown.width, shown.height)
        val target = monitorAspectRect(area, aspect)
        if (target.width <= 0f || target.height <= 0f) return@Canvas
        val mask = Color.Black.copy(alpha = 0.58f)
        val topHeight = (target.top - shown.top).coerceAtLeast(0f)
        val bottomHeight = (shown.bottom - target.bottom).coerceAtLeast(0f)
        val leftWidth = (target.left - shown.left).coerceAtLeast(0f)
        val rightWidth = (shown.right - target.right).coerceAtLeast(0f)
        if (topHeight > 0f) drawRect(mask, Offset(shown.left, shown.top), Size(shown.width, topHeight))
        if (bottomHeight > 0f) drawRect(mask, Offset(shown.left, target.bottom), Size(shown.width, bottomHeight))
        if (leftWidth > 0f) drawRect(mask, Offset(shown.left, target.top), Size(leftWidth, target.height))
        if (rightWidth > 0f) drawRect(mask, Offset(target.right, target.top), Size(rightWidth, target.height))
        drawRect(
            color = Color.White.copy(alpha = 0.5f),
            topLeft = Offset(target.left, target.top),
            size = Size(target.width, target.height),
            style = Stroke(1.2.dp.toPx()),
        )
    }
}

@Composable
private fun PosesOverlay(
    overlay: PoseOverlaySettings,
    packs: List<PosePack>,
    loader: PoseArtworkLoader,
) {
    if (!overlay.active) return
    val pack = packs.firstOrNull { it.id == overlay.packId } ?: return
    val view = pack.views.firstOrNull { it.id == overlay.viewId } ?: return
    val clean = overlay.sanitized()
    val liveRotation = LocalLiveRotation.current
    val artwork = view.artwork
    val isZppose = artwork is PoseArtwork.ZpposeEntry
    val poseColor = if (isZppose) clean.color else PoseColor.AMBER
    val poseAlpha = if (isZppose) PoseAlphaLevel.forAlpha(clean.alpha) else PoseAlphaLevel.A60
    val bitmap by produceState<Bitmap?>(
        initialValue = loader.peek(artwork, POSE_OVERLAY_MAX_SIDE, poseColor, poseAlpha),
        artwork,
        loader,
        poseColor,
        poseAlpha,
    ) {
        value = withContext(Dispatchers.IO) {
            loader.load(artwork, POSE_OVERLAY_MAX_SIDE, poseColor, poseAlpha)
        }
    }
    val image = bitmap ?: return
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                translationX = clean.offsetX * size.width
                translationY = clean.offsetY * size.height
            },
    ) {
        Image(
            bitmap = image.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = if (isZppose) 1f else clean.alpha
                    scaleX = clean.scale * if (clean.mirror) -1f else 1f
                    scaleY = clean.scale
                    rotationZ = clean.rotationDeg + liveRotation.toFloat()
                },
            contentScale = ContentScale.Fit,
        )
    }
}

@Composable
private fun LiveSidebar(
    state: AppState,
    title: String,
    photos: List<Photo>,
    modifier: Modifier,
    stacked: Boolean,
    store: Store,
    sidebarMode: LiveSidebarTab,
    onSidebarMode: (LiveSidebarTab) -> Unit,
    poseFolderId: String?,
    onPoseFolder: (String?) -> Unit,
) {
    val rotation = LocalLiveRotation.current
    if (rotation != 0 && !stacked) {
        BoxWithConstraints(modifier.background(PB.Panel)) {
            val logicalWidth = maxHeight
            val logicalHeight = maxWidth
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .requiredSize(width = logicalWidth, height = logicalHeight)
                        .graphicsLayer { rotationZ = rotation.toFloat() },
                ) {
                    LiveSidebarStrip(state, title, photos, store, sidebarMode, onSidebarMode, poseFolderId, onPoseFolder)
                }
            }
        }
        return
    }
    Column(modifier.background(PB.Panel)) {
        Row(
            Modifier.fillMaxWidth().height(if (stacked) 52.dp else 48.dp).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PbIconButton(PBIcons.back, onClick = { store.dispatch(Action.BackFromLive) }, size = 32.dp)
            Spacer(Modifier.width(4.dp))
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                Column {
                    Text(
                        "实时取景",
                        style = T.body.copy(fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                    )
                    Text(
                        title,
                        style = T.micro,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            StatusChip(state.camera.connected)
        }
        if (!stacked) {
            HorizontalDivider(color = PB.Line, thickness = 1.dp)
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LiveMoreButton(store, Modifier.weight(1f))
                CameraConnectionButton(store, compact = true)
            }
            HorizontalDivider(color = PB.Line, thickness = 1.dp)
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SidebarTabs(sidebarMode, onSidebarMode, Modifier.weight(1f).horizontalScroll(rememberScrollState()))
            if (stacked) {
                LiveMoreButton(store, compact = true)
                Spacer(Modifier.width(4.dp))
                CameraConnectionButton(store, compact = true)
                Spacer(Modifier.width(4.dp))
                LiveShutterButton(store, compact = true)
            }
        }
        val seriesStatus = store.cameraController?.seriesStatus
        val seriesMessage = seriesStatus ?: store.cameraController?.seriesResult
        if (seriesMessage != null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    Text(seriesMessage, style = T.micro, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (store.cameraController?.canCancelSeries == true) {
                    PbButton("取消", height = 28.dp) { store.cameraController?.cancelSeries() }
                }
            }
        }
        store.liveLook?.let { look ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "实时滤镜 · ${look.label} ${(look.amount * 100f).roundToInt()}% · 快门后写入配方",
                    style = T.micro.copy(color = PB.Accent),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (sidebarMode == LiveSidebarTab.RECENT) {
            Text(
                "${photos.size} 张" + if (store.libraryLoading) "…" else "",
                style = T.micro.copy(fontSize = 9.5.sp),
                maxLines = 1,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, top = 2.dp),
            )
        }
        if (sidebarMode == LiveSidebarTab.POSE) {
            PoseSidebarContent(
                state = state,
                store = store,
                folderId = poseFolderId,
                onOpenFolder = onPoseFolder,
                horizontal = stacked,
                modifier = Modifier.fillMaxWidth().weight(1f),
            )
        } else if (sidebarMode == LiveSidebarTab.LOOK) {
            LiveLookSidebarContent(
                store = store,
                horizontal = stacked,
                modifier = Modifier.fillMaxWidth().weight(1f),
            )
        } else if (photos.isEmpty()) {
            Column(
                Modifier.fillMaxWidth().weight(1f).padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(PBIcons.image, null, Modifier.size(24.dp), tint = PB.Dim)
                Spacer(Modifier.height(10.dp))
                Text(
                    if (state.projectId == null) "先在项目页选择或创建项目，拍摄会直接入库。" else "还没有照片，连接相机后即可拍摄。",
                    style = T.micro,
                )
            }
        } else if (stacked) {
            val listState = androidx.compose.foundation.lazy.rememberLazyListState()
            androidx.compose.runtime.LaunchedEffect(photos.firstOrNull()?.id) {
                listState.animateScrollToItem(0)
            }
            androidx.compose.foundation.lazy.LazyRow(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 12.dp, end = 12.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(photos.take(10), key = { it.id }) { photo ->
                    RecentCard(photo, 132.dp) { store.dispatch(Action.OpenPhoto(photo.id)) }
                }
            }
        } else {
            val listState = androidx.compose.foundation.lazy.rememberLazyListState()
            androidx.compose.runtime.LaunchedEffect(photos.firstOrNull()?.id) {
                listState.animateScrollToItem(0)
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 12.dp, end = 12.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(photos.take(6), key = { it.id }) { photo ->
                    RecentCard(photo, null) { store.dispatch(Action.OpenPhoto(photo.id)) }
                }
            }
        }
        if (!stacked) {
            HorizontalDivider(color = PB.Line, thickness = 1.dp)
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LiveShutterButton(store, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun LiveSidebarStrip(
    state: AppState,
    title: String,
    photos: List<Photo>,
    store: Store,
    sidebarMode: LiveSidebarTab,
    onSidebarMode: (LiveSidebarTab) -> Unit,
    poseFolderId: String?,
    onPoseFolder: (String?) -> Unit,
) {
    val connected = state.camera.connected
    val seriesStatus = store.cameraController?.seriesStatus
    val seriesMessage = seriesStatus ?: store.cameraController?.seriesResult
    Column(Modifier.fillMaxSize().background(PB.Panel)) {
        Row(
            Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PbIconButton(
                PBIcons.back,
                onClick = { store.dispatch(Action.BackFromLive) },
                size = 30.dp,
                iconSize = 18.dp,
            )
            Spacer(Modifier.width(4.dp))
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.widthIn(max = 108.dp)) {
                    Text(
                        "实时取景",
                        style = T.body.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                        maxLines = 1,
                    )
                    Text(
                        title,
                        style = T.micro.copy(fontSize = 9.sp),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                StatusChip(connected)
                Spacer(Modifier.width(8.dp))
                if (seriesMessage != null) {
                    Text(
                        seriesMessage,
                        style = T.micro,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 150.dp),
                    )
                    if (store.cameraController?.canCancelSeries == true) {
                        Spacer(Modifier.width(4.dp))
                        PbButton("取消", height = 28.dp) { store.cameraController?.cancelSeries() }
                    }
                    Spacer(Modifier.width(8.dp))
                }
                SidebarTabs(sidebarMode, onSidebarMode, Modifier)
                if (sidebarMode == LiveSidebarTab.RECENT) {
                    Text("  ${photos.size} 张", style = T.micro)
                }
            }
            Spacer(Modifier.width(8.dp))
            LiveMoreButton(store, compact = true)
            Spacer(Modifier.width(6.dp))
            CameraConnectionButton(store, compact = true)
            Spacer(Modifier.width(6.dp))
            LiveShutterButton(store, compact = true)
        }
        HorizontalDivider(color = PB.Line, thickness = 1.dp)
        store.liveLook?.let { look ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "实时滤镜 · ${look.label} ${(look.amount * 100f).roundToInt()}% · 快门后写入配方",
                    style = T.micro.copy(color = PB.Accent),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (sidebarMode == LiveSidebarTab.POSE) {
            PoseSidebarContent(
                state = state,
                store = store,
                folderId = poseFolderId,
                onOpenFolder = onPoseFolder,
                horizontal = true,
                modifier = Modifier.fillMaxWidth().weight(1f),
            )
        } else if (sidebarMode == LiveSidebarTab.LOOK) {
            LiveLookSidebarContent(
                store = store,
                horizontal = true,
                modifier = Modifier.fillMaxWidth().weight(1f),
            )
        } else if (photos.isEmpty()) {
            Box(
                Modifier.fillMaxWidth().weight(1f).padding(horizontal = 20.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (state.projectId == null) "先在项目页选择或创建项目，拍摄会直接入库。" else "还没有照片，连接相机后即可拍摄。",
                    style = T.micro,
                )
            }
        } else {
            val listState = androidx.compose.foundation.lazy.rememberLazyListState()
            androidx.compose.runtime.LaunchedEffect(photos.firstOrNull()?.id) {
                listState.animateScrollToItem(0)
            }
            androidx.compose.foundation.lazy.LazyRow(
                state = listState,
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(photos.take(10), key = { it.id }) { photo ->
                    RecentCard(photo, 168.dp) { store.dispatch(Action.OpenPhoto(photo.id)) }
                }
            }
        }
    }
}

@Composable
private fun StatusChip(connected: Boolean, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(CircleShape)
            .background(
                if (connected) PB.Success.copy(alpha = 0.13f) else PB.Warning.copy(alpha = 0.13f),
            )
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(if (connected) PB.Success else PB.Warning),
        )
        Spacer(Modifier.width(5.dp))
        Text(
            if (connected) "已连接" else "未连接",
            style = T.micro.copy(fontSize = 9.5.sp, color = if (connected) PB.Success else PB.Warning),
        )
    }
}

@Composable
private fun RecentCard(photo: Photo, width: androidx.compose.ui.unit.Dp?, onClick: () -> Unit) {
    val shaped = Modifier
        .then(if (width != null) Modifier.width(width) else Modifier.fillMaxWidth())
        .aspectRatio(4f / 3f)
        .clip(RoundedCornerShape(8.dp))
        .border(1.dp, PB.Line, RoundedCornerShape(8.dp))
        .clickable(onClick = onClick)
    Box(shaped) {
        PhotoImage(
            src = photo.src,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
        Box(
            Modifier
                .fillMaxWidth()
                .height(26.dp)
                .align(Alignment.BottomCenter)
                .background(Color.Black.copy(alpha = 0.42f)),
        )
        Text(
            photo.name,
            style = T.micro.copy(fontSize = 9.5.sp, color = Color.White),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(horizontal = 6.dp, vertical = 5.dp),
        )
    }
}

@Composable
private fun LiveShutterButton(store: Store, modifier: Modifier = Modifier, compact: Boolean = false) {
    PbButton(
        shutterButtonLabel(store.cameraController),
        modifier,
        icon = PBIcons.camera,
        iconOnly = compact,
        kind = PbBtnKind.PRIMARY,
        height = if (compact) 28.dp else 34.dp,
        enabled = shutterButtonEnabled(store.state.camera.connected, store.cameraController),
    ) { store.capturePhoto() }
}

@Composable
private fun LiveMoreButton(store: Store, modifier: Modifier = Modifier, compact: Boolean = false) {
    val ui = store.state.ui
    val active = ui.sceneId != null || store.multiframeCapturePlan != null ||
        ui.liveMonitor.active || store.safeShutterEnabled
    Box(modifier) {
        PbButton(
            "更多",
            if (compact) Modifier else Modifier.fillMaxWidth(),
            icon = PBIcons.chevronDown,
            iconOnly = compact,
            height = if (compact) 28.dp else 32.dp,
        ) { store.dispatch(Action.SetLivePanel("menu")) }
        if (active) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(4.dp)
                    .size(6.dp).clip(CircleShape).background(PB.Success),
            )
        }
    }
}

@Composable
private fun CameraConnectionButton(store: Store, modifier: Modifier = Modifier, compact: Boolean = false) {
    val connected = store.state.camera.connected
    PbButton(
        if (connected) "重新连接" else "连接相机",
        modifier = modifier,
        icon = PBIcons.link,
        iconOnly = compact,
        height = if (compact) 28.dp else 34.dp,
        kind = if (connected) PbBtnKind.SOFT else PbBtnKind.PRIMARY,
    ) { store.connectCamera() }
}

@Composable
private fun SidebarTabs(selected: LiveSidebarTab, select: (LiveSidebarTab) -> Unit, modifier: Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        SidebarModeButton("最近照片", selected == LiveSidebarTab.RECENT) { select(LiveSidebarTab.RECENT) }
        SidebarModeButton("姿势参考", selected == LiveSidebarTab.POSE) { select(LiveSidebarTab.POSE) }
        SidebarModeButton("实时滤镜", selected == LiveSidebarTab.LOOK) { select(LiveSidebarTab.LOOK) }
    }
}

@Composable
private fun SidebarModeButton(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        modifier
            .height(26.dp)
            .clip(shape)
            .then(
                if (selected) {
                    Modifier.background(Brush.verticalGradient(listOf(PB.Accent, PB.AccentPressed)))
                } else {
                    Modifier.background(PB.Panel2).border(1.dp, PB.Line, shape)
                },
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = T.caption.copy(
                fontSize = 11.sp,
                color = if (selected) PB.OnAccent else PB.Muted,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun PoseSidebarContent(
    state: AppState,
    store: Store,
    folderId: String?,
    onOpenFolder: (String?) -> Unit,
    horizontal: Boolean,
    modifier: Modifier = Modifier,
) {
    val packs = store.posePacks
    val overlay = state.ui.poseOverlay
    val pack = packs.firstOrNull { it.id == folderId }
    var adjusting by remember(overlay.packId, overlay.viewId) { mutableStateOf(false) }
    Column(modifier) {
        if (packs.isEmpty()) {
            Text("请在项目首页的「设置 → 姿势参考」中导入。", style = T.micro)
            return@Column
        }
        if (overlay.active) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PbButton(if (adjusting) "返回列表" else "调整", height = 28.dp, kind = PbBtnKind.SOFT) {
                    adjusting = !adjusting
                }
                PbButton("关闭叠加", height = 28.dp) { store.clearPoseSelection() }
            }
        }
        val content = Modifier.fillMaxWidth().weight(1f)
        when {
            adjusting && overlay.active -> PoseAdjustments(overlay, packs, store, content)
            pack != null -> PoseFolderViews(pack, overlay, store, onOpenFolder, horizontal, content)
            else -> PoseFolderList(packs, overlay, store, onOpenFolder, horizontal, content)
        }
    }
}

@Composable
private fun PoseFolderCover(pack: PosePack, store: Store, modifier: Modifier = Modifier) {
    val first = pack.views.firstOrNull()
    if (first == null) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Icon(PBIcons.folder, null, Modifier.size(18.dp), tint = PB.Dim)
        }
        return
    }
    PoseThumbnail(first, store.poseLoader, modifier)
}

@Composable
private fun PoseFolderList(
    packs: List<PosePack>,
    overlay: PoseOverlaySettings,
    store: Store,
    onOpenFolder: (String?) -> Unit,
    horizontal: Boolean,
    modifier: Modifier = Modifier,
) {
    if (horizontal) {
        androidx.compose.foundation.lazy.LazyRow(
            modifier = modifier,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            items(packs, key = { it.id }) { pack ->
                val active = overlay.packId == pack.id
                val shape = RoundedCornerShape(10.dp)
                Column(
                    Modifier
                        .width(132.dp)
                        .fillMaxHeight()
                        .clip(shape)
                        .background(if (active) PB.Accent.copy(alpha = 0.14f) else PB.Panel2)
                        .border(1.dp, if (active) PB.Accent.copy(alpha = 0.55f) else PB.Line, shape)
                        .clickable { onOpenFolder(pack.id) }
                        .padding(6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PoseFolderCover(pack, store, Modifier.fillMaxWidth().weight(1f))
                    Spacer(Modifier.height(4.dp))
                    Text(
                        pack.name,
                        style = T.caption.copy(fontSize = 10.5.sp, color = if (active) PB.Text else PB.Muted),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${pack.views.size} 个姿势" + if (active) " · 使用中" else "",
                        style = T.micro.copy(fontSize = 8.5.sp, color = if (active) PB.Accent else PB.Dim),
                        maxLines = 1,
                    )
                }
            }
        }
        return
    }
    LazyColumn(
        modifier = modifier,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 12.dp, end = 12.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(packs, key = { it.id }) { pack ->
            val active = overlay.packId == pack.id
            val shape = RoundedCornerShape(10.dp)
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .clip(shape)
                    .background(if (active) PB.Accent.copy(alpha = 0.14f) else PB.Panel2)
                    .border(1.dp, if (active) PB.Accent.copy(alpha = 0.55f) else PB.Line, shape)
                    .clickable { onOpenFolder(pack.id) }
                    .padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(PB.Canvas),
                ) {
                    PoseFolderCover(pack, store, Modifier.fillMaxSize())
                }
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        pack.name,
                        style = T.caption.copy(fontSize = 11.sp, lineHeight = 12.sp, color = if (active) PB.Text else PB.Muted),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        "${pack.views.size} 个姿势" + if (active) " · 使用中" else "",
                        style = T.micro.copy(fontSize = 9.sp, color = if (active) PB.Accent else PB.Dim),
                        maxLines = 1,
                    )
                }
                Icon(
                    PBIcons.chevronRight,
                    null,
                    Modifier.size(14.dp),
                    tint = if (active) PB.Accent else PB.Dim,
                )
            }
        }
    }
}

@Composable
private fun PoseFolderViews(
    pack: PosePack,
    overlay: PoseOverlaySettings,
    store: Store,
    onOpenFolder: (String?) -> Unit,
    horizontal: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(start = 6.dp, end = 10.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PbIconButton(PBIcons.back, onClick = { onOpenFolder(null) }, size = 26.dp, iconSize = 15.dp)
            Spacer(Modifier.width(2.dp))
            Text(
                pack.name,
                style = T.caption.copy(fontSize = 11.sp, color = PB.Text, fontWeight = FontWeight.Medium),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                "${pack.views.size} 个",
                style = T.micro.copy(fontSize = 9.sp),
                maxLines = 1,
            )
        }
        if (horizontal) {
            androidx.compose.foundation.lazy.LazyRow(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 10.dp, end = 10.dp, top = 2.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(pack.views, key = { it.id }) { view ->
                    val on = overlay.packId == pack.id && overlay.viewId == view.id
                    val shape = RoundedCornerShape(8.dp)
                    Column(
                        Modifier
                            .width(84.dp)
                            .fillMaxHeight()
                            .clip(shape)
                            .background(if (on) PB.Accent.copy(alpha = 0.16f) else PB.Panel2)
                            .border(1.dp, if (on) PB.Accent.copy(alpha = 0.6f) else PB.Line, shape)
                            .clickable { store.selectPoseView(pack.id, view.id) }
                            .padding(4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        PoseThumbnail(
                            view,
                            store.poseLoader,
                            Modifier.fillMaxWidth().weight(1f),
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            view.label,
                            style = T.micro.copy(fontSize = 8.5.sp, color = if (on) PB.Text else PB.Muted),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 10.dp, end = 10.dp, top = 2.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                items(pack.views.size) { index ->
                    val view = pack.views[index]
                    val on = overlay.packId == pack.id && overlay.viewId == view.id
                    val shape = RoundedCornerShape(8.dp)
                    Column(
                        Modifier
                            .clip(shape)
                            .background(if (on) PB.Accent.copy(alpha = 0.16f) else PB.Panel2)
                            .border(1.dp, if (on) PB.Accent.copy(alpha = 0.6f) else PB.Line, shape)
                            .clickable { store.selectPoseView(pack.id, view.id) }
                            .padding(3.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        PoseThumbnail(
                            view,
                            store.poseLoader,
                            Modifier.fillMaxWidth().height(46.dp),
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            view.label,
                            style = T.micro.copy(fontSize = 8.5.sp, color = if (on) PB.Text else PB.Muted),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveLookSidebarContent(
    store: Store,
    horizontal: Boolean,
    modifier: Modifier = Modifier,
) {
    val look = store.liveLook
    val builtinAll = store.builtinFilterList
    val categories = remember(builtinAll) { builtinAll.map { it.category }.distinct() }
    var category by remember(builtinAll) {
        mutableStateOf<String?>(if (categories.isEmpty()) LIVE_LOOK_USER_CATEGORY else categories.first())
    }
    var group by remember(builtinAll, category) { mutableStateOf<String?>(null) }
    val isUser = category == LIVE_LOOK_USER_CATEGORY
    val groups = remember(builtinAll, category) {
        if (category == LIVE_LOOK_USER_CATEGORY) {
            emptyList()
        } else {
            builtinAll.filter { category == null || it.category == category }.map { it.group }.distinct()
        }
    }
    val visible = remember(builtinAll, category, group) {
        if (category == LIVE_LOOK_USER_CATEGORY) {
            emptyList()
        } else {
            builtinAll.filter {
                (category == null || it.category == category) &&
                    (group == null || it.group == group)
            }
        }
    }
    val categoryItems = remember(categories) {
        buildList {
            if (categories.isNotEmpty()) {
                add(ChipItem("", "全部"))
                categories.forEach { add(ChipItem(it, it)) }
            }
            add(ChipItem(LIVE_LOOK_USER_CATEGORY, "LUT"))
        }
    }
    val groupItems = remember(groups) {
        listOf(ChipItem("", "全部分组")) + groups.map { ChipItem(it, it) }
    }
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PbButton("原图", height = 28.dp, kind = PbBtnKind.SOFT, enabled = look != null || store.liveLookPreparing) {
                store.updateLiveLook(null)
            }
            Spacer(Modifier.width(6.dp))
            PbChips(categoryItems, category ?: "", modifier = Modifier.weight(1f)) { chip ->
                category = chip.id.ifEmpty { null }
            }
        }
        val users = store.luts
        androidx.compose.runtime.key(category) {
            LazyVerticalGrid(
                columns = if (horizontal) GridCells.Adaptive(74.dp) else GridCells.Fixed(2),
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentPadding = PaddingValues(8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (look != null) {
                    item(span = { GridItemSpan(maxLineSpan) }) { LiveLookAmountSlider(store) }
                }
                if (groups.isNotEmpty()) {
                    item(key = "live-look-group-strip", span = { GridItemSpan(maxLineSpan) }) {
                        PbChips(groupItems, group ?: "") { chip -> group = chip.id.ifEmpty { null } }
                    }
                }
                if (isUser && users.isEmpty()) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text("请在项目首页的「设置 → 用户滤镜 LUT」中导入。", style = T.micro)
                    }
                } else if (isUser) {
                    items(users.size, key = { users[it].versionId }) { index ->
                        val asset = users[index]
                        LiveLookCell(
                            label = asset.name.substringBeforeLast('.', asset.name),
                            thumb = null,
                            badge = "LUT",
                            selected = look?.source == LiveLookSource.USER_LUT && look.asset.versionId == asset.versionId,
                        ) { store.selectLiveLookUser(asset) }
                    }
                } else {
                    items(visible.size, key = { visible[it].id }) { index ->
                        val entry = visible[index]
                        LiveLookCell(
                            label = entry.name,
                            thumb = entry.thumb,
                            selected = look?.source == LiveLookSource.BUILTIN_FILTER && look.filterId == entry.id,
                        ) { store.selectLiveLookBuiltin(entry.id) }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveLookAmountSlider(store: Store) {
    val look = store.liveLook ?: return
    PbParamSlider(
        label = "滤镜强度",
        value = look.amount * 100f,
        min = 0f,
        max = 100f,
        step = 5f,
        unit = "%",
        digits = 0,
        defaultValue = 75f,
        onValueChange = { value -> store.setLiveLookAmount(value / 100f) },
    )
}

@Composable
private fun LiveLookCell(
    label: String,
    thumb: String?,
    selected: Boolean,
    modifier: Modifier = Modifier,
    badge: String? = null,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(initialValue = null, thumb) {
        value =
            if (thumb == null) {
                null
            } else {
                withContext(Dispatchers.IO) {
                    runCatching {
                        context.assets.open(thumb).use { BitmapFactory.decodeStream(it) }
                    }.getOrNull()
                }
            }
    }
    val shape = RoundedCornerShape(8.dp)
    Column(
        modifier
            .clip(shape)
            .background(if (selected) PB.Accent.copy(alpha = 0.14f) else PB.Panel2)
            .border(if (selected) 2.dp else 1.dp, if (selected) PB.Accent else PB.Line, shape)
            .clickable(onClick = onClick)
            .padding(3.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(6.dp))
                .background(PB.Canvas),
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
            } else {
                Text(
                    badge ?: label,
                    style = if (badge != null) {
                        T.caption.copy(
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (selected) PB.Accent else PB.Muted,
                        )
                    } else {
                        T.micro.copy(color = if (selected) PB.Accent else PB.Muted)
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(3.dp))
        Text(
            label,
            style = T.micro.copy(
                fontSize = 9.5.sp,
                color = if (selected) PB.Accent else PB.Muted,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}


@Composable
private fun LivePanelDialog(panel: String, state: AppState, store: Store) {
    val close = { store.dispatch(Action.SetLivePanel(null)) }
    if (panel == "fn") {
        LiveMultiframeDialog(store, close)
        return
    }
    PbDialog(onDismiss = close, width = 460.dp) {
        when (panel) {
            "menu" -> MenuPanel(state, store, close)
            "scene" -> ScenePanel(state, store, close)
            "monitor" -> LiveMonitorPanel(state, store, close)
            "safe" -> SafeShutterPanel(store, close)
            "guide" -> GuidePanel(state, store, close)
            else -> close()
        }
    }
}

@Composable
private fun PanelHeader(title: String, subtitle: String, onClose: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = T.sectionTitle.copy(fontSize = 18.sp))
            Spacer(Modifier.height(3.dp))
            Text(subtitle, style = T.micro)
        }
        PbIconButton(PBIcons.close, onClick = onClose)
    }
}

@Composable
private fun MenuPanel(state: AppState, store: Store, close: () -> Unit) {
    PanelHeader("更多", "场景拍摄、功能拍摄、安全快门、实时监看与参考辅助线。", close)
    Spacer(Modifier.height(12.dp))
    val safeFocal = store.cameraController?.exposure
        ?.let { SafeShutter.effectiveFocalLength(it, store.safeShutterPolicy) }
    val safeSummary = if (store.safeShutterEnabled) {
        "开启 · " + (safeFocal?.let { "${it}mm" } ?: "焦距未知")
    } else {
        "关闭"
    }
    val rows = listOf(
        Triple("场景拍摄", SCENES.firstOrNull { it.id == state.ui.sceneId }?.label ?: "标准", "scene"),
        Triple("功能拍摄", store.multiframeCapturePlan?.mode?.label ?: "未配置", "fn"),
        Triple("安全快门", safeSummary, "safe"),
        Triple("实时监看", monitorSummary(state.ui.liveMonitor), "monitor"),
        Triple("参考辅助线", GUIDE_LABELS[state.ui.guideId] ?: "三分线", "guide"),
    )
    rows.forEach { (label, value, panel) ->
        Row(
            Modifier
                .fillMaxWidth()
                .padding(bottom = 6.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(PB.Panel2)
                .clickable { store.dispatch(Action.SetLivePanel(panel)) }
                .padding(horizontal = 12.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = T.control.copy(color = PB.Text))
            Spacer(Modifier.weight(1f))
            Text(value, style = T.caption)
            Spacer(Modifier.width(6.dp))
            Icon(PBIcons.chevronRight, null, Modifier.size(14.dp), tint = PB.Dim)
        }
    }
}

@Composable
private fun ScenePanel(state: AppState, store: Store, close: () -> Unit) {
    val applying = store.cameraController?.applyingScene == true
    PanelHeader(
        "场景拍摄",
        "连接相机并切到 M 档后，点选场景可写入快门、光圈、ISO、白平衡与创意风格。接着用普通快门拍摄。",
        close,
    )
    Spacer(Modifier.height(10.dp))
    val viewport = (LocalConfiguration.current.screenHeightDp - 205).coerceIn(120, 360).dp
    Column(Modifier.heightIn(max = viewport).verticalScroll(rememberScrollState())) {
        SCENES.forEach { scene ->
            val on = state.ui.sceneId == scene.id
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (on) PB.Accent.copy(alpha = 0.12f) else PB.Panel2)
                    .border(1.dp, if (on) PB.Accent.copy(alpha = 0.55f) else PB.Line, RoundedCornerShape(11.dp))
                    .clickable(enabled = !applying) { store.applyScene(scene.id) }
                    .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(86.dp).height(56.dp).clip(RoundedCornerShape(7.dp))) {
                    Image(
                        painter = painterResource(assetRes(scene.src)),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(scene.label, style = T.control.copy(color = PB.Text))
                    Spacer(Modifier.height(2.dp))
                    Text(scene.desc, style = T.micro)
                    Spacer(Modifier.height(3.dp))
                    Text("${scene.shutter} · ${scene.aperture} · ${scene.iso}", style = T.numeric.copy(fontSize = 10.sp))
                    Spacer(Modifier.height(2.dp))
                    Text("${scene.wb} · ${scene.style}", style = T.micro.copy(fontSize = 10.sp))
                }
                if (on) Text("当前", style = T.micro.copy(color = PB.Accent))
            }
        }
    }
    if (applying) {
        Spacer(Modifier.height(2.dp))
        Text("正在写入相机参数，请稍候…", style = T.micro.copy(color = PB.Accent))
        Spacer(Modifier.height(6.dp))
    }
    PbButton("恢复标准", Modifier.fillMaxWidth(), kind = PbBtnKind.SOFT, enabled = !applying) {
        store.applyScene(null)
    }
}

@Composable
internal fun PoseThumbnail(
    view: PoseView,
    loader: PoseArtworkLoader,
    modifier: Modifier = Modifier,
) {
    val artwork = view.artwork
    val bitmap by produceState<Bitmap?>(
        initialValue = loader.peek(artwork, POSE_THUMB_MAX_SIDE, PoseColor.AMBER, PoseAlphaLevel.FULL),
        artwork,
        loader,
    ) {
        value = withContext(Dispatchers.IO) {
            loader.load(artwork, POSE_THUMB_MAX_SIDE, PoseColor.AMBER, PoseAlphaLevel.FULL)
        }
    }
    val image = bitmap
    if (image != null) {
        Image(
            bitmap = image.asImageBitmap(),
            contentDescription = view.label,
            modifier = modifier,
            contentScale = ContentScale.Fit,
        )
    } else {
        Box(modifier, contentAlignment = Alignment.Center) {
            Icon(PBIcons.image, null, Modifier.size(16.dp), tint = PB.Dim)
        }
    }
}

@Composable
private fun PoseAdjustments(
    overlay: PoseOverlaySettings,
    packs: List<PosePack>,
    store: Store,
    modifier: Modifier,
) {
    val selectedPack = packs.firstOrNull { it.id == overlay.packId }
    Column(modifier.verticalScroll(rememberScrollState()).padding(8.dp)) {
        Text(poseOverlayLabel(overlay, packs) ?: "姿势参考", style = T.control)
        Text("仅用于构图，单指拖动、双指缩放。", style = T.micro)
        Spacer(Modifier.height(6.dp))
        if (selectedPack?.views?.any { it.artwork is PoseArtwork.ZpposeEntry } == true) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("颜色", style = T.micro.copy(color = PB.Muted))
                PbChips(
                    items = PoseColor.entries.map { color ->
                        ChipItem(color.name, color.label, color = Color(0xFF000000.toInt() or color.rgb))
                    },
                    selected = overlay.color.name,
                    modifier = Modifier.weight(1f),
                ) { chip ->
                    PoseColor.entries.firstOrNull { it.name == chip.id }?.let { color ->
                        store.dispatch(Action.SetPoseOverlay(overlay.copy(color = color)))
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
        PbParamSlider(
            label = "透明度",
            value = overlay.alpha * 100f,
            min = 25f,
            max = 85f,
            step = 5f,
            unit = "%",
            digits = 0,
            defaultValue = 60f,
            onValueChange = { value -> store.dispatch(Action.SetPoseOverlay(overlay.copy(alpha = value / 100f))) },
        )
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            PbButton(
                if (overlay.mirror) "取消镜像" else "水平镜像",
                Modifier.weight(1f),
                kind = if (overlay.mirror) PbBtnKind.SOFT else PbBtnKind.GHOST,
                height = 34.dp,
            ) { store.dispatch(Action.SetPoseOverlay(overlay.copy(mirror = !overlay.mirror))) }
            PbButton(
                "旋转 90°",
                Modifier.weight(1f),
                kind = if (overlay.rotationDeg % 360f != 0f) PbBtnKind.SOFT else PbBtnKind.GHOST,
                height = 34.dp,
            ) { store.dispatch(Action.SetPoseOverlay(overlay.copy(rotationDeg = overlay.rotationDeg + 90f))) }
        }
        Spacer(Modifier.height(6.dp))
        PbButton(
            "复位位置与大小",
            Modifier.fillMaxWidth(),
            kind = if (overlay.transformed) PbBtnKind.SOFT else PbBtnKind.GHOST,
            enabled = overlay.active && overlay.transformed,
            height = 34.dp,
        ) { store.dispatch(Action.SetPoseOverlay(overlay.resetTransform())) }
    }
}

@Composable
private fun MonitorLegend(color: Int, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(10.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(Color(color)),
        )
        Spacer(Modifier.width(4.dp))
        Text(label, style = T.micro.copy(fontSize = 9.5.sp))
    }
}

@Composable
private fun LiveMonitorPanel(state: AppState, store: Store, close: () -> Unit) {
    val settings = state.ui.liveMonitor
    PanelHeader("实时监看", "斑马纹和伪色仅用于取景。启用画幅遮罩后，拍照会把比例写入裁剪配方，保留完整原片。", close)
    Spacer(Modifier.height(10.dp))
    val modeIndex = when (settings.mode) {
        null -> 0
        LiveMonitorMode.ZEBRA -> 1
        LiveMonitorMode.FALSE_COLOR -> 2
    }
    PbSegmented(listOf("关闭", "斑马纹", "伪色"), modeIndex, Modifier.fillMaxWidth()) { index ->
        val mode = when (index) {
            1 -> LiveMonitorMode.ZEBRA
            2 -> LiveMonitorMode.FALSE_COLOR
            else -> null
        }
        store.setLiveMonitor(settings.copy(mode = mode))
    }
    when (settings.mode) {
        LiveMonitorMode.ZEBRA -> {
            Spacer(Modifier.height(8.dp))
            PbParamSlider(
                label = "高光阈值",
                value = settings.zebraThreshold * 100f,
                min = 85f,
                max = 100f,
                step = 1f,
                unit = "%",
                digits = 0,
                defaultValue = 95f,
                onValueChange = { value -> store.setLiveMonitor(settings.copy(zebraThreshold = value / 100f)) },
            )
        }
        LiveMonitorMode.FALSE_COLOR -> {
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                MonitorLegend(FALSE_COLOR_DARK, "暗部")
                MonitorLegend(FALSE_COLOR_SHADOW, "中暗")
                MonitorLegend(FALSE_COLOR_MID, "中亮")
                MonitorLegend(FALSE_COLOR_HIGH, "高光")
                MonitorLegend(FALSE_COLOR_CLIP, "近白")
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "按显示亮度分档：蓝 → 绿 → 黄 → 橙 → 红，越红越亮。",
                style = T.micro.copy(fontSize = 9.5.sp),
            )
        }
        null -> Unit
    }
    Spacer(Modifier.height(12.dp))
    Text("画幅遮罩", style = T.control.copy(color = PB.Text))
    Spacer(Modifier.height(6.dp))
    val aspectItems = listOf(ChipItem("off", "关闭")) + frameAspectPresets.keys.map { ChipItem(it, it) }
    val selectedAspectId = settings.aspectMask?.let(::monitorAspectLabel) ?: "off"
    PbChips(aspectItems, selectedAspectId) { chip ->
        store.setLiveMonitor(settings.copy(aspectMask = frameAspectPresets[chip.id]))
    }
    Spacer(Modifier.height(10.dp))
    Text(
        "提示：斑马纹与伪色阈值基于实时取景 JPEG 的显示亮度估计，不是 RAW 传感器溢出判断；关键画面仍以实际回放为准。",
        style = T.micro.copy(fontSize = 9.5.sp, color = PB.Muted),
    )
    Spacer(Modifier.height(10.dp))
    PbButton(
        "全部关闭",
        Modifier.fillMaxWidth(),
        kind = PbBtnKind.SOFT,
        enabled = settings.active,
    ) { store.setLiveMonitor(LiveMonitorSettings()) }
}

@Composable
private fun SafeShutterPanel(store: Store, close: () -> Unit) {
    val policy = store.safeShutterPolicy
    val exposure = store.cameraController?.exposure
    val focal = exposure?.let { SafeShutter.effectiveFocalLength(it, policy) }
    val recommended = focal?.let { SafeShutter.minimumShutterSeconds(it, policy) }
    val warning = store.safeShutterWarning(exposure)
    fun update(next: SafeShutterPolicy) = store.updateSafeShutterPolicy(next)
    val focalChips = buildList {
        add(ChipItem("auto", "自动（原片 EXIF）"))
        for (mm in listOf(14, 24, 28, 35, 50, 85, 135, 200)) add(ChipItem(mm.toString(), "${mm}mm"))
    }
    val cropChips = listOf(
        ChipItem("1.0", "全画幅 1.0x"),
        ChipItem("1.5", "APS-C 1.5x"),
        ChipItem("2.0", "M4/3 2.0x"),
    )
    val cropId = String.format(Locale.US, "%.1f", policy.cropFactor)
    val focalSource = when {
        policy.manualFocalLengthMm != null -> "手动"
        exposure?.focalLengthMm?.let { it > 0 } == true -> "最近原片 EXIF"
        else -> null
    }
    PanelHeader(
        "安全快门",
        "开启后，实时取景参数区在快门慢于安全阈值时提醒；焦距自动读取项目最近一张原片的 EXIF（拍摄/导入后更新），也可手动指定。仅提醒，不写入相机参数。",
        close,
    )
    Spacer(Modifier.height(8.dp))
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = (LocalConfiguration.current.screenHeightDp - 250).coerceIn(220, 520).dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        PbSegmented(
            listOf("关闭提醒", "开启提醒"),
            if (store.safeShutterEnabled) 1 else 0,
            Modifier.fillMaxWidth(),
        ) { index -> store.updateSafeShutterEnabled(index == 1) }
        Spacer(Modifier.height(2.dp))
        Text("手动焦距（覆盖自动读取）", style = T.micro)
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            for (row in focalChips.chunked(3)) {
                PbChips(row, policy.manualFocalLengthMm?.toString() ?: "auto") { chip ->
                    update(policy.copy(manualFocalLengthMm = chip.id.toIntOrNull()))
                }
            }
        }
        Text("机身画幅系数", style = T.micro)
        PbChips(cropChips, cropId) { chip ->
            update(policy.copy(cropFactor = chip.id.toFloatOrNull() ?: 1f))
        }
        PbParamSlider(
            label = "补偿档数（防抖/镜头）",
            value = policy.stabilizationStops,
            min = 0f,
            max = 6f,
            step = 0.5f,
            unit = "档",
            digits = 1,
            defaultValue = 0f,
            onValueChange = { value -> update(policy.copy(stabilizationStops = value)) },
        )
        PbParamSlider(
            label = "容忍超出",
            value = policy.toleranceStops,
            min = 0f,
            max = 2f,
            step = 0.25f,
            unit = "档",
            digits = 2,
            defaultValue = 0f,
            onValueChange = { value -> update(policy.copy(toleranceStops = value)) },
        )
        Spacer(Modifier.height(2.dp))
        val readoutText = when {
            focal == null -> "当前焦距未知：项目里还没有带 EXIF 焦距的原片，请先拍一张或选择手动焦距。"
            recommended == null -> "当前焦距 ${focal}mm（$focalSource）· 正在等待实时快门读数（相机需处于 PC Remote）。"
            else -> "当前焦距 ${focal}mm（$focalSource） · 建议快门 ≤ ${SafeShutter.formatSeconds(recommended)}" +
                (exposure?.shutterText?.takeIf { it != "—" }?.let { " · 当前 $it" } ?: "")
        }
        Text(
            readoutText,
            style = T.micro.copy(color = if (focal == null) PB.Muted else PB.Text),
        )
        Text(
            when {
                !store.safeShutterEnabled -> "安全快门提醒已关闭，取景界面不会显示警告。"
                warning != null -> "当前提醒：$warning"
                focal == null -> "未读取到焦距，提醒暂不可用。"
                else -> "当前快门在安全范围内（或尚未读取到实时快门）。"
            },
            style = T.micro.copy(color = if (warning != null) PB.Warning else PB.Muted),
        )
        Text(
            "计算：安全快门 = 1 / (有效焦距 × 画幅系数 × 2^补偿档数)；超出容忍档数才提醒。",
            style = T.micro.copy(fontSize = 9.5.sp, color = PB.Muted),
        )
    }
}

@Composable
private fun GuidePanel(state: AppState, store: Store, close: () -> Unit) {
    PanelHeader("参考辅助线", "叠加辅助线，仅影响取景显示。", close)
    Spacer(Modifier.height(12.dp))
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("none", "thirds", "grid", "diagonal", "center").forEach { id ->
            val on = state.ui.guideId == id
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (on) PB.Accent.copy(alpha = 0.12f) else PB.Panel2)
                    .border(1.dp, if (on) PB.Accent.copy(alpha = 0.5f) else PB.Line, RoundedCornerShape(10.dp))
                    .clickable { store.dispatch(Action.SetGuide(id)) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(GUIDE_LABELS[id] ?: id, style = T.control.copy(color = if (on) PB.Text else PB.Muted))
                Spacer(Modifier.weight(1f))
                if (on) Text("当前", style = T.micro.copy(color = PB.Accent))
            }
        }
    }
}
