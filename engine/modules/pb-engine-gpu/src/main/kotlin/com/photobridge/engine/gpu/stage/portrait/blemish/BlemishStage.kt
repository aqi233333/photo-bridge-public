package com.photobridge.engine.gpu.stage.portrait.blemish

import android.graphics.Bitmap
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.model.FaceMesh
import com.photobridge.core.model.PortraitSkinParameters
import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.session.GpuSession
import com.photobridge.engine.gpu.session.StageCache
import com.photobridge.engine.gpu.stage.portrait.mask.SkinMaskStage

internal class BlemishStage(private val masks: SkinMaskStage = SkinMaskStage()) {
    @Volatile private var lastPool = 0L
    internal val lastCandidates: List<com.photobridge.engine.color.PortraitBlemishKernel.Point>
        get() {
            if (lastPool == 0L) return emptyList()
            val packet = NativeGpu.lastBlemishCandidates(lastPool)
            return List(packet.size / 3) { i -> com.photobridge.engine.color.PortraitBlemishKernel.Point(packet[i*3].toInt(), packet[i*3+1].toInt(), packet[i*3+2]) }
        }
    fun identity(sourceRevision: String, width: Int, height: Int, faceId: String, mesh: FaceMesh,
                 segmentation: ColorMatchSegmentation): String = masks.identityKey(sourceRevision, width, height, faceId, mesh, segmentation)

    fun apply(session: GpuSession, programs: ProgramCache, cache: StageCache, version: String, stepRank: Int,
              source: Bitmap, identity: String, input: GlTexture, upstream: String, faceId: String, mesh: FaceMesh,
              segmentation: ColorMatchSegmentation, parameters: PortraitSkinParameters, autoHealVersion: Int, floatPrecise: Boolean, maxWorkingBytes: Long,
              isCurrent: () -> Boolean): GlTexture {
        check(input.poolHandle == session.pool.nativeHandle()) { "Blemish input belongs to a different pool" }
        val packet = NativeGpu.executeBlemish(session.pool.nativeHandle(), programs.nativeHandle(), cache.nativeHandle(), input.resourceId,
            mesh.copyCoordinates(), doubleArrayOf(parameters.heal, parameters.healTone, parameters.faceAmount, parameters.neckAmount),
            identity, upstream, stepRank, autoHealVersion, floatPrecise, version, masks.nativeInput(identity, source, mesh, segmentation, maxWorkingBytes, isCurrent)) { isCurrent() && !Thread.currentThread().isInterrupted }
        lastPool = session.pool.nativeHandle()
        return session.pool.adoptNative(packet, "blemish_out", borrowedInput = input)
    }
}
