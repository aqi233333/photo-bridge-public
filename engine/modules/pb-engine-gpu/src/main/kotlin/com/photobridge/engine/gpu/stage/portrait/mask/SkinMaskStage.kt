package com.photobridge.engine.gpu.stage.portrait.mask

import android.graphics.Bitmap
import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.nativebridge.NativeMaskInput
import java.util.concurrent.atomic.AtomicLong
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.model.FaceMesh
import com.photobridge.engine.color.PortraitSkinMaskWeights
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.TextureFormat
import com.photobridge.engine.gpu.session.GpuSession
import java.security.MessageDigest
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal class SkinMaskStage(
    private val cacheBytes: Long = DEFAULT_CACHE_BYTES,
    private val build: ((Bitmap, FaceMesh, ColorMatchSegmentation, Long, () -> Boolean) -> PortraitSkinMaskWeights)? = null,
) {
    private val token = nextToken.getAndIncrement().also { check(it > 0) }
    init { require(cacheBytes >= 0) }

    internal fun nativeInput(identity: String, bitmap: Bitmap, face: FaceMesh,
                             segmentation: ColorMatchSegmentation, maxWorkingBytes: Long,
                             isCurrent: () -> Boolean): NativeMaskInput =
        NativeMaskInput(token, cacheBytes, identity, bitmap, segmentation.copyClasses(), segmentation.width,
            segmentation.height, maxWorkingBytes, build?.let { builder ->
                { builder(bitmap, face, segmentation, maxWorkingBytes, isCurrent) }
            })
    fun upload(
        session: GpuSession,
        bitmap: Bitmap,
        sourceRevision: String,
        faceId: String,
        face: FaceMesh,
        segmentation: ColorMatchSegmentation,
        maxWorkingBytes: Long,
        isCurrent: () -> Boolean,
    ): GlTexture {
        val identity =
            identityKey(sourceRevision, bitmap.width, bitmap.height, faceId, face, segmentation)
        val data = weights(identity, bitmap, face, segmentation, maxWorkingBytes, isCurrent)
        return upload(session, data, isCurrent)
    }

    internal fun weights(
        identity: String,
        bitmap: Bitmap,
        face: FaceMesh,
        segmentation: ColorMatchSegmentation,
        maxWorkingBytes: Long,
        isCurrent: () -> Boolean,
    ): PortraitSkinMaskWeights = NativeGpu.cachedMaskWeights(
        nativeInput(identity, bitmap, face, segmentation, maxWorkingBytes, isCurrent), face.copyCoordinates(),
    ) { isCurrent() && !Thread.currentThread().isInterrupted }

    internal fun upload(
        session: GpuSession,
        data: PortraitSkinMaskWeights,
        isCurrent: () -> Boolean = { true },
    ): GlTexture {
        val texture = session.acquire(data.width, data.height, TextureFormat.R16F, "skin_mask")
        var keep = false
        try {
            if (!isCurrent()) throw java.util.concurrent.CancellationException()
            NativeGpu.uploadFloats(texture.handle, data.width, data.height, 1, data.weights)
            keep = true
            return texture
        } finally {
            if (!keep) session.release(texture)
        }
    }

    internal fun identityKey(
        sourceRevision: String,
        width: Int,
        height: Int,
        faceId: String,
        face: FaceMesh,
        segmentation: ColorMatchSegmentation,
    ): String {
        val coordinates = face.copyCoordinates()
        val meshBytes = ByteBuffer.allocate(coordinates.size * 4).order(ByteOrder.nativeOrder())
        coordinates.forEach(meshBytes::putFloat)
        val digest = MessageDigest.getInstance("SHA-256")
        return listOf(
            sourceRevision,
            "${width}x$height",
            faceId,
            sha256(digest, meshBytes.array()),
            sha256(digest, segmentation.copyClasses()),
            "mask-v2",
        ).joinToString("|")
    }

    private fun sha256(
        digest: MessageDigest,
        bytes: ByteArray,
    ): String = digest.digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    companion object {
        private val nextToken = AtomicLong(1)
        const val DEFAULT_CACHE_BYTES: Long = 32L * 1024 * 1024
        const val PROGRAM_VERSION = "mask-v2"
    }
}
