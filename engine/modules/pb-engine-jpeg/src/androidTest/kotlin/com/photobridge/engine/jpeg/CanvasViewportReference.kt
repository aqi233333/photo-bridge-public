package com.photobridge.engine.jpeg

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.graphics.Paint
import com.photobridge.core.model.ViewportSpec
import com.photobridge.core.plan.ViewportGeometry

internal object CanvasViewportReference {
    fun apply(
        source: Bitmap,
        spec: ViewportSpec,
        plan: ViewportGeometry,
    ): Bitmap {
        if (spec == ViewportSpec() && source.width == plan.width && source.height == plan.height) return source
        val crop = spec.pixelCrop(plan.sourceWidth, plan.sourceHeight)
        val rotatedW = spec.rotatedWidth(plan.sourceWidth, plan.sourceHeight).toDouble()
        val rotatedH = spec.rotatedHeight(plan.sourceWidth, plan.sourceHeight).toDouble()

        fun point(
            x: Double,
            y: Double,
        ): Pair<Float, Float> {
            var (u, v) =
                when (spec.turns) {
                    0 -> x to y
                    1 -> plan.sourceHeight - y to x
                    2 -> plan.sourceWidth - x to plan.sourceHeight - y
                    else ->
                        y to
                            plan.sourceWidth - x
                }
            if (spec.flipH) u = rotatedW - u
            if (spec.flipV) v = rotatedH - v
            return ((u - crop.left) * plan.width / crop.width).toFloat() to ((v - crop.top) * plan.height / crop.height).toFloat()
        }
        val a = point(0.0, 0.0)
        val b = point(plan.sourceWidth.toDouble(), 0.0)
        val c = point(0.0, plan.sourceHeight.toDouble())
        val matrix = Matrix()
        check(
            matrix.setPolyToPoly(
                floatArrayOf(0f, 0f, source.width.toFloat(), 0f, 0f, source.height.toFloat()),
                0,
                floatArrayOf(a.first, a.second, b.first, b.second, c.first, c.second),
                0,
                3,
            ),
        )
        val target = Bitmap.createBitmap(plan.width, plan.height, Bitmap.Config.ARGB_8888, true, ColorSpace.get(ColorSpace.Named.SRGB))
        try {
            Canvas(target).drawBitmap(source, matrix, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            return target
        } catch (
            t: Throwable,
        ) {
            target.recycle()
            throw t
        }
    }
}
