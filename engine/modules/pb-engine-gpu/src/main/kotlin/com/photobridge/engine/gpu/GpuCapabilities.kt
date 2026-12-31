package com.photobridge.engine.gpu

import com.photobridge.engine.gpu.nativebridge.NativeGpu

data class GpuCapabilities(
    val glesVersion: Int,
    val maxTextureSize: Int,
    val max3dTextureSize: Int,
    val maxTextureUnits: Int,
    val maxDrawBuffers: Int,
    val supportsFloatLinear: Boolean,
    val supportsColorBufferHalfFloat: Boolean,
    val supportsColorBufferFloat: Boolean,
    val supportsPbo: Boolean,
    val vendor: String,
    val renderer: String,
    val driverVersion: String,
) {
    fun supports(
        width: Int,
        height: Int,
    ): Boolean =
        glesVersion >= 30 &&
            maxTextureSize >= maxOf(width, height) &&
            max3dTextureSize >= 65 &&
            supportsColorBufferHalfFloat
}

object GpuCapabilityProbe {
    fun probe(): GpuCapabilities? {
        val values = NativeGpu.capabilities()
        val version = values[0].toInt()
        if (version < 30) return null
        return GpuCapabilities(
            glesVersion = version,
            maxTextureSize = values[1].toInt(),
            max3dTextureSize = values[2].toInt(),
            maxTextureUnits = values[3].toInt(),
            maxDrawBuffers = values[4].toInt(),
            supportsFloatLinear = values[5] == "1",
            supportsColorBufferHalfFloat = values[6] == "1",
            supportsColorBufferFloat = values[7] == "1",
            supportsPbo = version >= 30,
            vendor = values[8],
            renderer = values[9],
            driverVersion = values[10],
        )
    }
}
