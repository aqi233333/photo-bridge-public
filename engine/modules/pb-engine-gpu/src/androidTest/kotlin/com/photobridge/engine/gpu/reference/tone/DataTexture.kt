package com.photobridge.engine.gpu.reference.tone

import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.resource.TextureFormat

internal object DataTexture {
    fun rgba32f(width: Int, height: Int, rgba: FloatArray): Int {
        require(rgba.size == width * height * 4) { "RGBA32F data size mismatch" }
        return NativeGpu.createFloatTexture(width, height, TextureFormat.RGBA32F.glInternalFormat, 4, rgba)
    }

    fun delete(handle: Int) {
        if (handle != 0) NativeGpu.deleteTexture(handle, 0)
    }
}
