package com.photobridge.app.prototype.data

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.sqrt

data class LiveHistogram(val luma: IntArray) {
    override fun equals(other: Any?): Boolean = other is LiveHistogram && luma.contentEquals(other.luma)
    override fun hashCode(): Int = luma.contentHashCode()
}

internal const val LIVE_HISTOGRAM_BINS = 64

internal fun computeLiveHistogram(bitmap: Bitmap, targetSamples: Int = 24_000): LiveHistogram {
    val width = bitmap.width
    val height = bitmap.height
    if (width <= 0 || height <= 0) return LiveHistogram(IntArray(LIVE_HISTOGRAM_BINS))
    val step = max(1, sqrt(width.toDouble() * height / targetSamples).toInt())
    val bins = IntArray(LIVE_HISTOGRAM_BINS)
    val row = IntArray(width)
    var y = 0
    while (y < height) {
        bitmap.getPixels(row, 0, width, 0, y, width, 1)
        var x = 0
        while (x < width) {
            val p = row[x]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            bins[(r * 54 + g * 183 + b * 19) shr 10]++
            x += step
        }
        y += step
    }
    return LiveHistogram(bins)
}
