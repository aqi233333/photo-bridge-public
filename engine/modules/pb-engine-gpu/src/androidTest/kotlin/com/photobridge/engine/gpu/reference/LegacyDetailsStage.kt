package com.photobridge.engine.gpu.reference

import android.graphics.Bitmap
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.model.FaceMesh
import com.photobridge.core.model.PortraitSkinParameters
import com.photobridge.engine.color.PortraitSkinMaskWeights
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

internal class LegacyDetailsStage(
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
        faceId: String,
        mesh: FaceMesh,
        segmentation: ColorMatchSegmentation,
        parameters: PortraitSkinParameters,
        maxWorkingBytes: Long,
        isCurrent: () -> Boolean,
    ): GlTexture {
        if (!isCurrent()) throw CancellationException()
        val width = source.width
        val height = source.height
        val xyz = mesh.copyCoordinates()
        val dark = parameters.darkCircle > 0.0 && parameters.faceAmount > 0.0
        val teeth = parameters.teeth > 0.0 && parameters.faceAmount > 0.0
        val sclera = parameters.sclera > 0.0 && parameters.faceAmount > 0.0
        val clarity = parameters.eyeClarity > 0.0 && parameters.faceAmount > 0.0
        if (!dark && !teeth && !sclera && !clarity) return input

        val faceWidth = faceWidth(xyz, width)
        val darkRadius = if (dark) scaledRadius(faceWidth, 22f) else 0
        val clarityRadius = if (clarity) scaledRadius(faceWidth, 2f) else 0
        val roi = roiFor(xyz, width, height, dark, teeth, sclera, clarity, darkRadius, clarityRadius) ?: return input
        val x0 = roi[0]
        val y0 = roi[1]
        val roiWidth = roi[2]
        val roiHeight = roi[3]

        val rig = Rig(session, programs, cache, version, stepRank, roiWidth, roiHeight)
        var current =
            rig.produce("details.roi", upstream, faceId, x0, y0, roiWidth, roiHeight) {
                session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "details_roi").also {
                    session.pass(
                        programs.get("skin_roi", version),
                        it,
                        Bindings().texture("source", input),
                        UniformBlock().ivec2("uRoi", x0, y0),
                    )
                }
            }
        fun advance(next: Held) {
            rig.drop(current)
            current = next
        }

        val faceAmount = parameters.faceAmount.toFloat()

        if (dark) {
            val low =
                rig.low(
                    tag = "details.dc",
                    guide = current,
                    radius = darkRadius,
                )
            val protect =
                rig.produce("details.protect", identity, x0, y0, roiWidth, roiHeight) {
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
            val weights: PortraitSkinMaskWeights =
                masks.weights(identity, source, mesh, segmentation, maxWorkingBytes, isCurrent)
            val eyeX = doubleArrayOf(x(xyz, width, 145), x(xyz, width, 374))
            val eyeY = doubleArrayOf(y(xyz, height, 145) + faceWidth * .055, y(xyz, height, 374) + faceWidth * .055)
            val rx = faceWidth * .13
            val ry = faceWidth * .055
            val amount = parameters.darkCircle.toFloat() * faceAmount
            advance(
                rig.produce(
                    "details.dc",
                    identity,
                    current.key.digest,
                    low.key.digest,
                    protect.key.digest,
                    amount,
                ) {
                    val maskTexture = masks.upload(session, weights, isCurrent)
                    try {
                        session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "details_dc").also {
                            session.pass(
                                programs.get("details_dark_circle", version),
                                it,
                                Bindings()
                                    .texture("uIn", current.texture)
                                    .texture("uLow", low.texture)
                                    .texture("uMask", maskTexture)
                                    .texture("uProtect", protect.texture),
                                UniformBlock()
                                    .ivec2("uRoi", x0, y0)
                                    .ivec2("uImageSize", width, height)
                                    .ivec2("uMaskSize", weights.width, weights.height)
                                    .vec4(
                                        "uEye",
                                        eyeX[0].toFloat(),
                                        eyeY[0].toFloat(),
                                        eyeX[1].toFloat(),
                                        eyeY[1].toFloat(),
                                    ).vec2("uRad", rx.toFloat(), ry.toFloat())
                                    .float("uAmount", amount),
                            )
                        }
                    } finally {
                        session.release(maskTexture)
                    }
                },
            )
            rig.drop(low)
            rig.drop(protect)
        }

        if (teeth) {
            val box = polygonBounds(xyz, width, height, MOUTH)
            if (box != null) {
                val packed = packedPolygon(xyz, width, height, MOUTH)
                val amount = parameters.teeth.toFloat() * faceAmount
                advance(
                    rig.produce("details.teeth", identity, current.key.digest, amount) {
                        session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "details_teeth").also {
                            session.pass(
                                programs.get("details_polygon", version),
                                it,
                                Bindings().texture("uIn", current.texture),
                                UniformBlock()
                                    .ivec2("uRoi", x0, y0)
                                    .array4f("uPolyV[0]", packed)
                                    .int("uN", MOUTH.size)
                                    .float("uAmount", amount)
                                    .float("uLow", 0.35f)
                                    .float("uHigh", 0.65f),
                            )
                        }
                    },
                )
            }
        }

        if (sclera) {
            val amount = parameters.sclera.toFloat() * faceAmount
            for ((tag, indices) in listOf("l" to EYE_L, "r" to EYE_R)) {
                if (polygonBounds(xyz, width, height, indices) == null) continue
                val packed = packedPolygon(xyz, width, height, indices)
                advance(
                    rig.produce("details.sclera.$tag", identity, current.key.digest, amount) {
                        session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "details_sclera_$tag").also {
                            session.pass(
                                programs.get("details_polygon", version),
                                it,
                                Bindings().texture("uIn", current.texture),
                                UniformBlock()
                                    .ivec2("uRoi", x0, y0)
                                    .array4f("uPolyV[0]", packed)
                                    .int("uN", indices.size)
                                    .float("uAmount", amount)
                                    .float("uLow", 0.50f)
                                    .float("uHigh", 0.75f),
                            )
                        }
                    },
                )
            }
        }

        if (clarity) {
            val low = rig.low("details.ec", current, clarityRadius)
            val amount = parameters.eyeClarity.toFloat() * faceAmount
            for ((tag, indices) in listOf("l" to EYE_L, "r" to EYE_R)) {
                if (polygonBounds(xyz, width, height, indices) == null) continue
                val packed = packedPolygon(xyz, width, height, indices)
                advance(
                    rig.produce("details.ec.$tag", identity, current.key.digest, low.key.digest, amount) {
                        session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "details_ec_$tag").also {
                            session.pass(
                                programs.get("details_eye_clarity", version),
                                it,
                                Bindings()
                                    .texture("uIn", current.texture)
                                    .texture("uLow", low.texture),
                                UniformBlock()
                                    .ivec2("uRoi", x0, y0)
                                    .array4f("uPolyV[0]", packed)
                                    .int("uN", indices.size)
                                    .float("uAmount", amount),
                            )
                        }
                    },
                )
            }
            rig.drop(low)
        }

        val output = session.acquire(width, height, TextureFormat.RGBA8, "details_out")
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
            if (!keep) session.release(output)
        }
    }

    private fun Rig.low(
        tag: String,
        guide: Held,
        radius: Int,
    ): Held {
        val luma =
            produce("$tag.lum", guide.key.digest) {
                session.acquire(roiWidth, roiHeight, TextureFormat.R16F, "$tag lum").also {
                    session.pass(
                        programs.get("details_luma", version),
                        it,
                        Bindings().texture("source", guide.texture),
                    )
                }
            }
        val horizontal =
            produce("$tag.box.h", luma.key.digest, radius, keep = false) {
                session.acquire(roiWidth, roiHeight, TextureFormat.R16F, "$tag box h").also {
                    session.pass(
                        programs.get("details_box", version),
                        it,
                        Bindings().texture("source", luma.texture),
                        UniformBlock().int("uDir", 0).int("uRadius", radius),
                    )
                }
            }
        val low =
            produce("$tag.low", luma.key.digest, radius) {
                session.acquire(roiWidth, roiHeight, TextureFormat.R16F, "$tag low").also {
                    session.pass(
                        programs.get("details_box", version),
                        it,
                        Bindings().texture("source", horizontal.texture),
                        UniformBlock().int("uDir", 1).int("uRadius", radius),
                    )
                }
            }
        drop(horizontal)
        drop(luma)
        return low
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

        fun drop(held: Held) {
            if (!held.cached) session.release(held.texture)
        }
    }

    private fun roiFor(
        xyz: FloatArray,
        width: Int,
        height: Int,
        dark: Boolean,
        teeth: Boolean,
        sclera: Boolean,
        clarity: Boolean,
        darkRadius: Int,
        clarityRadius: Int,
    ): IntArray? {
        var left = Int.MAX_VALUE
        var top = Int.MAX_VALUE
        var right = -1
        var bottom = -1

        fun add(
            x0: Int,
            y0: Int,
            x1: Int,
            y1: Int,
        ) {
            if (x0 > x1 || y0 > y1) return
            left = min(left, x0)
            top = min(top, y0)
            right = max(right, x1)
            bottom = max(bottom, y1)
        }

        if (dark) {
            val fw = faceWidth(xyz, width)
            for (eye in intArrayOf(145, 374)) {
                val cx = x(xyz, width, eye)
                val cy = y(xyz, height, eye) + fw * .055
                val rx = fw * .13
                val ry = fw * .055
                val bx0 = max(0, (cx - rx).toInt())
                val by0 = max(0, (cy - ry).toInt())
                val bx1 = min(width, (cx + rx + 1).toInt())
                val by1 = min(height, (cy + ry + 1).toInt())
                add(bx0 - darkRadius, by0 - darkRadius, bx1 - 1 + darkRadius, by1 - 1 + darkRadius)
            }
        }
        if (teeth) polygonBounds(xyz, width, height, MOUTH)?.let { add(it[0], it[1], it[2], it[3]) }
        for (indices in listOf(EYE_L, EYE_R)) {
            if (sclera) polygonBounds(xyz, width, height, indices)?.let { add(it[0], it[1], it[2], it[3]) }
            if (clarity) {
                polygonBounds(xyz, width, height, indices)?.let {
                    add(it[0] - clarityRadius, it[1] - clarityRadius, it[2] + clarityRadius, it[3] + clarityRadius)
                }
            }
        }
        if (right < left || bottom < top) return null
        val x0 = left.coerceIn(0, width - 1)
        val y0 = top.coerceIn(0, height - 1)
        val x1 = right.coerceIn(0, width - 1)
        val y1 = bottom.coerceIn(0, height - 1)
        if (x1 < x0 || y1 < y0) return null
        return intArrayOf(x0, y0, x1 - x0 + 1, y1 - y0 + 1)
    }

    private fun polygonBounds(
        xyz: FloatArray,
        width: Int,
        height: Int,
        indices: IntArray,
    ): IntArray? {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (i in indices) {
            val px = xyz[i * 3] * width - .5f
            val py = xyz[i * 3 + 1] * height - .5f
            minX = min(minX, px)
            minY = min(minY, py)
            maxX = max(maxX, px)
            maxY = max(maxY, py)
        }
        val x0 = max(0, minX.toInt())
        val y0 = max(0, minY.toInt())
        val x1 = min(width - 1, ceil(maxX).toInt())
        val y1 = min(height - 1, ceil(maxY).toInt())
        if (x0 > x1 || y0 > y1) return null
        return intArrayOf(x0, y0, x1, y1)
    }

    private fun packedPolygon(
        xyz: FloatArray,
        width: Int,
        height: Int,
        indices: IntArray,
    ): FloatArray {
        val packed = FloatArray(8 * 4)
        indices.forEachIndexed { k, index ->
            packed[k * 2] = xyz[index * 3] * width - .5f
            packed[k * 2 + 1] = xyz[index * 3 + 1] * height - .5f
        }
        return packed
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

    private companion object {
        val MOUTH = intArrayOf(78, 81, 13, 311, 308, 402, 14, 178)
        val EYE_L = intArrayOf(33, 160, 158, 133, 153, 144)
        val EYE_R = intArrayOf(362, 385, 387, 263, 373, 380)
        val OVAL =
            intArrayOf(
                10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288,
                397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136,
                172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109,
            )

        fun x(
            xyz: FloatArray,
            width: Int,
            index: Int,
        ): Double = xyz[index * 3] * width - .5

        fun y(
            xyz: FloatArray,
            height: Int,
            index: Int,
        ): Double = xyz[index * 3 + 1] * height - .5

        fun scaledRadius(
            faceWidth: Float,
            reference: Float,
        ): Int = max(1, floor(faceWidth * reference / 400f + 0.5f).toInt())
    }
}
