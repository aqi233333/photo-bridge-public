package com.photobridge.engine.gpu.readback

import android.graphics.Bitmap
import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.session.GpuSession
import java.util.concurrent.CancellationException

internal object Readback {
    fun toImmutableBitmap(
        session: GpuSession,
        target: GlTexture,
        isCurrent: () -> Boolean,
    ): Bitmap {
        require(target.inUse) { "Readback target must be acquired from the pool" }
        session.context.makeCurrent()
        val bitmap = NativeGpu.readBitmap(target.framebuffer, target.width, target.height, isCurrent)
        try {
            if (!isCurrent()) throw CancellationException()
            val snapshot = checkNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false))
            var published = false
            try {
                if (!isCurrent()) throw CancellationException()
                published = true
                return snapshot
            } finally {
                if (!published) snapshot.recycle()
            }
        } finally {
            bitmap.recycle()
        }
    }

    fun floats(
        session: GpuSession,
        target: GlTexture,
        isCurrent: () -> Boolean,
    ): FloatArray {
        require(target.inUse) { "Float readback target must be acquired from the pool" }
        session.context.makeCurrent()
        return NativeGpu.readFloats(target.framebuffer, target.width, target.height, isCurrent)
    }
}
