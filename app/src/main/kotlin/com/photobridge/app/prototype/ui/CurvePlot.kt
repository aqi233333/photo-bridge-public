package com.photobridge.app.prototype.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.photobridge.app.prototype.domain.Action
import com.photobridge.app.prototype.domain.Photo
import com.photobridge.app.prototype.domain.Recipe
import com.photobridge.app.prototype.domain.Selectors
import com.photobridge.app.prototype.domain.ToneCurves
import com.photobridge.core.model.ToneCurve
import com.photobridge.core.model.ToneCurvePoint
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

internal val DefaultCurveAnchors = listOf(0f, 0.25f, 0.5f, 0.75f, 1f)
private const val MAX_CURVE_ANCHORS = 9
private const val MIN_ANCHOR_GAP = 0.035f
private const val CURVE_MIN_GAP = 0.015f

private fun nearestAnchorIndex(
    anchors: List<Float>,
    x: Float,
    tolerance: Float,
    skipEnds: Boolean,
): Int? {
    var best = -1
    var bestDistance = tolerance
    for (i in anchors.indices) {
        if (skipEnds && (i == 0 || i == anchors.lastIndex)) continue
        val distance = abs(anchors[i] - x)
        if (distance <= bestDistance) {
            bestDistance = distance
            best = i
        }
    }
    return if (best >= 0) best else null
}

@Composable
internal fun HistogramCurve(
    values: IntArray,
    color: Color,
    curve: FloatArray,
    modifier: Modifier,
    enabled: Boolean = true,
    anchors: List<Float> = DefaultCurveAnchors,
    lockEnds: Boolean = false,
    onAnchorsChange: ((List<Float>) -> Unit)? = null,
    onPullStart: ((Float) -> Unit)? = null,
    onPull: ((Float, Float) -> Unit)? = null,
    onPullEnd: (() -> Unit)? = null,
    onReset: (() -> Unit)? = null,
) {
    var activeX by remember { mutableStateOf<Float?>(null) }
    val currentAnchors by rememberUpdatedState(anchors)
    val latestAnchorsChange by rememberUpdatedState(onAnchorsChange)
    val latestStart by rememberUpdatedState(onPullStart)
    val latestPull by rememberUpdatedState(onPull)
    val latestEnd by rememberUpdatedState(onPullEnd)
    val latestReset by rememberUpdatedState(onReset)
    val latestLockEnds by rememberUpdatedState(lockEnds)
    Canvas(
        modifier
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                var anchorX = 0f
                var totalDy = 0f
                detectDragGestures(
                    onDragStart = { offset ->
                        val w = size.width.coerceAtLeast(1).toFloat()
                        val x = (offset.x / w).coerceIn(0f, 1f)
                        val list = currentAnchors.ifEmpty { DefaultCurveAnchors }
                        val hit = nearestAnchorIndex(list, x, 26.dp.toPx() / w, latestLockEnds)
                        anchorX = when {
                            hit != null -> list[hit]
                            list.size < MAX_CURVE_ANCHORS -> {
                                val nx = x.coerceIn(0.04f, 0.96f)
                                if (list.none { abs(it - nx) < MIN_ANCHOR_GAP }) {
                                    latestAnchorsChange?.invoke((list + nx).sorted())
                                    nx
                                } else {
                                    list[list.indices.minByOrNull { abs(list[it] - x) } ?: 0]
                                }
                            }
                            else -> list[list.indices.minByOrNull { abs(list[it] - x) } ?: 0]
                        }
                        totalDy = 0f
                        activeX = anchorX
                        latestStart?.invoke(anchorX)
                    },
                    onDragEnd = {
                        activeX = null
                        latestEnd?.invoke()
                    },
                    onDragCancel = {
                        activeX = null
                        latestEnd?.invoke()
                    },
                ) { change, dragAmount ->
                    val h = size.height.coerceAtLeast(1).toFloat()
                    totalDy += dragAmount.y
                    latestPull?.invoke(anchorX, (-totalDy) / h)
                    change.consume()
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures(
                    onTap = { offset ->
                        val w = size.width.coerceAtLeast(1).toFloat()
                        val x = (offset.x / w).coerceIn(0f, 1f)
                        val list = currentAnchors.ifEmpty { DefaultCurveAnchors }
                        if (nearestAnchorIndex(list, x, 24.dp.toPx() / w, latestLockEnds) == null &&
                            list.size < MAX_CURVE_ANCHORS
                        ) {
                            val nx = x.coerceIn(0.04f, 0.96f)
                            if (list.none { abs(it - nx) < MIN_ANCHOR_GAP }) {
                                latestAnchorsChange?.invoke((list + nx).sorted())
                            }
                        }
                    },
                    onDoubleTap = { offset ->
                        val w = size.width.coerceAtLeast(1).toFloat()
                        val x = (offset.x / w).coerceIn(0f, 1f)
                        val list = currentAnchors.ifEmpty { DefaultCurveAnchors }
                        val hit = nearestAnchorIndex(list, x, 28.dp.toPx() / w, skipEnds = false)
                        if (hit != null && hit != 0 && hit != list.lastIndex) {
                            latestAnchorsChange?.invoke(list.filterIndexed { i, _ -> i != hit })
                        } else {
                            latestReset?.invoke()
                        }
                    },
                )
            },
    ) {
        val w = size.width
        val h = size.height
        if (values.isNotEmpty()) {
            val maxV = max(values.max(), 1).toFloat()
            val path = Path()
            path.moveTo(0f, h)
            for (i in values.indices) {
                val x = w * i / (values.size - 1).toFloat()
                val y = h * (1f - sqrt(values[i] / maxV))
                path.lineTo(x, y)
            }
            path.lineTo(w, h)
            path.close()
            drawPath(path, color.copy(alpha = 0.30f))
        }
        val grid = Color.White.copy(alpha = 0.07f)
        for (i in 1..3) {
            val fx = w * i / 4f
            val fy = h * i / 4f
            drawLine(grid, Offset(fx, 0f), Offset(fx, h), strokeWidth = 1f)
            drawLine(grid, Offset(0f, fy), Offset(w, fy), strokeWidth = 1f)
        }
        drawLine(Color.White.copy(alpha = 0.16f), Offset(0f, h), Offset(w, 0f), strokeWidth = 1f)
        drawLine(Color.White.copy(alpha = 0.5f), Offset(0f, h), Offset(w, h), strokeWidth = 1f)
        if (curve.size >= 2) {
            val sorted = anchors.ifEmpty { DefaultCurveAnchors }.sorted()
            val points = sorted.map { ax ->
                Offset(ax * w, (1f - curveAt(curve, ax)) * h)
            }
            val path = Path()
            points.forEachIndexed { i, p ->
                if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
            }
            drawPath(
                path,
                color,
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
            val active = activeX
            points.forEachIndexed { i, p ->
                val isActive = active != null && abs(sorted[i] - active) < 1e-4f
                val half = (if (isActive) 5f else 3.5f).dp.toPx()
                val border = 1.2.dp.toPx()
                drawRect(Color.White, Offset(p.x - half, p.y - half), Size(half * 2f, half * 2f))
                drawRect(
                    color,
                    Offset(p.x - half + border, p.y - half + border),
                    Size((half - border) * 2f, (half - border) * 2f),
                )
            }
        }
    }
}

private fun curveAt(curve: FloatArray, x: Float): Float {
    val pos = x.coerceIn(0f, 1f) * (curve.size - 1)
    val i = pos.toInt().coerceIn(0, curve.size - 2)
    val f = pos - i
    return (curve[i] + (curve[i + 1] - curve[i]) * f).coerceIn(0f, 1f)
}

private fun nearestCurvePoint(
    points: List<ToneCurvePoint>,
    px: Float,
    py: Float,
    width: Float,
    height: Float,
    tolerancePx: Float,
): Int? {
    var best = -1
    var bestDistance = tolerancePx * tolerancePx
    for (i in points.indices) {
        val dx = points[i].x.toFloat() * width - px
        val dy = (1f - points[i].y.toFloat()) * height - py
        val distance = dx * dx + dy * dy
        if (distance <= bestDistance) {
            bestDistance = distance
            best = i
        }
    }
    return if (best >= 0) best else null
}

internal fun moveCurvePoint(
    points: List<ToneCurvePoint>,
    index: Int,
    rawX: Float,
    rawY: Float,
): List<ToneCurvePoint> {
    val x = when (index) {
        0 -> 0f
        points.lastIndex -> 1f
        else -> rawX.coerceIn(
            points[index - 1].x.toFloat() + CURVE_MIN_GAP,
            points[index + 1].x.toFloat() - CURVE_MIN_GAP,
        )
    }
    val moved = ToneCurvePoint(x.toDouble(), rawY.coerceIn(0f, 1f).toDouble())
    return points.mapIndexed { i, point -> if (i == index) moved else point }
}

@Composable
internal fun ToneCurvePlot(
    values: IntArray,
    points: List<ToneCurvePoint>,
    modifier: Modifier,
    color: Color = PB.Accent,
    onEditStart: () -> Unit,
    onPointsChange: (List<ToneCurvePoint>) -> Unit,
    onEditEnd: () -> Unit,
    onReset: () -> Unit,
) {
    val samples = remember(points) { ToneCurve.sample(points, 129) }
    var activeIndex by remember { mutableStateOf<Int?>(null) }
    val latestPoints by rememberUpdatedState(points)
    val latestStart by rememberUpdatedState(onEditStart)
    val latestChange by rememberUpdatedState(onPointsChange)
    val latestEnd by rememberUpdatedState(onEditEnd)
    val latestReset by rememberUpdatedState(onReset)
    Canvas(
        modifier
            .pointerInput(Unit) {
                var dragIndex = -1
                var originX = 0f
                var originY = 0f
                var pointerStart = Offset.Zero
                var working: List<ToneCurvePoint> = emptyList()
                detectDragGestures(
                    onDragStart = { offset ->
                        val w = size.width.coerceAtLeast(1).toFloat()
                        val h = size.height.coerceAtLeast(1).toFloat()
                        val list = latestPoints
                        val hit = nearestCurvePoint(list, offset.x, offset.y, w, h, 28.dp.toPx())
                        dragIndex = -1
                        if (hit != null) {
                            dragIndex = hit
                            originX = list[hit].x.toFloat()
                            originY = list[hit].y.toFloat()
                            pointerStart = offset
                            working = list
                            latestStart()
                            activeIndex = hit
                        } else if (list.size < ToneCurve.MAX_POINTS) {
                            val x = (offset.x / w).coerceIn(0.02f, 0.98f)
                            if (list.none { abs(it.x - x) < CURVE_MIN_GAP }) {
                                val y = ToneCurve.evaluate(list, x.toDouble())
                                var index = 0
                                while (index < list.size && list[index].x < x) index++
                                val next = list.toMutableList().apply { add(index, ToneCurvePoint(x.toDouble(), y)) }
                                dragIndex = index
                                originX = x
                                originY = y.toFloat()
                                pointerStart = offset
                                working = next
                                latestStart()
                                latestChange(next)
                                activeIndex = index
                            }
                        }
                    },
                    onDragEnd = {
                        activeIndex = null
                        if (dragIndex >= 0) latestEnd()
                        dragIndex = -1
                    },
                    onDragCancel = {
                        activeIndex = null
                        if (dragIndex >= 0) latestEnd()
                        dragIndex = -1
                    },
                ) { change, _ ->
                    if (dragIndex >= 0 && dragIndex < working.size) {
                        val w = size.width.coerceAtLeast(1).toFloat()
                        val h = size.height.coerceAtLeast(1).toFloat()
                        val rawX = originX + (change.position.x - pointerStart.x) / w
                        val rawY = originY - (change.position.y - pointerStart.y) / h
                        working = moveCurvePoint(working, dragIndex, rawX, rawY)
                        latestChange(working)
                        activeIndex = dragIndex
                        change.consume()
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { offset ->
                        val w = size.width.coerceAtLeast(1).toFloat()
                        val h = size.height.coerceAtLeast(1).toFloat()
                        val list = latestPoints
                        if (nearestCurvePoint(list, offset.x, offset.y, w, h, 26.dp.toPx()) == null &&
                            list.size < ToneCurve.MAX_POINTS
                        ) {
                            val x = (offset.x / w).coerceIn(0.02f, 0.98f)
                            if (list.none { abs(it.x - x) < CURVE_MIN_GAP }) {
                                val y = ToneCurve.evaluate(list, x.toDouble())
                                val next = (list + ToneCurvePoint(x.toDouble(), y)).sortedBy { it.x }
                                latestStart()
                                latestChange(next)
                                latestEnd()
                            }
                        }
                    },
                    onDoubleTap = { offset ->
                        val w = size.width.coerceAtLeast(1).toFloat()
                        val h = size.height.coerceAtLeast(1).toFloat()
                        val list = latestPoints
                        val hit = nearestCurvePoint(list, offset.x, offset.y, w, h, 30.dp.toPx())
                        if (hit != null && hit != 0 && hit != list.lastIndex) {
                            val next = list.filterIndexed { index, _ -> index != hit }
                            latestStart()
                            latestChange(next)
                            latestEnd()
                        } else {
                            latestReset()
                        }
                    },
                )
            },
    ) {
        val w = size.width
        val h = size.height
        if (values.isNotEmpty()) {
            val maxV = max(values.max(), 1).toFloat()
            val path = Path()
            path.moveTo(0f, h)
            for (i in values.indices) {
                val x = w * i / (values.size - 1).toFloat()
                val y = h * (1f - sqrt(values[i] / maxV))
                path.lineTo(x, y)
            }
            path.lineTo(w, h)
            path.close()
            drawPath(path, color.copy(alpha = 0.30f))
        }
        val grid = Color.White.copy(alpha = 0.07f)
        for (i in 1..3) {
            val fx = w * i / 4f
            val fy = h * i / 4f
            drawLine(grid, Offset(fx, 0f), Offset(fx, h), strokeWidth = 1f)
            drawLine(grid, Offset(0f, fy), Offset(w, fy), strokeWidth = 1f)
        }
        drawLine(Color.White.copy(alpha = 0.16f), Offset(0f, h), Offset(w, 0f), strokeWidth = 1f)
        drawLine(Color.White.copy(alpha = 0.5f), Offset(0f, h), Offset(w, h), strokeWidth = 1f)
        if (samples.size >= 2) {
            val path = Path()
            samples.forEachIndexed { i, value ->
                val x = w * i / (samples.size - 1).toFloat()
                val y = h * (1f - value.coerceIn(0f, 1f))
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            drawPath(
                path,
                color,
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
        val active = activeIndex
        points.forEachIndexed { i, point ->
            val px = point.x.toFloat() * w
            val py = (1f - point.y.toFloat()) * h
            val half = (if (active == i) 5.5f else 4f).dp.toPx()
            val border = 1.4.dp.toPx()
            drawRect(Color.White, Offset(px - half, py - half), Size(half * 2f, half * 2f))
            drawRect(
                color,
                Offset(px - half + border, py - half + border),
                Size((half - border) * 2f, (half - border) * 2f),
            )
        }
    }
}

@Composable
internal fun ToneCurveHistogram(
    photo: Photo,
    values: IntArray,
    store: Store,
    modifier: Modifier,
    channel: Int = -1,
    color: Color = PB.Accent,
) {
    var baseRecipe by remember(photo.id) { mutableStateOf<Recipe?>(null) }
    val points = if (channel < 0) photo.recipe.toneCurve else photo.recipe.channelCurve(channel)
    ToneCurvePlot(
        values = values,
        points = points,
        modifier = modifier,
        color = color,
        onEditStart = {
            if (store.state.photoId == photo.id) {
                baseRecipe = Selectors.currentPhoto(store.state)?.recipe
            }
        },
        onPointsChange = { next ->
            if (store.state.photoId == photo.id) dispatchCurve(store, channel, next)
        },
        onEditEnd = {
            val base = baseRecipe
            if (base != null && store.state.photoId == photo.id) {
                store.dispatch(Action.CommitAdjust(base))
            }
            baseRecipe = null
        },
        onReset = {
            if (store.state.photoId == photo.id) {
                val snapshot = Selectors.currentPhoto(store.state)?.recipe
                if (snapshot != null) {
                    dispatchCurve(store, channel, ToneCurve.IDENTITY)
                    store.dispatch(Action.CommitAdjust(snapshot))
                }
            }
        },
    )
}

private fun dispatchCurve(store: Store, channel: Int, points: List<ToneCurvePoint>) {
    if (channel < 0) {
        store.dispatch(Action.SetToneCurve(points))
    } else {
        store.dispatch(Action.SetChannelCurve(channel, points))
    }
}

@Composable
internal fun HslCurveHistogram(
    values: IntArray,
    color: Color,
    amount: Float,
    anchors: List<Float>,
    onAnchorsChange: (List<Float>) -> Unit,
    modifier: Modifier,
    onDragStart: () -> Unit,
    onAmountChange: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onReset: () -> Unit,
) {
    val curve = ToneCurves.sampleHsl(amount)
    val latestAmount by rememberUpdatedState(amount)
    val latestStart by rememberUpdatedState(onDragStart)
    val latestChange by rememberUpdatedState(onAmountChange)
    val latestEnd by rememberUpdatedState(onDragEnd)
    val latestReset by rememberUpdatedState(onReset)
    var refX by remember { mutableStateOf(0.5f) }
    var startY by remember { mutableStateOf(0.5f) }
    HistogramCurve(
        values = values,
        color = color,
        curve = curve,
        modifier = modifier,
        anchors = anchors,
        lockEnds = true,
        onAnchorsChange = onAnchorsChange,
        onPullStart = { x ->
            val ref = x.coerceIn(0.15f, 0.85f)
            refX = ref
            startY = ToneCurves.hslValue(latestAmount, ref)
            latestStart()
        },
        onPull = { _, dy ->
            val y = (startY + dy).coerceIn(0.02f, 0.98f)
            latestChange(ToneCurves.hslAmountAt(refX, y))
        },
        onPullEnd = { latestEnd() },
        onReset = { latestReset() },
    )
}

internal fun resetToneCurve(store: Store, photo: Photo, channel: Int = -1) {
    if (store.state.photoId != photo.id) return
    val current = Selectors.currentPhoto(store.state) ?: return
    val points = if (channel < 0) current.recipe.toneCurve else current.recipe.channelCurve(channel)
    if (points == ToneCurve.IDENTITY) return
    dispatchCurve(store, channel, ToneCurve.IDENTITY)
    store.dispatch(Action.CommitAdjust(current.recipe))
}
