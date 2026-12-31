package com.photobridge.engine.gpu.reference

import android.graphics.Bitmap
import com.photobridge.engine.gpu.stage.portrait.wrinkle.WrinkleRepairCpu
import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.model.FaceMesh
import com.photobridge.core.model.PortraitSkinParameters
import com.photobridge.engine.color.NativePortraitSkin
import com.photobridge.engine.color.PortraitSkinMaskWeights
import com.photobridge.engine.gpu.readback.Readback
import com.photobridge.engine.gpu.resource.Bindings
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TextureFormat
import com.photobridge.engine.gpu.resource.UniformBlock
import com.photobridge.engine.gpu.session.GpuSession
import com.photobridge.engine.gpu.session.StageCache
import com.photobridge.engine.gpu.session.StageKey
import com.photobridge.engine.gpu.session.StageKeys
import com.photobridge.engine.gpu.stage.portrait.mask.SkinMaskStage
import java.util.concurrent.CancellationException

internal class LegacyWrinkleStage(
    private val masks: SkinMaskStage = SkinMaskStage(),
) {
    private class Held(
        val texture: GlTexture,
        val key: StageKey,
        val cached: Boolean,
    )

    fun identity(
        sourceRevision: String,
        width: Int,
        height: Int,
        faceId: String,
        mesh: FaceMesh,
        segmentation: ColorMatchSegmentation,
    ): String = masks.identityKey(sourceRevision, width, height, faceId, mesh, segmentation)

    fun apply(
        session: GpuSession,
        programs: ProgramCache,
        cache: StageCache,
        version: String,
        stepRank: Int,
        source: Bitmap,
        identity: String,
        input: GlTexture,
        upstream: String,
        mesh: FaceMesh,
        segmentation: ColorMatchSegmentation,
        parameters: PortraitSkinParameters,
        wrinkleVersion: Int,
        maxWorkingBytes: Long,
        isCurrent: () -> Boolean,
    ): GlTexture {
        if (!isCurrent()) throw CancellationException()
        val faceAmount = parameters.faceAmount
        val forehead = parameters.forehead
        val glabella = parameters.glabella
        val nasolabial = parameters.nasolabial
        val eye = parameters.eyeWrinkle
        if (faceAmount <= 0.0 || (forehead <= 0.0 && glabella <= 0.0 && nasolabial <= 0.0 && eye <= 0.0)) return input

        val width = source.width
        val height = source.height
        val xyz = mesh.copyCoordinates()
        val requests =
            buildList {
                if (forehead > 0.0) add(WrinkleRepairCpu.Request(0, forehead))
                if (glabella > 0.0) add(WrinkleRepairCpu.Request(1, glabella))
                if (nasolabial > 0.0) {
                    add(WrinkleRepairCpu.Request(2, nasolabial))
                    add(WrinkleRepairCpu.Request(3, nasolabial))
                }
                if (eye > 0.0) {
                    add(WrinkleRepairCpu.Request(4, eye))
                    add(WrinkleRepairCpu.Request(5, eye))
                }
            }
        val roi = roiFor(xyz, width, height, requests, wrinkleVersion, isCurrent) ?: return input
        val x0 = roi[0]
        val y0 = roi[1]
        val roiWidth = roi[2]
        val roiHeight = roi[3]
        val weights = masks.weights(identity, source, mesh, segmentation, maxWorkingBytes, isCurrent)
        if (!isCurrent()) throw CancellationException()

        val rig = Rig(session, programs, cache, version, stepRank, roiWidth, roiHeight)
        val copied =
            rig.produce("wrinkle.roi", upstream, x0, y0, roiWidth, roiHeight) {
                session.acquire(roiWidth, roiHeight, TextureFormat.RGBA8, "wrinkle_roi").also {
                    session.pass(
                        programs.get("blemish_copy", version),
                        it,
                        Bindings().texture("source", input),
                        UniformBlock().ivec2("uRoi", x0, y0),
                    )
                }
            }
        val repaired =
            rig.produce(
                "wrinkle.repaired",
                upstream,
                identity,
                x0,
                y0,
                roiWidth,
                roiHeight,
                forehead,
                glabella,
                nasolabial,
                eye,
                faceAmount,
            ) {
                session.acquire(roiWidth, roiHeight, TextureFormat.RGBA8, "wrinkle_repaired").also {
                    val bitmap = Readback.toImmutableBitmap(session, copied.texture, isCurrent)
                    val pixels = IntArray(roiWidth * roiHeight)
                    try {
                        bitmap.getPixels(pixels, 0, roiWidth, 0, 0, roiWidth, roiHeight)
                    } finally {
                        bitmap.recycle()
                    }
                    val skin = skinRoi(weights, x0, y0, roiWidth, roiHeight, width, height)
                    val protect = protectRoi(xyz, x0, y0, roiWidth, roiHeight, width, height)
                    if (!isCurrent()) throw CancellationException()
                    WrinkleRepairCpu.repair(
                        pixels = pixels,
                        roiWidth = roiWidth,
                        roiHeight = roiHeight,
                        roiX = x0,
                        roiY = y0,
                        imageWidth = width,
                        imageHeight = height,
                        skin = skin,
                        protect = protect,
                        xyz = xyz,
                        requests = requests,
                        faceAmount = faceAmount,
                        isCurrent = isCurrent,
                    )
                    uploadRgba(it.handle, pixels, roiWidth, roiHeight)
                }
            }

        val output = session.acquire(width, height, TextureFormat.RGBA8, "wrinkle_out")
        var keep = false
        try {
            session.pass(
                programs.get("skin_composite", version),
                output,
                Bindings().texture("uInput", input).texture("uRoiOut", repaired.texture),
                UniformBlock().ivec2("uRoi", x0, y0),
            )
            keep = true
            return output
        } finally {
            rig.drop(copied)
            rig.drop(repaired)
            if (!keep) session.release(output)
        }
    }

    private fun roiFor(
        xyz: FloatArray, width: Int, height: Int, requests: List<WrinkleRepairCpu.Request>,
        wrinkleVersion: Int, isCurrent: () -> Boolean,
    ): IntArray? = NativeGpu.wrinkleRoi(xyz, width, height, requests.map { it.region }.toIntArray(), wrinkleVersion) { isCurrent() && !Thread.currentThread().isInterrupted }

    private fun skinRoi(
        weights: PortraitSkinMaskWeights,
        x0: Int,
        y0: Int,
        roiWidth: Int,
        roiHeight: Int,
        width: Int,
        height: Int,
    ): FloatArray {
        return NativeGpu.resampleSkinMask(weights.weights, weights.width, weights.height, x0, y0, roiWidth, roiHeight, width, height)
    }

    private fun protectRoi(
        xyz: FloatArray,
        x0: Int,
        y0: Int,
        roiWidth: Int,
        roiHeight: Int,
        width: Int,
        height: Int,
    ): FloatArray {
        val shifted = NativeGpu.roiLandmarks(xyz, x0, y0, roiWidth, roiHeight, width, height)
        return NativePortraitSkin.skinProtection(shifted, roiWidth, roiHeight)
    }

    private fun uploadRgba(
        handle: Int,
        pixels: IntArray,
        width: Int,
        height: Int,
    ) {
        val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        try {
            NativeGpu.uploadBitmap(handle, bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    private inner class Rig(
        val session: GpuSession,
        val programs: ProgramCache,
        private val cache: StageCache,
        val version: String,
        private val stepRank: Int,
        val roiWidth: Int,
        val roiHeight: Int,
    ) {
        private var passIndex = 0

        private fun nextRank(): Int = stepRank + passIndex++

        fun produce(
            stageId: String,
            vararg parts: Any?,
            keep: Boolean = true,
            build: () -> GlTexture,
        ): Held {
            val key = StageKeys.of(stageId, version, *parts)
            if (keep) cache.lookup(key)?.let { return Held(it, key, true) }
            val texture = build()
            if (!keep) return Held(texture, key, false)
            return if (cache.put(key, texture, nextRank())) {
                Held(texture, key, true)
            } else {
                Held(texture, key, false)
            }
        }

        fun drop(held: Held?) {
            if (held != null && !held.cached) session.release(held.texture)
        }
    }


}
