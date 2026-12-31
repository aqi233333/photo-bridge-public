package com.photobridge.engine.gpu.resource

import com.photobridge.engine.gpu.nativebridge.NativeGpu

internal class GlTexture(
    val handle: Int,
    val framebuffer: Int,
    val width: Int,
    val height: Int,
    val format: TextureFormat,
    var label: String,
    internal val poolHandle: Long,
    internal val resourceId: Long,
) {
    val target: Int get() = TARGET_2D

    val inUse: Boolean get() = NativeGpu.textureInUse(poolHandle, resourceId)

    companion object {
        const val TARGET_2D = 0x0DE1
        const val TARGET_3D = 0x806F
    }
}
