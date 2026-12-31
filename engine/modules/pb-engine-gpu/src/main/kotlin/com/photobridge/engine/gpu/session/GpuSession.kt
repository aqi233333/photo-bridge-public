package com.photobridge.engine.gpu.session

import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.context.GpuContext
import com.photobridge.engine.gpu.resource.Bindings
import com.photobridge.engine.gpu.resource.GlProgram
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TextureFormat
import com.photobridge.engine.gpu.resource.TexturePool
import com.photobridge.engine.gpu.resource.UniformBlock

internal class GpuSession(
    val context: GpuContext,
    val pool: TexturePool,
    val programs: ProgramCache,
    val stages: StageCache = StageCache(pool, DEFAULT_STAGE_CACHE_BYTES),
) {
    val generation: Int get() = context.generation

    init {
        NativeGpu.initializeSession()
    }

    fun acquire(
        width: Int,
        height: Int,
        format: TextureFormat,
        label: String,
    ): GlTexture = pool.acquire(width, height, format, label)

    fun release(texture: GlTexture) = pool.release(texture)

    private companion object {
        const val DEFAULT_STAGE_CACHE_BYTES = 64L * 1024 * 1024
    }

    fun pass(
        program: GlProgram,
        target: GlTexture,
        bindings: Bindings = Bindings(),
        uniforms: UniformBlock = UniformBlock(),
    ) {
        check(target.inUse) { "Target texture must be acquired from the pool" }
        val packet = uniforms.packet()
        NativeGpu.draw(
            program.handle, target.framebuffer, target.width, target.height,
            bindings.names(), bindings.handles(), bindings.targets(),
            packet.names, packet.types, packet.counts, packet.integers, packet.floats,
        )
    }
}
