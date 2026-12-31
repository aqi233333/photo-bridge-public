package com.photobridge.engine.gpu.source

import androidx.exifinterface.media.ExifInterface
import com.photobridge.core.model.AffineGeometry
import com.photobridge.core.model.GeometryFrame
import com.photobridge.core.model.GeometryIdentity
import com.photobridge.core.model.GeometrySpace
import java.io.File
import java.io.IOException

internal object SourceGeometry {
    fun exif(
        source: File,
        base: GeometryFrame,
        identity: GeometryIdentity,
    ): AffineGeometry? {
        val orientation =
            try {
                ExifInterface(source).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } catch (_: IOException) {
                return null
            }.let { if (it == ExifInterface.ORIENTATION_UNDEFINED) ExifInterface.ORIENTATION_NORMAL else it }
        if (orientation !in 1..8) return null
        val w = if (orientation >= 5) base.height else base.width
        val h = if (orientation >= 5) base.width else base.height
        val terms =
            when (orientation) {
                1 -> doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
                2 -> doubleArrayOf(-1.0, 0.0, 0.0, 1.0, w.toDouble(), 0.0)
                3 -> doubleArrayOf(-1.0, 0.0, 0.0, -1.0, w.toDouble(), h.toDouble())
                4 -> doubleArrayOf(1.0, 0.0, 0.0, -1.0, 0.0, h.toDouble())
                5 -> doubleArrayOf(0.0, 1.0, 1.0, 0.0, 0.0, 0.0)
                6 -> doubleArrayOf(0.0, -1.0, 1.0, 0.0, h.toDouble(), 0.0)
                7 -> doubleArrayOf(0.0, -1.0, -1.0, 0.0, h.toDouble(), w.toDouble())
                else -> doubleArrayOf(0.0, 1.0, -1.0, 0.0, 0.0, w.toDouble())
            }
        return AffineGeometry(
            GeometryFrame(GeometrySpace.FILE, w, h),
            base,
            identity,
            terms[0],
            terms[1],
            terms[2],
            terms[3],
            terms[4],
            terms[5],
        )
    }

    fun rawNone(
        source: File,
        base: GeometryFrame,
        identity: GeometryIdentity,
    ): AffineGeometry? = null
}
