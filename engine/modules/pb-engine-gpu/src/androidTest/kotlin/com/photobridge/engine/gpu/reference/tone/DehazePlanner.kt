package com.photobridge.engine.gpu.reference.tone


internal data class DehazePlan(
    val aR: Float,
    val aG: Float,
    val aB: Float,
    val strength: Float,
    val omega: Float,
    val meanDark: Float,
)
