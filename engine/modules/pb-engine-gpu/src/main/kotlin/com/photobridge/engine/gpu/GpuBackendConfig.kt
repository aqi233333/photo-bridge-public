package com.photobridge.engine.gpu

data class GpuBackendConfig(
    val enabled: Boolean = true,
    val maxWorkingSide: Int = 4096,
    val stageCacheBytes: Long = 96L * 1024 * 1024,
    val sourceCacheBytes: Long = 64L * 1024 * 1024,
    val failureCircuitBreaker: Int = 3,
    val deviceDenylist: Set<String> = emptySet(),
    val gpuBudgetBytes: Long = 256L * 1024 * 1024,
) {
    init {
        require(maxWorkingSide > 0 && stageCacheBytes > 0 && sourceCacheBytes > 0)
        require(failureCircuitBreaker >= 1 && gpuBudgetBytes > 0)
    }
}
