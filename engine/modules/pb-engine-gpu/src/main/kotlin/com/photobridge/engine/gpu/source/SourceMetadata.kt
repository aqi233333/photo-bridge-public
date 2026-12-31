package com.photobridge.engine.gpu.source

import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import com.photobridge.core.render.RenderLimit
import java.io.File
import java.io.IOException

internal object SourceMetadata {
    fun orientedSize(source: File): Pair<Int, Int> {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, options)
        val width = options.outWidth
        val height = options.outHeight
        if (width <= 0 || height <= 0) {
            throw RenderLimit("SOURCE_DECODE_FAILED", "Cannot read image bounds")
        }
        val orientation =
            try {
                ExifInterface(source).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } catch (_: IOException) {
                ExifInterface.ORIENTATION_NORMAL
            }.let { if (it == ExifInterface.ORIENTATION_UNDEFINED) ExifInterface.ORIENTATION_NORMAL else it }
        return if (orientation in ExifInterface.ORIENTATION_TRANSPOSE..ExifInterface.ORIENTATION_ROTATE_270) {
            height to width
        } else {
            width to height
        }
    }
}
