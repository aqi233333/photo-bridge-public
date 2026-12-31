package com.photobridge.engine.gpu.source

import android.graphics.Bitmap
import com.photobridge.engine.gpu.nativebridge.NativeGpu

internal data class SourceKey(
    val sourceRevision: String,
    val width: Int,
    val height: Int,
    val decoderId: String,
)

internal class BitmapSourceCache(private val budgetBytes: Long) {
    private var handle = 0L

    fun get(key: SourceKey): Bitmap? =
        if (handle == 0L) null
        else NativeGpu.getSourceBitmap(handle, key.sourceRevision, key.width, key.height, key.decoderId)

    fun put(key: SourceKey, bitmap: Bitmap) {
        require(!bitmap.isMutable && !bitmap.isRecycled) { "SourceCache only accepts immutable bitmaps" }
        if (handle == 0L) handle = NativeGpu.createSourceCache(budgetBytes)
        NativeGpu.putSourceBitmap(handle, key.sourceRevision, key.width, key.height, key.decoderId, bitmap, bitmap.byteCount.toLong())
    }

    fun clear() {
        if (handle == 0L) return
        NativeGpu.destroySourceCache(handle)
        handle = 0L
    }
}
