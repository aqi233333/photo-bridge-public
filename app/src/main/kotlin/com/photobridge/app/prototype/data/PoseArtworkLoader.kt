package com.photobridge.app.prototype.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.LruCache
import androidx.exifinterface.media.ExifInterface
import java.io.File

class PoseArtworkLoader {
    private val cacheLock = Any()
    private val bundleLock = Any()
    private val bitmapCache = object : LruCache<String, Bitmap>(16 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
    }
    private val bundleCache = object : LruCache<String, ZpposeBundle>(2) {}

    fun peek(
        artwork: PoseArtwork,
        maxSide: Int,
        color: PoseColor = PoseColor.AMBER,
        alpha: PoseAlphaLevel = PoseAlphaLevel.A60,
    ): Bitmap? {
        val side = maxSide.coerceIn(32, 2048)
        return synchronized(cacheLock) { bitmapCache.get(cacheKey(artwork, side, color, alpha)) }
    }

    fun load(
        artwork: PoseArtwork,
        maxSide: Int,
        color: PoseColor = PoseColor.AMBER,
        alpha: PoseAlphaLevel = PoseAlphaLevel.A60,
    ): Bitmap? {
        val side = maxSide.coerceIn(32, 2048)
        val key = cacheKey(artwork, side, color, alpha)
        synchronized(cacheLock) { bitmapCache.get(key) }?.let { return it }
        val bitmap = when (artwork) {
            is PoseArtwork.ImageFile -> decodeImage(artwork.absolutePath, side)
            is PoseArtwork.ZpposeEntry -> renderZppose(artwork, side, color, alpha)
        } ?: return null
        synchronized(cacheLock) { bitmapCache.put(key, bitmap) }
        return bitmap
    }

    private fun cacheKey(artwork: PoseArtwork, maxSide: Int, color: PoseColor, alpha: PoseAlphaLevel): String = when (artwork) {
        is PoseArtwork.ImageFile -> "img:${artwork.absolutePath}:$maxSide"
        is PoseArtwork.ZpposeEntry -> "zp:${artwork.bundlePath}:${artwork.index}:$maxSide:${color.name}:${alpha.name}"
    }

    private fun decodeImage(path: String, maxSide: Int): Bitmap? {
        val file = File(path)
        if (!file.isFile) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        while (longest / sample > maxSide) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeFile(path, options) ?: return null
        val orientation = runCatching {
            ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        return runCatching { applyExifOrientation(decoded, orientation) }.getOrElse { decoded }
    }

    private fun renderZppose(
        entry: PoseArtwork.ZpposeEntry,
        maxSide: Int,
        color: PoseColor,
        alpha: PoseAlphaLevel,
    ): Bitmap? {
        val bundle = loadBundle(entry.bundlePath) ?: return null
        val rendered = Zppose.render(bundle, entry.index, maxSide, color, alpha) ?: return null
        return Bitmap.createBitmap(rendered.pixels, rendered.width, rendered.height, Bitmap.Config.ARGB_8888)
    }

    private fun loadBundle(path: String): ZpposeBundle? {
        synchronized(cacheLock) { bundleCache.get(path) }?.let { return it }
        synchronized(bundleLock) {
            synchronized(cacheLock) { bundleCache.get(path) }?.let { return it }
            val file = File(path)
            if (!file.isFile) return null
            val parsed = Zppose.parse(file.readBytes()) ?: return null
            synchronized(cacheLock) { bundleCache.put(path, parsed) }
            return parsed
        }
    }
}

internal fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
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
    val transformed = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    if (transformed !== bitmap) bitmap.recycle()
    return transformed
}
