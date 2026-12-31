package com.photobridge.engine.gpu.source

import android.graphics.Bitmap
import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.session.GpuSession

internal object SourceUpload {
    const val UNPREMULTIPLY_ALGORITHM = "unpremultiply-v1"

    fun upload(session: GpuSession, bitmap: Bitmap, label: String = "source"): GlTexture {
        require(!bitmap.isRecycled && bitmap.config == Bitmap.Config.ARGB_8888) {
            "Source upload needs a live ARGB_8888 bitmap, got ${bitmap.config}"
        }
        val packet = NativeGpu.executeSourceUpload(session.pool.nativeHandle(), session.programs.nativeHandle(), bitmap,
            label, UNPREMULTIPLY_ALGORITHM) { !Thread.currentThread().isInterrupted }
        return session.pool.adoptNative(packet, label)
    }
}