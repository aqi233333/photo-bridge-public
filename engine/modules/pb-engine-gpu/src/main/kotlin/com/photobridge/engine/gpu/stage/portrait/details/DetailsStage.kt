package com.photobridge.engine.gpu.stage.portrait.details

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

internal class DetailsStage(private val masks: SkinMaskStage = SkinMaskStage()) {
    fun identity(sourceRevision: String, width: Int, height: Int, faceId: String, mesh: FaceMesh,
                 segmentation: ColorMatchSegmentation): String = masks.identityKey(sourceRevision, width, height, faceId, mesh, segmentation)

    fun apply(session: GpuSession, programs: ProgramCache, cache: StageCache, version: String, stepRank: Int,
              source: Bitmap, identity: String, input: GlTexture, upstream: String, faceId: String, mesh: FaceMesh,
              segmentation: ColorMatchSegmentation, parameters: PortraitSkinParameters, maxWorkingBytes: Long,
              isCurrent: () -> Boolean): GlTexture {
        check(input.poolHandle == session.pool.nativeHandle()) { "Details input belongs to a different pool" }
        val packet = NativeGpu.executeDetails(session.pool.nativeHandle(), programs.nativeHandle(), cache.nativeHandle(), input.resourceId,
            mesh.copyCoordinates(), doubleArrayOf(parameters.darkCircle, parameters.teeth, parameters.sclera, parameters.eyeClarity, parameters.faceAmount),
            identity, upstream, faceId, stepRank, version, masks.nativeInput(identity, source, mesh, segmentation, maxWorkingBytes, isCurrent)) { isCurrent() && !Thread.currentThread().isInterrupted }
        return session.pool.adoptNative(packet, "details_out", borrowedInput = input)
    }
}