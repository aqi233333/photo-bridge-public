package com.photobridge.engine.gpu

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.photobridge.engine.gpu.source.BitmapSourceCache
import com.photobridge.engine.gpu.source.SourceKey
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SourceCacheDeviceTest {
    @Test
    fun evictionAndCloseLeaveBorrowedBitmapsUsable() {
        val small = Bitmap.createBitmap(IntArray(4), 2, 2, Bitmap.Config.ARGB_8888)
        val large = Bitmap.createBitmap(IntArray(64), 8, 8, Bitmap.Config.ARGB_8888)
        val cache = BitmapSourceCache(small.byteCount.toLong() * 2)
        val key = SourceKey("修订😀\u0000", 2, 2, "decoder")
        val second = key.copy(decoderId = "raw")
        val third = key.copy(width = 3)
        try {
            cache.put(key, small)
            cache.put(second, small)
            assertSame(small, cache.get(key))
            cache.put(third, small)
            assertNull(cache.get(second))
            cache.put(key.copy(width = 8, height = 8), large)
            assertFalse(large.isRecycled)
            assertSame(small, cache.get(key))
            cache.clear()
            assertNull(cache.get(key))
            assertFalse(small.isRecycled)
            cache.put(key, small)
            assertSame(small, cache.get(key))
        } finally {
            cache.clear()
            small.recycle()
            large.recycle()
        }
    }
}
