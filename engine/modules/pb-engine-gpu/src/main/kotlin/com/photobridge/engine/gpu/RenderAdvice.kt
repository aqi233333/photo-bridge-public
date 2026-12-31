package com.photobridge.engine.gpu

data class RenderAdvice(
    val route: GpuRoute,
    val reason: String,
    val requestedMaxSide: Int,
    val decodeWidth: Int,
    val decodeHeight: Int,
    val estimatedGpuBytes: Long,
    val gpuMaxSide: Int,
)
