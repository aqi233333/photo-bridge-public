package com.photobridge.engine.jpeg

import android.graphics.Bitmap
import com.photobridge.core.model.JsonArray
import com.photobridge.core.model.JsonNumber
import com.photobridge.core.model.JsonObject
import com.photobridge.core.model.JsonString
import com.photobridge.core.model.PortraitAnalysisAssetPort
import com.photobridge.core.model.PortraitAnalysisIdentity
import com.photobridge.core.model.PortraitAnalysisPacket
import com.photobridge.core.model.PortraitCodec
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.precision.CoordinateSpace
import com.photobridge.core.render.EffectCompilation
import com.photobridge.core.render.EffectProcessor
import com.photobridge.core.render.ImageDescriptor
import com.photobridge.core.render.PreparedBaseEffect
import com.photobridge.core.render.RenderLimit
import com.photobridge.core.render.RenderRequest
import com.photobridge.engine.color.NativePortraitSkin
import com.photobridge.engine.color.PortraitAutoHeal
import com.photobridge.engine.color.PortraitDetails
import com.photobridge.engine.color.PortraitDetailsKernel
import com.photobridge.engine.color.PortraitForehead
import com.photobridge.engine.color.PortraitForeheadKernel
import com.photobridge.engine.color.PortraitSkinLimit
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class PortraitSkinProcessor(
    private val assets: PortraitAnalysisAssetPort,
    private val baseProfile: () -> String,
) : EffectProcessor {
    override val id = PortraitCodec.TYPE

    override fun compile(
        document: RecipeDocument,
        request: RenderRequest,
    ) = compile(document, request) { true }

    override fun compile(
        document: RecipeDocument,
        request: RenderRequest,
        isCurrent: () -> Boolean,
    ): EffectCompilation {
        if (!isCurrent()) throw CancellationException()
        val spec = PortraitCodec.read(document)
        val remaining = PortraitCodec.without(document)
        if (spec == null) return EffectCompilation(remaining, null, setOf(PortraitCodec.TYPE))
        val skinEnabled = PortraitCodec.enabled(document)
        if (!skinEnabled) return EffectCompilation(remaining, null, setOf(PortraitCodec.TYPE))
        val fixedBytes = PortraitAnalysisPacket.MAX_BYTES * 6L
        val budgetBytes = request.resources.maxWorkingBytes
        if (fixedBytes >
            request.resources.maxWorkingBytes
        ) {
            throw RenderLimit("MEMORY_BUDGET_EXCEEDED", "Portrait analysis preparation exceeds request budget")
        }
        val data =
            try {
                assets.resolve(spec.asset.versionId, spec.asset.hash, isCurrent)
            } catch (
                e: CancellationException,
            ) {
                throw e
            } catch (e: Exception) {
                throw RenderLimit("ASSET_MISSING_OR_INVALID", "Restore the fixed portrait analysis version", e)
            }
        if (!isCurrent()) throw CancellationException()
        if (data.sourceHash !=
            request.sourceRevision.substringAfterLast(':')
        ) {
            throw RenderLimit("RECIPE_SOURCE_MISMATCH", "Portrait analysis belongs to another source")
        }
        if (data.developHash !=
            PortraitAnalysisIdentity.developHash(request.recipe)
        ) {
            throw RenderLimit("PORTRAIT_ANALYSIS_STALE", "Base development changed; explicitly reanalyse and bind people")
        }
        if (data.baseProfile != baseProfile()) {
            throw RenderLimit(
                "PORTRAIT_ANALYSIS_STALE",
                "Base processing profile changed; explicitly reanalyse",
            )
        }
        val foreheadProfile =
            (document.root["nodes"] as JsonArray).values.map { it as JsonObject }.any {
                it["type"] == JsonString(PortraitCodec.TYPE) &&
                    (it["nodeSchema"] as JsonNumber).value.intValueExact() >= 6
            }
        if (foreheadProfile) {
            if (data.faceProfile !=
                PortraitCodec.FOREHEAD_FACE_PROFILE
            ) {
                throw RenderLimit("PORTRAIT_FACE_PROFILE_UNSUPPORTED", "Forehead region requires the fixed supported landmark profile")
            }

            fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }
            val packet = hex(MessageDigest.getInstance("SHA-256").digest(PortraitAnalysisPacket.encode(data)))
            if (packet != spec.asset.hash) throw RenderLimit("ASSET_MISSING_OR_INVALID", "Fixed forehead analysis content differs")
            val digest = MessageDigest.getInstance("SHA-256")
            try {
                request.source.inputStream().use { input ->
                    val buffer = ByteArray(16384)
                    while (true) {
                        if (!isCurrent() ||
                            Thread.currentThread().isInterrupted
                        ) {
                            throw CancellationException()
                        }
                        val count = input.read(buffer)
                        if (count <
                            0
                        ) {
                            break
                        }
                        digest.update(buffer, 0, count)
                    }
                }
            } catch (
                e: CancellationException,
            ) {
                throw e
            } catch (e: java.io.IOException) {
                throw RenderLimit("SOURCE_MISSING_OR_INVALID", "Fixed forehead source cannot be read", e)
            }
            if (hex(digest.digest()) != data.sourceHash) throw RenderLimit("RECIPE_SOURCE_MISMATCH", "Fixed forehead source bytes differ")
        }
        val byId = data.faces.associateBy { it.id }
        if (skinEnabled && spec.wrinkleVersion >= 2) {
            for (binding in spec.bindings) {
                val face =
                    byId[binding.faceId] ?: throw RenderLimit("PORTRAIT_FACE_BINDING_MISSING", "The fixed analysis has no bound person")
                if (binding.parameters.faceAmount > 0) {
                    val xyz = face.mesh.copyCoordinates()
                    if (binding.parameters.forehead > 0 &&
                        !PortraitForeheadKernel.hasRegion(xyz, data.baseWidth, data.baseHeight, 0)
                    ) {
                        throw RenderLimit(
                            "PORTRAIT_FOREHEAD_REGION_UNAVAILABLE",
                            "No applicable forehead geometry; reset this parameter or reanalyse",
                        )
                    }
                    if (binding.parameters.glabella > 0 &&
                        !PortraitForeheadKernel.hasRegion(xyz, data.baseWidth, data.baseHeight, 1)
                    ) {
                        throw RenderLimit(
                            "PORTRAIT_GLABELLA_REGION_UNAVAILABLE",
                            "No applicable glabella geometry; reset this parameter or reanalyse",
                        )
                    }
                    if (binding.parameters.nasolabial > 0 &&
                        !PortraitForeheadKernel.hasRegionCancellable(xyz, data.baseWidth, data.baseHeight, 2, isCurrent) &&
                        !PortraitForeheadKernel.hasRegionCancellable(xyz, data.baseWidth, data.baseHeight, 3, isCurrent)
                    ) {
                        throw RenderLimit(
                            "PORTRAIT_NASOLABIAL_REGION_UNAVAILABLE",
                            "No applicable nasolabial geometry; reset this parameter or reanalyse",
                        )
                    }
                    if (spec.wrinkleVersion >= 4 &&
                        binding.parameters.eyeWrinkle > 0 &&
                        !PortraitForeheadKernel.hasRegion(xyz, data.baseWidth, data.baseHeight, 4) &&
                        !PortraitForeheadKernel.hasRegion(xyz, data.baseWidth, data.baseHeight, 5)
                    ) {
                        throw RenderLimit(
                            "PORTRAIT_EYE_WRINKLE_REGION_UNAVAILABLE",
                            "No applicable eye-area geometry; reset this parameter or reanalyse",
                        )
                    }
                    if (spec.detailVersion >= 1 &&
                        binding.parameters.darkCircle > 0 &&
                        !PortraitDetailsKernel.hasDarkCircleRegion(xyz, data.baseWidth, data.baseHeight)
                    ) {
                        throw RenderLimit(
                            "PORTRAIT_DARK_CIRCLE_REGION_UNAVAILABLE",
                            "No applicable under-eye geometry; reset this parameter or reanalyse",
                        )
                    }
                    if (spec.detailVersion >= 2 &&
                        binding.parameters.teeth > 0 &&
                        !PortraitDetailsKernel.hasTeethRegion(xyz, data.baseWidth, data.baseHeight)
                    ) {
                        throw RenderLimit(
                            "PORTRAIT_TEETH_REGION_UNAVAILABLE",
                            "No applicable mouth geometry; reset this parameter or reanalyse",
                        )
                    }
                    if (spec.detailVersion >= 3 &&
                        binding.parameters.sclera > 0 &&
                        !PortraitDetailsKernel.hasScleraRegion(xyz, data.baseWidth, data.baseHeight)
                    ) {
                        throw RenderLimit(
                            "PORTRAIT_SCLERA_REGION_UNAVAILABLE",
                            "No applicable eye-white geometry; reset this parameter or reanalyse",
                        )
                    }
                    if (spec.detailVersion >= 4 &&
                        binding.parameters.eyeClarity > 0 &&
                        !PortraitDetailsKernel.hasEyeClarityRegion(xyz, data.baseWidth, data.baseHeight)
                    ) {
                        throw RenderLimit(
                            "PORTRAIT_EYE_CLARITY_REGION_UNAVAILABLE",
                            "No applicable eye geometry; reset this parameter or reanalyse",
                        )
                    }
                }
            }
        }
        val ordered =
            if (!skinEnabled) {
                emptyList()
            } else {
                spec.bindings
                    .sortedBy { it.faceId }
                    .map { binding ->
                        (
                            byId[binding.faceId] ?: throw RenderLimit(
                                "PORTRAIT_FACE_BINDING_MISSING",
                                "The fixed analysis has no bound person",
                            )
                        ) to binding.parameters
                    }.filter { it.second.active }
            }
        return EffectCompilation(
            remaining,
            object : PreparedBaseEffect {
                override val workingBytes = fixedBytes

                override fun validateBase(
                    width: Int,
                    height: Int,
                ) {
                    if (width != data.baseWidth ||
                        height != data.baseHeight
                    ) {
                        throw RenderLimit("PORTRAIT_ANALYSIS_STALE", "Base geometry differs from the fixed analysis")
                    }
                }

                override fun scratchBytes(
                    width: Int,
                    height: Int,
                ): Long {
                    if (ordered.isEmpty()) return 0L
                    if (width < 32 ||
                        height < 32
                    ) {
                        throw RenderLimit("PORTRAIT_SIZE_UNSUPPORTED", "Portrait processing requires both decoded edges at least 32 pixels")
                    }
                    val healBytes =
                        if (ordered.any {
                                it.second.heal > 0.0 || (spec.autoHealVersion == 3 && it.second.healTone > 0.0)
                            }
                        ) {
                            PortraitAutoHeal.workingBytes(width, height)
                        } else {
                            0L
                        }
                    val foreheadBytes =
                        if (ordered.any {
                                it.second.forehead > 0.0 ||
                                    it.second.glabella > 0.0 ||
                                    it.second.nasolabial > 0.0 ||
                                    it.second.eyeWrinkle > 0.0
                            }
                        ) {
                            PortraitForehead.workingBytes(width, height)
                        } else {
                            0L
                        }
                    val detailBytes =
                        if (ordered.any {
                                it.second.darkCircle > 0.0 || it.second.teeth > 0.0 || it.second.sclera > 0.0 || it.second.eyeClarity > 0.0
                            }
                        ) {
                            PortraitDetails.workingBytes(width, height)
                        } else {
                            0L
                        }
                    val skinBytes =
                        ordered.maxOfOrNull { (face, _) ->
                            NativePortraitSkin.workingBytes(width, height, face.mesh, data.segmentation)
                        } ?: 0L
                    return maxOf(skinBytes, healBytes, foreheadBytes, detailBytes)
                }

                override fun apply(
                    bitmap: Bitmap,
                    descriptor: ImageDescriptor,
                    isCurrent: () -> Boolean,
                ) {
                    require(descriptor.coordinates == CoordinateSpace.SOURCE_NORMALIZED)
                    val bytes = scratchBytes(bitmap.width, bitmap.height)
                    val protectFactor: FloatArray? = null
                    for ((face, parameters) in ordered) {
                        if (!isCurrent()) throw CancellationException()
                        try {
                            NativePortraitSkin.applyToPrivate(
                                bitmap,
                                face.mesh,
                                data.segmentation,
                                parameters,
                                budgetBytes,
                                protectFactor,
                                isCurrent,
                            )
                            if (parameters.heal > 0.0 ||
                                (spec.autoHealVersion == 3 && parameters.healTone > 0.0)
                            ) {
                                PortraitAutoHeal.applyToPrivate(
                                    bitmap,
                                    face.mesh,
                                    data.segmentation,
                                    parameters.heal,
                                    parameters.healTone,
                                    spec.autoHealVersion == 3,
                                    parameters.faceAmount,
                                    parameters.neckAmount,
                                    bytes,
                                    protectFactor,
                                    isCurrent,
                                )
                            }
                            if (parameters.forehead >
                                0.0
                            ) {
                                PortraitForehead.applyToPrivate(
                                    bitmap,
                                    face.mesh,
                                    data.segmentation,
                                    parameters.forehead,
                                    parameters.faceAmount,
                                    bytes,
                                    protectFactor,
                                    isCurrent,
                                )
                            }
                            if (parameters.glabella >
                                0.0
                            ) {
                                PortraitForehead.applyGlabellaToPrivate(
                                    bitmap,
                                    face.mesh,
                                    data.segmentation,
                                    parameters.glabella,
                                    parameters.faceAmount,
                                    bytes,
                                    protectFactor,
                                    isCurrent,
                                )
                            }
                            if (parameters.nasolabial >
                                0.0
                            ) {
                                PortraitForehead.applyNasolabialToPrivate(
                                    bitmap,
                                    face.mesh,
                                    data.segmentation,
                                    parameters.nasolabial,
                                    parameters.faceAmount,
                                    bytes,
                                    protectFactor,
                                    isCurrent,
                                )
                            }
                            if (parameters.eyeWrinkle >
                                0.0
                            ) {
                                PortraitForehead.applyEyeWrinklesToPrivate(
                                    bitmap,
                                    face.mesh,
                                    data.segmentation,
                                    parameters.eyeWrinkle,
                                    parameters.faceAmount,
                                    bytes,
                                    protectFactor,
                                    isCurrent,
                                )
                            }
                            if (parameters.darkCircle >
                                0.0
                            ) {
                                PortraitDetails.applyDarkCircleToPrivate(
                                    bitmap,
                                    face.mesh,
                                    data.segmentation,
                                    parameters.darkCircle,
                                    parameters.faceAmount,
                                    bytes,
                                    protectFactor,
                                    isCurrent,
                                )
                            }
                            if (parameters.teeth >
                                0.0
                            ) {
                                PortraitDetails.applyTeethToPrivate(
                                    bitmap,
                                    face.mesh,
                                    parameters.teeth,
                                    parameters.faceAmount,
                                    bytes,
                                    protectFactor,
                                    isCurrent,
                                )
                            }
                            if (parameters.sclera >
                                0.0
                            ) {
                                PortraitDetails.applyScleraToPrivate(
                                    bitmap,
                                    face.mesh,
                                    parameters.sclera,
                                    parameters.faceAmount,
                                    bytes,
                                    protectFactor,
                                    isCurrent,
                                )
                            }
                            if (parameters.eyeClarity >
                                0.0
                            ) {
                                PortraitDetails.applyEyeClarityToPrivate(
                                    bitmap,
                                    face.mesh,
                                    parameters.eyeClarity,
                                    parameters.faceAmount,
                                    bytes,
                                    protectFactor,
                                    isCurrent,
                                )
                            }
                        } catch (e: PortraitSkinLimit) {
                            throw RenderLimit(e.code, e.message ?: "Portrait processing exceeded budget", e)
                        }
                    }
                }
            },
            setOf(PortraitCodec.TYPE),
        )
    }
}
