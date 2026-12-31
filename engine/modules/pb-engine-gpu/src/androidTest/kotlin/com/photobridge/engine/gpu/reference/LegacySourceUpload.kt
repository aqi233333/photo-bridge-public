package com.photobridge.engine.gpu.reference

import android.graphics.Bitmap
import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.resource.Bindings
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.TextureFormat
import com.photobridge.engine.gpu.session.GpuSession

internal object LegacySourceUpload {
    const val UNPREMULTIPLY_ALGORITHM = "unpremultiply-v1"

    fun upload(
        session: GpuSession,
        bitmap: Bitmap,
        label: String = "source",
    ): GlTexture {
        require(!bitmap.isRecycled && bitmap.config == Bitmap.Config.ARGB_8888) {
            "Source upload needs a live ARGB_8888 bitmap, got ${bitmap.config}"
        }
        val texture = session.acquire(bitmap.width, bitmap.height, TextureFormat.RGBA8, label)
        val needsUnpremultiply = bitmap.hasAlpha() && bitmap.isPremultiplied
        var keep = false
        try {
            if (!needsUnpremultiply) {
                uploadPixels(bitmap, texture.handle)
            } else {
                val staging = session.acquire(bitmap.width, bitmap.height, TextureFormat.RGBA8, "$label:premultiplied")
                try {
                    uploadPixels(bitmap, staging.handle)
                    val program = session.programs.get("upload_unpremultiply", UNPREMULTIPLY_ALGORITHM)
                    session.pass(program, texture, Bindings().texture("source", staging))
                } finally {
                    session.release(staging)
                }
            }
            keep = true
            return texture
        } finally {
            if (!keep) session.release(texture)
        }
    }

    private fun uploadPixels(bitmap: Bitmap, handle: Int) {
        NativeGpu.uploadBitmap(handle, bitmap)
    }
}
