package com.photobridge.engine.gpu.resource

import com.photobridge.core.model.CubeLut
import com.photobridge.engine.gpu.nativebridge.NativeGpu

internal class LutTextureCache {
    fun obtain(hash: String, lut: CubeLut): Int =
        NativeGpu.cachedLut(hash).takeIf { it != 0 }
            ?: NativeGpu.createLut(hash, lut.size, lut.copySamples())
}
