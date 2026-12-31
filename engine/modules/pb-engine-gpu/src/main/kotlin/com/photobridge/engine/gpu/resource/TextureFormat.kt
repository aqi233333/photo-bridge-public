package com.photobridge.engine.gpu.resource

internal enum class TextureFormat(
    val glInternalFormat: Int,
    val bytesPerPixel: Int,
) {
    RGBA8(0x8058, 4),
    R16F(0x822D, 2),
    RG16F(0x822F, 4),
    RGBA16F(0x881A, 8),
    RG32F(0x8230, 8),
    RGBA32F(0x8814, 16),
}
