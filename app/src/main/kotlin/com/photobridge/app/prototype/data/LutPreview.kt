package com.photobridge.app.prototype.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import com.photobridge.core.model.CubeLut
import kotlin.math.min

object LutPreview {

    fun thumbnail(
        source: Bitmap,
        lut: CubeLut?,
        sizePx: Int,
    ): Bitmap {
        require(sizePx > 0)
        val side = min(source.width, source.height)
        val left = (source.width - side) / 2
        val top = (source.height - side) / 2
        val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(
            source,
            Rect(left, top, left + side, top + side),
            RectF(0f, 0f, sizePx.toFloat(), sizePx.toFloat()),
            Paint(Paint.FILTER_BITMAP_FLAG),
        )
        if (lut != null) applyInPlace(out, lut)
        return out
    }

    private fun applyInPlace(
        bitmap: Bitmap,
        lut: CubeLut,
    ) {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        val applied = CubeLutSampler.applyPixels(pixels, lut, 1f)
        bitmap.setPixels(applied, 0, width, 0, 0, width, height)
    }
}
