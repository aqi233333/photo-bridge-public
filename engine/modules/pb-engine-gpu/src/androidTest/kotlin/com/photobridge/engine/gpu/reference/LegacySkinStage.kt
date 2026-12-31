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
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

internal class LegacySkinStage(
    val masks: SkinMaskStage = SkinMaskStage(),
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
        val weights = masks.weights(identity, source, mesh, segmentation, maxWorkingBytes, isCurrent)
        val xyz = mesh.copyCoordinates()
        val roi = roiFor(identity, weights, xyz, source.width, source.height)
        val x0 = roi[0]
        val y0 = roi[1]
        val roiWidth = roi[2]
        val roiHeight = roi[3]
        if (roiWidth < 3 || roiHeight < 3) return input

        val width = source.width
        val height = source.height
        val faceWidth = faceWidth(xyz, width)
        val chin = xyz[152 * 3 + 1] * height - 0.5f - y0
        val chin0 = chin - 0.04f * faceWidth
        val chin1 = chin + 0.12f * faceWidth
        val radius = scaledRadius(faceWidth, 14f)

        val rig = Rig(session, programs, cache, version, stepRank, roiWidth, roiHeight)
        val protect = rig.protect(identity, x0, y0, xyz, width, height, isCurrent)
        val roiTexture =
            rig.produce("skin.roi", upstream, faceId, x0, y0, roiWidth, roiHeight) {
                session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "skin_roi").also {
                    session.pass(
                        programs.get("skin_roi", version),
                        it,
                        Bindings().texture("source", input),
                        UniformBlock().ivec2("uRoi", x0, y0),
                    )
                }
            }
        val weight =
            rig.produce(
                "skin.weight",
                ROI_ALGORITHM,
                weights.width,
                weights.height,
                protect.key.digest,
                roiTexture.key.digest,
                chin0,
                chin1,
                parameters.faceAmount,
                parameters.neckAmount,
            ) {
                val maskTexture = masks.upload(session, weights, isCurrent)
                try {
                    session.acquire(roiWidth, roiHeight, TextureFormat.R16F, "skin_weight").also {
                        session.pass(
                            programs.get("skin_weight", version),
                            it,
                            Bindings()
                                .texture("uMask", maskTexture)
                                .texture("uProtect", protect.texture)
                                .texture("uRoiTex", roiTexture.texture),
                            UniformBlock()
                                .ivec2("uRoi", x0, y0)
                                .ivec2("uImageSize", width, height)
                                .ivec2("uMaskSize", weights.width, weights.height)
                                .float("uFace", parameters.faceAmount.toFloat())
                                .float("uNeck", parameters.neckAmount.toFloat())
                                .float("uChin0", chin0)
                                .float("uChin1", chin1),
                        )
                    }
                } finally {
                    session.release(maskTexture)
                }
            }

        val fine = rig.guided("skin.gf.fine", roiTexture, max(1, radius / 3), 0.0004f)
        val base = rig.guided("skin.gf.base", roiTexture, radius, 0.0008f)

        var current = roiTexture
        fun advance(next: Held) {
            rig.drop(current)
            current = next
        }

        if (parameters.smooth > 0.0) {
            advance(
                rig.produce(
                    "skin.smooth",
                    current.key.digest,
                    weight.key.digest,
                    fine.key.digest,
                    base.key.digest,
                    parameters.smooth,
                    parameters.texture,
                ) {
                    session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "skin_smooth").also {
                        session.pass(
                            programs.get("skin_smooth", version),
                            it,
                            Bindings()
                                .texture("uCh", current.texture)
                                .texture("uFine", fine.texture)
                                .texture("uBase", base.texture)
                                .texture("uWeight", weight.texture),
                            UniformBlock()
                                .float("uSmooth", parameters.smooth.toFloat())
                                .float("uTexture", parameters.texture.toFloat()),
                        )
                    }
                },
            )
        }

        fun tone(
            type: Int,
            amount: Double,
        ) {
            if (amount <= 0.0) return
            advance(
                rig.produce("skin.tone", current.key.digest, weight.key.digest, type, amount) {
                    session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "skin_tone").also {
                        session.pass(
                            programs.get("skin_tone", version),
                            it,
                            Bindings().texture("uIn", current.texture).texture("uWeight", weight.texture),
                            UniformBlock().int("uType", type).float("uAmount", amount.toFloat()),
                        )
                    }
                },
            )
        }
        tone(0, parameters.whiten)
        tone(1, parameters.rosy)
        tone(if (parameters.temperature > 0.0) 3 else 2, abs(parameters.temperature))

        if (parameters.unify > 0.0) {
            val unifyRadius = scaledRadius(faceWidth, 32f)
            val lowKey = rig.keyOf("skin.unify.v", current.key.digest, weight.key.digest, unifyRadius)
            val cachedUnify = rig.lift("skin.unify.apply", lowKey.digest, weight.key.digest, parameters.unify)
            if (cachedUnify != null) {
                advance(cachedUnify)
            } else {
                val horizontal =
                    rig.produce("skin.unify.h", current.key.digest, weight.key.digest, unifyRadius, keep = false) {
                        session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "skin_unify_h").also {
                            session.pass(
                                programs.get("skin_unify_h", version),
                                it,
                                Bindings().texture("uIn", current.texture).texture("uWeight", weight.texture),
                                UniformBlock().int("uRadius", unifyRadius),
                            )
                        }
                    }
                val low =
                    rig.produce("skin.unify.v", current.key.digest, weight.key.digest, unifyRadius) {
                        session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "skin_unify_low").also {
                            session.pass(
                                programs.get("skin_box", version),
                                it,
                                Bindings().texture("source", horizontal.texture),
                                UniformBlock().int("uDir", 1).int("uRadius", unifyRadius),
                            )
                        }
                    }
                rig.drop(horizontal)
                advance(
                    rig.produce("skin.unify.apply", low.key.digest, weight.key.digest, parameters.unify) {
                        session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "skin_unify").also {
                            session.pass(
                                programs.get("skin_unify_apply", version),
                                it,
                                Bindings()
                                    .texture("uIn", current.texture)
                                    .texture("uWeight", weight.texture)
                                    .texture("uLow", low.texture),
                                UniformBlock().float("uUnify", parameters.unify.toFloat()),
                            )
                        }
                    },
                )
                rig.drop(low)
            }
        }

        if (parameters.matte > 0.003) {
            val matteRadius = scaledRadius(faceWidth, 5f)
            val matteBaseKey = rig.keyOf("skin.matte.base", current.key.digest, matteRadius, MATTE_EPS)
            val cachedMatte =
                rig.lift("skin.matte.apply", current.key.digest, weight.key.digest, matteBaseKey.digest, parameters.matte)
            if (cachedMatte != null) {
                advance(cachedMatte)
            } else {
                val statsH =
                    rig.produce("skin.matte.stats.h", current.key.digest, matteRadius, keep = false) {
                        session.acquire(roiWidth, roiHeight, TextureFormat.RG16F, "skin_matte_stats_h").also {
                            session.pass(
                                programs.get("skin_stats_h", version),
                                it,
                                Bindings().texture("source", current.texture),
                                UniformBlock().int("uRadius", matteRadius),
                            )
                        }
                    }
                val stats =
                    rig.produce("skin.matte.stats.v", current.key.digest, matteRadius, keep = false) {
                        session.acquire(roiWidth, roiHeight, TextureFormat.RG16F, "skin_matte_stats").also {
                            session.pass(
                                programs.get("skin_box", version),
                                it,
                                Bindings().texture("source", statsH.texture),
                                UniformBlock().int("uDir", 1).int("uRadius", matteRadius),
                            )
                        }
                    }
                rig.drop(statsH)
                val ab =
                    rig.produce("skin.matte.ab", current.key.digest, matteRadius, MATTE_EPS, keep = false) {
                        session.acquire(roiWidth, roiHeight, TextureFormat.RG16F, "skin_matte_ab").also {
                            session.pass(
                                programs.get("skin_matte_ab", version),
                                it,
                                Bindings().texture("uStats", stats.texture),
                                UniformBlock().float("uEps", MATTE_EPS),
                            )
                        }
                    }
                rig.drop(stats)
                val blurH =
                    rig.produce("skin.matte.blur.h", current.key.digest, matteRadius, MATTE_EPS, keep = false) {
                        session.acquire(roiWidth, roiHeight, TextureFormat.RG16F, "skin_matte_blur_h").also {
                            session.pass(
                                programs.get("skin_box", version),
                                it,
                                Bindings().texture("source", ab.texture),
                                UniformBlock().int("uDir", 0).int("uRadius", matteRadius),
                            )
                        }
                    }
                val blur =
                    rig.produce("skin.matte.blur.v", current.key.digest, matteRadius, MATTE_EPS, keep = false) {
                        session.acquire(roiWidth, roiHeight, TextureFormat.RG16F, "skin_matte_blur").also {
                            session.pass(
                                programs.get("skin_box", version),
                                it,
                                Bindings().texture("source", blurH.texture),
                                UniformBlock().int("uDir", 1).int("uRadius", matteRadius),
                            )
                        }
                    }
                rig.drop(ab)
                rig.drop(blurH)
                val matteBase =
                    rig.produce("skin.matte.base", current.key.digest, matteRadius, MATTE_EPS) {
                        session.acquire(roiWidth, roiHeight, TextureFormat.R16F, "skin_matte_base").also {
                            session.pass(
                                programs.get("skin_matte_base", version),
                                it,
                                Bindings().texture("uAB", blur.texture).texture("uGuide", current.texture),
                            )
                        }
                    }
                rig.drop(blur)
                advance(
                    rig.produce("skin.matte.apply", current.key.digest, weight.key.digest, matteBase.key.digest, parameters.matte) {
                        session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "skin_matte").also {
                            session.pass(
                                programs.get("skin_matte_apply", version),
                                it,
                                Bindings()
                                    .texture("uIn", current.texture)
                                    .texture("uBase", matteBase.texture)
                                    .texture("uWeight", weight.texture),
                                UniformBlock().float("uMatte", parameters.matte.toFloat()),
                            )
                        }
                    },
                )
                rig.drop(matteBase)
            }
        }

        if (abs(parameters.clarity) > 0.003) {
            val clarityRadius = scaledRadius(faceWidth, 24f)
            val blurKey = rig.keyOf("skin.clarity.box.v", current.key.digest, clarityRadius)
            val cachedClarity =
                rig.lift("skin.clarity.apply", current.key.digest, weight.key.digest, blurKey.digest, parameters.clarity)
            if (cachedClarity != null) {
                advance(cachedClarity)
            } else {
                val blurH =
                    rig.produce("skin.clarity.box.h", current.key.digest, clarityRadius) {
                        session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "skin_clarity_box_h").also {
                            session.pass(
                                programs.get("skin_box", version),
                                it,
                                Bindings().texture("source", current.texture),
                                UniformBlock().int("uDir", 0).int("uRadius", clarityRadius),
                            )
                        }
                    }
                val blur =
                    rig.produce("skin.clarity.box.v", current.key.digest, clarityRadius) {
                        session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "skin_clarity_box").also {
                            session.pass(
                                programs.get("skin_box", version),
                                it,
                                Bindings().texture("source", blurH.texture),
                                UniformBlock().int("uDir", 1).int("uRadius", clarityRadius),
                            )
                        }
                    }
                rig.drop(blurH)
                advance(
                    rig.produce("skin.clarity.apply", current.key.digest, weight.key.digest, blur.key.digest, parameters.clarity) {
                        session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "skin_clarity").also {
                            session.pass(
                                programs.get("skin_clarity_apply", version),
                                it,
                                Bindings()
                                    .texture("uIn", current.texture)
                                    .texture("uBlur", blur.texture)
                                    .texture("uWeight", weight.texture),
                                UniformBlock().float("uClarity", parameters.clarity.toFloat()),
                            )
                        }
                    },
                )
                rig.drop(blur)
            }
        }

        val output = session.acquire(width, height, TextureFormat.RGBA8, "skin_out")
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
            rig.drop(fine)
            rig.drop(base)
            if (!keep) session.release(output)
        }
    }

    private inner class Rig(
        private val session: GpuSession,
        private val programs: ProgramCache,
        private val cache: StageCache,
        private val version: String,
        private val stepRank: Int,
        private val roiWidth: Int,
        private val roiHeight: Int,
    ) {
        private var passIndex = 0

        private fun nextRank(): Int = stepRank + passIndex++

        fun lift(
            stageId: String,
            vararg parts: Any?,
        ): Held? {
            val key = StageKeys.of(stageId, version, *parts)
            if (!cache.contains(key)) return null
            val texture = cache.lookup(key) ?: return null
            return Held(texture, key, true)
        }

        fun keyOf(
            stageId: String,
            vararg parts: Any?,
        ): StageKey = StageKeys.of(stageId, version, *parts)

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

        fun protect(
            identity: String,
            x0: Int,
            y0: Int,
            xyz: FloatArray,
            width: Int,
            height: Int,
            isCurrent: () -> Boolean,
        ): Held =
            produce("skin.protect", identity, x0, y0, roiWidth, roiHeight) {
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

        fun guided(
            tag: String,
            guide: Held,
            radius: Int,
            eps: Float,
        ): Held {
            lift("$tag.out", guide.key.digest, radius, eps)?.let { return it }
            val statsH =
                produce("$tag.stats.h", guide.key.digest, radius, keep = false) {
                    session.acquire(roiWidth, roiHeight, TextureFormat.RG16F, "$tag stats h").also {
                        session.pass(
                            programs.get("skin_stats_h", version),
                            it,
                            Bindings().texture("source", guide.texture),
                            UniformBlock().int("uRadius", radius),
                        )
                    }
                }
            val stats =
                produce("$tag.stats.v", guide.key.digest, radius, keep = false) {
                    session.acquire(roiWidth, roiHeight, TextureFormat.RG16F, "$tag stats").also {
                        session.pass(
                            programs.get("skin_box", version),
                            it,
                            Bindings().texture("source", statsH.texture),
                            UniformBlock().int("uDir", 1).int("uRadius", radius),
                        )
                    }
                }
            drop(statsH)
            val meanH =
                produce("$tag.mean.h", guide.key.digest, radius, keep = false) {
                    session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "$tag mean h").also {
                        session.pass(
                            programs.get("skin_box", version),
                            it,
                            Bindings().texture("source", guide.texture),
                            UniformBlock().int("uDir", 0).int("uRadius", radius),
                        )
                    }
                }
            val mean =
                produce("$tag.mean.v", guide.key.digest, radius, keep = false) {
                    session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "$tag mean").also {
                        session.pass(
                            programs.get("skin_box", version),
                            it,
                            Bindings().texture("source", meanH.texture),
                            UniformBlock().int("uDir", 1).int("uRadius", radius),
                        )
                    }
                }
            drop(meanH)
            val covH =
                produce("$tag.cov.h", guide.key.digest, radius, keep = false) {
                    session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "$tag cov h").also {
                        session.pass(
                            programs.get("skin_cov_h", version),
                            it,
                            Bindings().texture("source", guide.texture),
                            UniformBlock().int("uRadius", radius),
                        )
                    }
                }
            val cov =
                produce("$tag.cov.v", guide.key.digest, radius, keep = false) {
                    session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "$tag cov").also {
                        session.pass(
                            programs.get("skin_box", version),
                            it,
                            Bindings().texture("source", covH.texture),
                            UniformBlock().int("uDir", 1).int("uRadius", radius),
                        )
                    }
                }
            drop(covH)
            val a =
                produce("$tag.a", guide.key.digest, radius, eps, keep = false) {
                    session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "$tag a").also {
                        session.pass(
                            programs.get("skin_ab", version),
                            it,
                            Bindings()
                                .texture("uMeanP", mean.texture)
                                .texture("uCov", cov.texture)
                                .texture("uStats", stats.texture),
                            UniformBlock().float("uEps", eps).int("uPart", 0),
                        )
                    }
                }
            val b =
                produce("$tag.b", guide.key.digest, radius, eps, keep = false) {
                    session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "$tag b").also {
                        session.pass(
                            programs.get("skin_ab", version),
                            it,
                            Bindings()
                                .texture("uMeanP", mean.texture)
                                .texture("uCov", cov.texture)
                                .texture("uStats", stats.texture),
                            UniformBlock().float("uEps", eps).int("uPart", 1),
                        )
                    }
                }
            drop(stats)
            drop(mean)
            drop(cov)
            val aH = blur("$tag.a", a, radius, 0)
            val bH = blur("$tag.b", b, radius, 0)
            drop(a)
            drop(b)
            val aV = blur("$tag.a", aH, radius, 1)
            val bV = blur("$tag.b", bH, radius, 1)
            drop(aH)
            drop(bH)
            val out =
                produce("$tag.out", guide.key.digest, radius, eps) {
                    session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "$tag out").also {
                        session.pass(
                            programs.get("skin_gf_out", version),
                            it,
                            Bindings()
                                .texture("uMeanA", aV.texture)
                                .texture("uMeanB", bV.texture)
                                .texture("uGuide", guide.texture),
                        )
                    }
                }
            drop(aV)
            drop(bV)
            return out
        }

        private fun blur(
            tag: String,
            source: Held,
            radius: Int,
            dir: Int,
        ): Held =
            produce("$tag.gf.blur", source.key.digest, radius, dir, keep = false) {
                session.acquire(roiWidth, roiHeight, TextureFormat.RGBA16F, "$tag blur $dir").also {
                    session.pass(
                        programs.get("skin_box", version),
                        it,
                        Bindings().texture("source", source.texture),
                        UniformBlock().int("uDir", dir).int("uRadius", radius),
                    )
                }
            }
    }

    private fun roiFor(
        identity: String,
        weights: PortraitSkinMaskWeights,
        xyz: FloatArray,
        width: Int,
        height: Int,
    ): IntArray {
        val key = "$identity|bounds-v1"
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
        for (y in 0 until weights.height) {
            for (x in 0 until weights.width) {
                if (weights.weights[y * weights.width + x] > 0.001f) {
                    left = min(left, x.toFloat() * width / weights.width)
                    right = max(right, (x + 1f) * width / weights.width)
                    top = min(top, y.toFloat() * height / weights.height)
                    bottom = max(bottom, (y + 1f) * height / weights.height)
                }
            }
        }
        val pad = faceWidth * 0.4f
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

    private val roiCache = LinkedHashMap<String, IntArray>()

    private companion object {
        const val ROI_ALGORITHM = "skin-roi-v1"
        const val MATTE_EPS = 0.0004f
        val OVAL =
            intArrayOf(
                10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288,
                397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136,
                172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109,
            )

        fun scaledRadius(
            faceWidth: Float,
            reference: Float,
        ): Int = max(1, floor(faceWidth * reference / 400f + 0.5f).toInt())
    }
}
