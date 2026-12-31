package com.photobridge.engine.gpu.resource

import com.photobridge.engine.gpu.nativebridge.NativeGpu

internal class TexturePool(
    private val budgetBytes: Long = DEFAULT_BUDGET_BYTES,
) {
    private var handle = 0L
    private val descriptors = HashMap<Long, GlTexture>()

    init { require(budgetBytes > 0) { "TexturePool budget must be positive" } }

    internal fun nativeHandle(): Long {
        if (handle == 0L) handle = NativeGpu.createPool(budgetBytes)
        return handle
    }

    val bytes: Long get() = if (handle == 0L) 0 else NativeGpu.poolBytes(handle)

    fun acquire(width: Int, height: Int, format: TextureFormat, label: String): GlTexture {
        require(width in 1..32768 && height in 1..32768) { "Invalid texture size ${width}x$height" }
        val packet = NativeGpu.acquireTexture(nativeHandle(), width, height, format.glInternalFormat, label)
        return adoptNative(packet, label)
    }

    internal fun adoptNative(packet: LongArray, label: String, borrowedInput: GlTexture? = null): GlTexture {
        val id = packet.firstOrNull()
        val aliasesInput = id != null && id == borrowedInput?.resourceId
        try {
            check(packet.size >= 7 && id != null && id > 0) { "Invalid native texture descriptor" }
            for (i in 7 until packet.size) descriptors.remove(packet[i])
            return if (aliasesInput) checkNotNull(borrowedInput) else adapt(packet, label)
        } catch (failure: Throwable) {
            descriptors.clear()
            if (id != null && id > 0 && !aliasesInput) {
                try {
                    NativeGpu.releaseTexture(nativeHandle(), id)
                } catch (cleanup: Throwable) {
                    failure.addSuppressed(cleanup)
                }
            }
            throw failure
        }
    }

    private fun adapt(packet: LongArray, label: String): GlTexture =
        descriptors.getOrPut(packet[0]) {
            GlTexture(
                handle = packet[1].toInt(), framebuffer = packet[2].toInt(),
                width = packet[3].toInt(), height = packet[4].toInt(),
                format = TextureFormat.entries.first {
                    it.glInternalFormat.toLong() == packet[5] && it.bytesPerPixel.toLong() == packet[6]
                },
                label = label, poolHandle = nativeHandle(), resourceId = packet[0],
            )
        }.also { it.label = label }

    internal fun texture(id: Long): GlTexture = descriptors[id]
        ?: adapt(NativeGpu.describeTexture(nativeHandle(), id), "native:$id")

    fun release(texture: GlTexture) {
        check(texture.poolHandle == nativeHandle()) { "Texture belongs to a different pool" }
        NativeGpu.releaseTexture(handle, texture.resourceId)
    }

    fun trimTo(targetBytes: Long) {
        require(targetBytes >= 0)
        if (handle == 0L) return
        try {
            NativeGpu.trimPool(handle, targetBytes).forEach(descriptors::remove)
        } catch (failure: Throwable) {
            descriptors.clear()
            throw failure
        }
    }

    fun clear() {
        if (handle != 0L) NativeGpu.clearPool(handle)
        descriptors.clear()
    }

    companion object { const val DEFAULT_BUDGET_BYTES: Long = 256L * 1024 * 1024 }
}
