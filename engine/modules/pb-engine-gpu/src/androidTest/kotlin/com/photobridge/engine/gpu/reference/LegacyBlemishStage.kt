package com.photobridge.engine.gpu.reference

import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.stage.portrait.blemish.BlemishRepairCpu
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.model.FaceMesh
import com.photobridge.core.model.PortraitSkinParameters
import com.photobridge.engine.color.PortraitBlemishKernel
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
import com.photobridge.engine.gpu.reference.LegacyProtectMapStage as ProtectMapStage
import java.util.concurrent.CancellationException
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal class LegacyBlemishStage(
    private val masks: SkinMaskStage = SkinMaskStage(),
) {
    private class Held(
        val texture: GlTexture,
        val key: StageKey,
        val cached: Boolean,
    )

    private val candidateCache =
        LinkedHashMap<String, List<PortraitBlemishKernel.Point>>(4, 0.75f, true)

    @Volatile
    internal var lastCandidates: List<PortraitBlemishKernel.Point> = emptyList()
    private class RepairInputs(
        val key: String,
        val pixels: IntArray,
        val protectLow: BooleanArray,
        val skin: FloatArray,
    )

    private val repairInputs = object : LinkedHashMap<String, RepairInputs>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, RepairInputs>?): Boolean =
            size > 4
    }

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
        source: android.graphics.Bitmap,
        identity: String,
        input: GlTexture,
        upstream: String,
        faceId: String,
        mesh: FaceMesh,
        segmentation: ColorMatchSegmentation,
        parameters: PortraitSkinParameters,
        autoHealVersion: Int,
        floatPrecise: Boolean,
        maxWorkingBytes: Long,
        isCurrent: () -> Boolean,
    ): GlTexture {
        if (!isCurrent()) throw CancellationException()
        val strength = parameters.heal
        val tone = parameters.healTone
        val corrected = autoHealVersion == 3
        if (strength <= 0.0 && (!corrected || tone <= 0.0)) return input

        val width = source.width
        val height = source.height
        val xyz = mesh.copyCoordinates()
        val weights = masks.weights(identity, source, mesh, segmentation, maxWorkingBytes, isCurrent)
        if (!isCurrent()) throw CancellationException()
        val roi = roiFor(identity, weights, xyz, width, height)
        val x0 = roi[0]
        val y0 = roi[1]
        val roiWidth = roi[2]
        val roiHeight = roi[3]
        val faceWidth = faceWidth(xyz, width)
        val fw = faceWidth.toDouble()

        val rig = Rig(session, programs, cache, version, stepRank, roiWidth, roiHeight, floatPrecise)
        var current =
            rig.produce("blemish.roi", upstream, x0, y0, roiWidth, roiHeight) {
                session.acquire(roiWidth, roiHeight, TextureFormat.RGBA8, "blemish_roi").also {
                    session.pass(
                        programs.get("blemish_copy", version),
                        it,
                        Bindings().texture("source", input),
                        UniformBlock().ivec2("uRoi", x0, y0),
                    )
                }
            }
        val preRepair = current
        fun advance(next: Held) {
            rig.drop(current)
            current = next
        }

        if (strength > 0.0) {
            val blurRadius = scaledRadius(fw, 6)
            val peakRadius = scaledRadius(fw, 2)
            val blur = rig.blurRgba("blemish.blur", current, blurRadius)
            val maskTexture = rig.produce("blemish.mask", identity) { masks.upload(session, weights, isCurrent) }
            val protect =
                rig.produce("blemish.protect", identity, x0, y0, roiWidth, roiHeight) {
                    ProtectMapStage.build(
                        session = session,
                        programs = programs,
                        version = ProtectMapStage.PROGRAM_VERSION,
                        roiX = x0,
                        roiY = y0,
                        roiWidth = roiWidth,
                        roiHeight = roiHeight,
                        imageWidth = width,
                        imageHeight = height,
                        coordinates = xyz,
                        isCurrent = isCurrent,
                    )
                }
            val score =
                rig.produce("blemish.score", upstream, identity, protect.key.digest, blurRadius, faceWidth) {
                    session.acquire(roiWidth, roiHeight, rig.scoreFormat, "blemish_score").also {
                        session.pass(
                            programs.get("blemish_score", version),
                            it,
                            Bindings()
                                .texture("uIn", current.texture)
                                .texture("uBlur", blur.texture)
                                .texture("uMask", maskTexture.texture)
                                .texture("uProtect", protect.texture),
                            UniformBlock()
                                .ivec2("uRoi", x0, y0)
                                .ivec2("uImageSize", width, height)
                                .ivec2("uMaskSize", weights.width, weights.height)
                                .float("uFaceWidth", faceWidth),
                        )
                    }
                }
            val bandX0 = max(0, peakRadius - x0)
            val bandY0 = max(0, peakRadius - y0)
            val bandX1 = min(roiWidth, width - peakRadius - x0)
            val bandY1 = min(roiHeight, height - peakRadius - y0)
            val peak =
                rig.produce("blemish.peak", score.key.digest, peakRadius) {
                    session.acquire(roiWidth, roiHeight, rig.scoreFormat, "blemish_peak").also {
                        session.pass(
                            programs.get("blemish_nms", version),
                            it,
                            Bindings().texture("uScore", score.texture),
                            UniformBlock()
                                .int("uRadius", peakRadius)
                                .ivec2("uBand0", bandX0, bandY0)
                                .ivec2("uBand1", bandX1, bandY1),
                        )
                    }
                }
            val detectionKey =
                StageKeys.of(
                    "blemish.detect",
                    version,
                    upstream,
                    identity,
                    faceWidth,
                    peakRadius,
                )
            val candidates = synchronized(candidateCache) { candidateCache[detectionKey.digest] } ?: run {
                selectCandidates(peak.texture.framebuffer, roiWidth, roiHeight, x0, y0, isCurrent).also {
                    synchronized(candidateCache) {
                        if (candidateCache.size >= 4) candidateCache.remove(candidateCache.keys.first())
                        candidateCache[detectionKey.digest] = it
                    }
                }
            }
            lastCandidates = candidates
            if (candidates.isEmpty() && tone <= 0.0) {
                rig.drop(maskTexture)
                rig.drop(protect)
                rig.drop(blur)
                rig.drop(score)
                rig.drop(peak)
                rig.drop(current)
                return input
            }
            if (candidates.isNotEmpty()) {
                val repaired =
                    rig.produce("blemish.repaired", upstream, detectionKey.digest, strength, corrected) {
                    session.acquire(roiWidth, roiHeight, TextureFormat.RGBA8, "blemish_repaired").also {
                        val inputsKey = "$upstream|${detectionKey.digest}|$x0,$y0,${roiWidth}x$roiHeight"
                        val cachedInputs = synchronized(repairInputs) { repairInputs[inputsKey] }
                        val pixels: IntArray
                        val protectLow: BooleanArray
                        val skin: FloatArray
                        if (cachedInputs != null) {
                            pixels = cachedInputs.pixels
                            protectLow = cachedInputs.protectLow
                            skin = cachedInputs.skin
                        } else {
                            val bitmap = Readback.toImmutableBitmap(session, current.texture, isCurrent)
                            val readPixels = IntArray(roiWidth * roiHeight)
                            try {
                                bitmap.getPixels(readPixels, 0, roiWidth, 0, 0, roiWidth, roiHeight)
                            } finally {
                                bitmap.recycle()
                            }
                            val bits =
                                rig.produce("blemish.protect.bits", protect.key.digest) {
                                    session.acquire(roiWidth, roiHeight, TextureFormat.RGBA8, "blemish_protect_bits").also {
                                        session.pass(
                                            programs.get("blemish_protect_bits", version),
                                            it,
                                            Bindings().texture("source", protect.texture),
                                        )
                                    }
                                }
                            val bitsBitmap = Readback.toImmutableBitmap(session, bits.texture, isCurrent)
                            val bitsPixels = IntArray(roiWidth * roiHeight)
                            try {
                                bitsBitmap.getPixels(bitsPixels, 0, roiWidth, 0, 0, roiWidth, roiHeight)
                            } finally {
                                bitsBitmap.recycle()
                            }
                            rig.drop(bits)
                            pixels = readPixels
                            protectLow =
                                BooleanArray(roiWidth * roiHeight) { ((bitsPixels[it] shr 16) and 255) != 0 }
                            skin = skinRoi(weights, x0, y0, roiWidth, roiHeight, width, height)
                            synchronized(repairInputs) {
                                repairInputs[inputsKey] = RepairInputs(inputsKey, pixels, protectLow, skin)
                            }
                        }
                        if (!isCurrent()) throw CancellationException()
                        val out =
                            BlemishRepairCpu.repair(
                                pixels = pixels,
                                roiWidth = roiWidth,
                                roiHeight = roiHeight,
                                roiX = x0,
                                roiY = y0,
                                imageWidth = width,
                                imageHeight = height,
                                skin = skin,
                                protectLow = protectLow,
                                candidates = candidates,
                                strength = strength,
                                faceWidth = fw,
                                corrected = corrected,
                                isCurrent = isCurrent,
                            )
                        uploadRgba(it.handle, out, roiWidth, roiHeight)
                    }
                }
                current = repaired
            }
            rig.drop(maskTexture)
            rig.drop(protect)
            rig.drop(blur)
            rig.drop(score)
            rig.drop(peak)
        }

        if (tone > 0.0) {
            val base = current
            val maskTexture = rig.produce("blemish.mask", identity) { masks.upload(session, weights, isCurrent) }
            val protect =
                rig.produce("blemish.protect", identity, x0, y0, roiWidth, roiHeight) {
                    ProtectMapStage.build(
                        session = session,
                        programs = programs,
                        version = ProtectMapStage.PROGRAM_VERSION,
                        roiX = x0,
                        roiY = y0,
                        roiWidth = roiWidth,
                        roiHeight = roiHeight,
                        imageWidth = width,
                        imageHeight = height,
                        coordinates = xyz,
                        isCurrent = isCurrent,
                    )
                }
            val planes =
                rig.produce("blemish.planes", identity, base.key.digest, protect.key.digest) {
                    session.acquire(roiWidth, roiHeight, rig.twoFormat, "blemish_planes").also {
                        session.pass(
                            programs.get("blemish_planes", version),
                            it,
                            Bindings()
                                .texture("uIn", base.texture)
                                .texture("uMask", maskTexture.texture)
                                .texture("uProtect", protect.texture),
                            UniformBlock()
                                .ivec2("uRoi", x0, y0)
                                .ivec2("uImageSize", width, height)
                                .ivec2("uMaskSize", weights.width, weights.height),
                        )
                    }
                }
            val ref =
                rig.slidingMax(
                    tag = "blemish.ref",
                    guide = planes,
                    radius = scaledRadius(fw, 4),
                    corrected = corrected,
                )
            val refS = rig.box1("blemish.refs", ref, scaledRadius(fw, 3))
            val blurRgb =
                rig.blurRgba(
                    tag = "blemish.blur.rep",
                    guide = base,
                    radius = scaledRadius(fw, 6),
                    format = rig.softBlurFormat,
                )
            val edges =
                if (corrected) {
                    rig.produce("blemish.edges", base.key.digest, faceWidth) {
                        session.acquire(roiWidth, roiHeight, rig.planeFormat, "blemish_edges").also {
                            session.pass(
                                programs.get("blemish_edges", version),
                                it,
                                Bindings().texture("uIn", base.texture),
                                UniformBlock().float("uFaceWidth", faceWidth),
                            )
                        }
                    }
                } else {
                    null
                }
            val mix = corrected && (parameters.faceAmount != 1.0 || parameters.neckAmount != 1.0)
            val chin = xyz[152 * 3 + 1] * height - .5
            val chin0 = (chin - faceWidth * .04).toFloat()
            val chin1 = (chin + faceWidth * .12).toFloat()
            advance(
                rig.produce(
                    "blemish.compose",
                    identity,
                    base.key.digest,
                    planes.key.digest,
                    refS.key.digest,
                    blurRgb.key.digest,
                    edges?.key?.digest ?: "none",
                    tone,
                    corrected,
                    mix,
                    parameters.faceAmount,
                    parameters.neckAmount,
                ) {
                    session.acquire(roiWidth, roiHeight, TextureFormat.RGBA8, "blemish_compose").also {
                        session.pass(
                            programs.get("blemish_compose", version),
                            it,
                            Bindings()
                                .texture("uIn", preRepair.texture)
                                .texture("uRepaired", base.texture)
                                .texture("uPlanes", planes.texture)
                                .texture("uRefS", refS.texture)
                                .texture("uBlurRGB", blurRgb.texture)
                                .texture("uEdges", edges?.texture ?: refS.texture)
                                .texture("uMask", maskTexture.texture)
                                .texture("uProtect", protect.texture),
                            UniformBlock()
                                .ivec2("uRoi", x0, y0)
                                .ivec2("uImageSize", width, height)
                                .ivec2("uMaskSize", weights.width, weights.height)
                                .float("uTone", tone.toFloat())
                                .int("uCorrected", if (corrected) 1 else 0)
                                .int("uMix", if (mix) 1 else 0)
                                .float("uFace", parameters.faceAmount.toFloat())
                                .float("uNeck", parameters.neckAmount.toFloat())
                                .float("uChin0", chin0)
                                .float("uChin1", chin1),
                        )
                    }
                },
            )
            rig.drop(edges)
            rig.drop(maskTexture)
            rig.drop(protect)
            rig.drop(planes)
            rig.drop(ref)
            rig.drop(refS)
            rig.drop(blurRgb)
        }

        val output = session.acquire(width, height, TextureFormat.RGBA8, "blemish_out")
        var keep = false
        try {
            session.pass(
                programs.get("skin_composite", version),
                output,
                Bindings().texture("uInput", input).texture("uRoiOut", current.texture),
                UniformBlock().ivec2("uRoi", x0, y0),
            )
            keep = true
            return output
        } finally {
            rig.drop(current)
            if (preRepair !== current) rig.drop(preRepair)
            if (!keep) session.release(output)
        }
    }

    private fun selectCandidates(
        framebuffer: Int, roiWidth: Int, roiHeight: Int, x0: Int, y0: Int, isCurrent: () -> Boolean,
    ): List<PortraitBlemishKernel.Point> {
        val packet = NativeGpu.blemishCandidates(framebuffer, roiWidth, roiHeight, x0, y0, isCurrent)
        return List(packet.size / 3) { i -> PortraitBlemishKernel.Point(packet[i * 3].toInt(), packet[i * 3 + 1].toInt(), packet[i * 3 + 2]) }
    }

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

    private fun uploadRgba(
        handle: Int,
        pixels: IntArray,
        width: Int,
        height: Int,
    ) {
        val bitmap = android.graphics.Bitmap.createBitmap(pixels, width, height, android.graphics.Bitmap.Config.ARGB_8888)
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
        precise: Boolean,
    ) {
        val rgbaFormat: TextureFormat = if (precise) TextureFormat.RGBA32F else TextureFormat.RGBA16F
        val twoFormat: TextureFormat = TextureFormat.RG16F
        val planeFormat: TextureFormat = TextureFormat.R16F
        val softBlurFormat: TextureFormat = TextureFormat.RGBA16F
        val scoreFormat: TextureFormat = if (precise) TextureFormat.RG32F else TextureFormat.RG16F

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

        fun blurRgba(
            tag: String,
            guide: Held,
            radius: Int,
            format: TextureFormat = rgbaFormat,
        ): Held {
            val horizontal =
                produce("$tag.h", guide.key.digest, radius, keep = false) {
                    session.acquire(roiWidth, roiHeight, format, "$tag h").also {
                        session.pass(
                            programs.get("blemish_blur", version),
                            it,
                            Bindings().texture("source", guide.texture),
                            UniformBlock().int("uDir", 0).int("uRadius", radius),
                        )
                    }
                }
            val vertical =
                produce(tag, guide.key.digest, radius) {
                    session.acquire(roiWidth, roiHeight, format, tag).also {
                        session.pass(
                            programs.get("blemish_blur", version),
                            it,
                            Bindings().texture("source", horizontal.texture),
                            UniformBlock().int("uDir", 1).int("uRadius", radius),
                        )
                    }
                }
            drop(horizontal)
            return vertical
        }

        fun box1(
            tag: String,
            guide: Held,
            radius: Int,
        ): Held {
            val horizontal =
                produce("$tag.h", guide.key.digest, radius, keep = false) {
                    session.acquire(roiWidth, roiHeight, planeFormat, "$tag h").also {
                        session.pass(
                            programs.get("blemish_box1", version),
                            it,
                            Bindings().texture("source", guide.texture),
                            UniformBlock().int("uDir", 0).int("uRadius", radius),
                        )
                    }
                }
            val vertical =
                produce(tag, guide.key.digest, radius) {
                    session.acquire(roiWidth, roiHeight, planeFormat, tag).also {
                        session.pass(
                            programs.get("blemish_box1", version),
                            it,
                            Bindings().texture("source", horizontal.texture),
                            UniformBlock().int("uDir", 1).int("uRadius", radius),
                        )
                    }
                }
            drop(horizontal)
            return vertical
        }

        fun slidingMax(
            tag: String,
            guide: Held,
            radius: Int,
            corrected: Boolean,
        ): Held {
            val rows =
                produce("$tag.row", guide.key.digest, radius, corrected, keep = false) {
                    session.acquire(roiWidth, roiHeight, planeFormat, "$tag row").also {
                        session.pass(
                            programs.get("blemish_max", version),
                            it,
                            Bindings().texture("source", guide.texture),
                            UniformBlock()
                                .int("uDir", 0)
                                .int("uRadius", radius)
                                .int("uChannel", 1)
                                .int("uCorrected", if (corrected) 1 else 0),
                        )
                    }
                }
            val columns =
                produce(tag, guide.key.digest, radius, corrected) {
                    session.acquire(roiWidth, roiHeight, planeFormat, tag).also {
                        session.pass(
                            programs.get("blemish_max", version),
                            it,
                            Bindings().texture("source", rows.texture),
                            UniformBlock()
                                .int("uDir", 1)
                                .int("uRadius", radius)
                                .int("uChannel", 0)
                                .int("uCorrected", if (corrected) 1 else 0),
                        )
                    }
                }
            drop(rows)
            return columns
        }
    }

    private fun roiFor(
        identity: String,
        weights: PortraitSkinMaskWeights,
        xyz: FloatArray,
        width: Int,
        height: Int,
    ): IntArray {
        val key = "$identity|blemish-bounds-v1"
        synchronized(roiCache) {
            roiCache[key]?.let { return it }
        }
        var left = width.toFloat()
        var top = height.toFloat()
        var right = 0f
        var bottom = 0f
        for (index in OVAL) {
            left = min(left, xyz[index * 3] * width)
            right = max(right, xyz[index * 3] * width)
            top = min(top, xyz[index * 3 + 1] * height)
            bottom = max(bottom, xyz[index * 3 + 1] * height)
        }
        val faceWidth = max(8f, right - left)
        var l8 = width.toFloat(); var r8 = 0f; var t8 = height.toFloat(); var b8 = 0f
        var l0 = width.toFloat(); var r0 = 0f; var t0 = height.toFloat(); var b0 = 0f
        for (y in 0 until weights.height) {
            for (x in 0 until weights.width) {
                val w = weights.weights[y * weights.width + x]
                val px = x.toFloat() * width / weights.width
                val px1 = (x + 1f) * width / weights.width
                val py = y.toFloat() * height / weights.height
                val py1 = (y + 1f) * height / weights.height
                if (w > 0.8f) {
                    l8 = min(l8, px); r8 = max(r8, px1); t8 = min(t8, py); b8 = max(b8, py1)
                }
                if (w > 0.001f) {
                    l0 = min(l0, px); r0 = max(r0, px1); t0 = min(t0, py); b0 = max(b0, py1)
                }
            }
        }
        if (r8 > l8) {
            left = l8; right = r8; top = t8; bottom = b8
        } else {
            left = l0; right = r0; top = t0; bottom = b0
        }
        val pad = faceWidth * 0.06f + 6f
        val x0 = floor(left - pad).toInt().coerceIn(0, width)
        val y0 = floor(top - pad).toInt().coerceIn(0, height)
        val x1 = ceil(right + pad).toInt().coerceIn(x0, width)
        val y1 = ceil(bottom + pad).toInt().coerceIn(y0, height)
        val roi = intArrayOf(x0, y0, x1 - x0, y1 - y0)
        synchronized(roiCache) {
            if (roiCache.size >= 8) roiCache.remove(roiCache.keys.first())
            roiCache[key] = roi
        }
        return roi
    }

    private fun faceWidth(
        xyz: FloatArray,
        width: Int,
    ): Float {
        var lo = Float.MAX_VALUE
        var hi = -Float.MAX_VALUE
        for (index in OVAL) {
            lo = min(lo, xyz[index * 3] * width)
            hi = max(hi, xyz[index * 3] * width)
        }
        return max(8f, hi - lo)
    }

    private fun scaledRadius(
        faceWidth: Double,
        base: Int,
    ): Int = max(1, (base * faceWidth / 400.0).roundToInt())

    private val roiCache = LinkedHashMap<String, IntArray>()

    private companion object {
        val OVAL =
            intArrayOf(
                10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288,
                397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136,
                172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109,
            )
    }
}
