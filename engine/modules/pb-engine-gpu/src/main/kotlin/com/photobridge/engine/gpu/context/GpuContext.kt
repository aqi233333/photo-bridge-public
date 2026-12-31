package com.photobridge.engine.gpu.context

import com.photobridge.engine.gpu.GpuCapabilities
import com.photobridge.engine.gpu.GpuCapabilityProbe
import com.photobridge.engine.gpu.GpuFailure
import com.photobridge.engine.gpu.nativebridge.NativeGpu
import java.io.Closeable

internal class GpuContext private constructor(
    private var handle: Long,
    val capabilities: GpuCapabilities,
    val generation: Int,
) : Closeable {
    fun makeCurrent() {
        check(handle != 0L) { "GpuContext is closed" }
        NativeGpu.makeCurrent(handle)
    }

    override fun close() {
        if (handle == 0L) return
        NativeGpu.destroyContext(handle)
        handle = 0L
    }

    companion object {
        fun create(generation: Int): GpuContext {
            val handle = NativeGpu.createContext()
            try {
                val capabilities = GpuCapabilityProbe.probe()
                    ?: throw GpuFailure(GpuFailure.Code.UNSUPPORTED, "Native GPU capability probe failed")
                return GpuContext(handle, capabilities, generation)
            } catch (failure: Throwable) {
                NativeGpu.destroyContext(handle)
                throw failure
            }
        }
    }
}
