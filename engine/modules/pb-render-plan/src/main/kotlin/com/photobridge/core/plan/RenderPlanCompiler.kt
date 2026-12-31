package com.photobridge.core.plan

import com.photobridge.core.model.LutCodec
import com.photobridge.core.model.PortraitAnalysisAssetPort
import com.photobridge.core.model.PortraitAnalysisIdentity
import com.photobridge.core.model.PortraitCodec
import com.photobridge.core.model.PortraitShapeCodec
import com.photobridge.core.model.PipelineLimits
import com.photobridge.core.model.RawDevelopCodec
import com.photobridge.core.model.RecipeValidator
import com.photobridge.core.model.ToneCodec
import com.photobridge.core.model.ViewportCodec
import com.photobridge.core.model.precision.PrecisionCompiler
import com.photobridge.core.render.CurrentPipelineCapabilities
import com.photobridge.core.render.RenderLimit
import com.photobridge.core.render.RenderRequest
import java.security.MessageDigest
import java.util.concurrent.CancellationException

object RenderPlanCompiler {
    fun compile(
        request: RenderRequest,
        decodeWidth: Int,
        decodeHeight: Int,
        assets: PortraitAnalysisAssetPort?,
        baseProfile: () -> String,
        warp: WarpPlan? = null,
        sourceHandlesRawDevelop: Boolean = false,
        isCurrent: () -> Boolean,
    ): RenderPlan {
        PrecisionCompiler.checkStages(request.precision.id, CurrentPipelineCapabilities.stages)?.let {
            throw RenderLimit(it.code, "${it.stage ?: "plan"}: ${it.message}")
        }
        RecipeValidator.firstIssue(request.recipe)?.let { throw RenderLimit(it.code, it.message) }
        val maxSide = request.maxSide
        if (maxSide != 0 &&
            maxSide !in 1..PipelineLimits.MAX_DIMENSION
        ) {
            throw RenderLimit("OUTPUT_SPEC_INVALID", "maxSide $maxSide is outside 1..32768")
        }
        if (!isCurrent()) throw CancellationException()

        val portrait = portraitPlan(request, assets, baseProfile, isCurrent)

        val luts =
            try {
                LutCodec.instances(request.recipe).filter { it.enabled }
            } catch (e: IllegalArgumentException) {
                throw RenderLimit("RECIPE_UNSUPPORTED", e.message ?: "Unsupported recipe", e)
            } catch (e: IllegalStateException) {
                throw RenderLimit("RECIPE_UNSUPPORTED", e.message ?: "Unsupported recipe", e)
            }
        val viewport =
            try {
                ViewportCodec.read(request.recipe)
            } catch (e: IllegalArgumentException) {
                throw RenderLimit("RECIPE_UNSUPPORTED", e.message ?: "Unsupported recipe", e)
            } catch (e: IllegalStateException) {
                throw RenderLimit("RECIPE_UNSUPPORTED", e.message ?: "Unsupported recipe", e)
            }
        val postDevelop = if (sourceHandlesRawDevelop) {
            RawDevelopCodec.forPostDevelopStages(request.recipe)
        } else {
            request.recipe
        }
        val toneDocument = PortraitCodec.without(PortraitShapeCodec.without(postDevelop))
        val tone =
            try {
                ToneCodec.compile(ViewportCodec.withoutViewport(LutCodec.toneDocument(toneDocument)))
            } catch (e: IllegalArgumentException) {
                throw RenderLimit("RECIPE_UNSUPPORTED", e.message ?: "Unsupported recipe", e)
            } catch (e: IllegalStateException) {
                throw RenderLimit("RECIPE_UNSUPPORTED", e.message ?: "Unsupported recipe", e)
            }
        if (!isCurrent()) throw CancellationException()
        return RenderPlan(
            request = request,
            tone = tone,
            luts = luts,
            viewport = viewport,
            geometry = ViewportPlanner.plan(viewport, decodeWidth, decodeHeight, maxSide, request.purpose),
            portrait = portrait,
            warp = warp,
            planHash =
                planHash(
                    request,
                    (portrait?.data?.let { it.sourceHash + "/" + it.baseProfile } ?: "") + "/" + (warp?.grid?.contentHash ?: ""),
                ),
        )
    }

    private fun portraitPlan(
        request: RenderRequest,
        assets: PortraitAnalysisAssetPort?,
        baseProfile: () -> String,
        isCurrent: () -> Boolean,
    ): PortraitPlan? {
        val spec = PortraitCodec.read(request.recipe) ?: return null
        val skinEnabled = PortraitCodec.enabled(request.recipe)
        if (!skinEnabled) return null
        val port = assets ?: throw RenderLimit("ASSET_MISSING_OR_INVALID", "Portrait analysis resolver is unavailable")
        val data =
            try {
                port.resolve(spec.asset.versionId, spec.asset.hash, isCurrent)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw RenderLimit("ASSET_MISSING_OR_INVALID", "Restore the fixed portrait analysis version", e)
            }
        if (!isCurrent()) throw CancellationException()
        if (data.sourceHash != request.sourceRevision.substringAfterLast(':')) {
            throw RenderLimit("RECIPE_SOURCE_MISMATCH", "Portrait analysis belongs to another source")
        }
        if (data.developHash != PortraitAnalysisIdentity.developHash(request.recipe)) {
            throw RenderLimit("PORTRAIT_ANALYSIS_STALE", "Base development changed; explicitly reanalyse and bind people")
        }
        if (data.baseProfile != baseProfile()) {
            throw RenderLimit("PORTRAIT_ANALYSIS_STALE", "Base processing profile changed; explicitly reanalyse")
        }
        val byId = data.faces.associateBy { it.id }
        val faces =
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
        val foreheadNeeded =
            spec.wrinkleVersion >= 2 &&
                faces.any {
                    it.second.forehead > 0.0 ||
                        it.second.glabella > 0.0 ||
                        it.second.nasolabial > 0.0 ||
                        it.second.eyeWrinkle > 0.0
                }
        if (foreheadNeeded && data.faceProfile != PortraitCodec.FOREHEAD_FACE_PROFILE) {
            throw RenderLimit(
                "PORTRAIT_FACE_PROFILE_UNSUPPORTED",
                "Forehead region requires the fixed supported landmark profile",
            )
        }
        return PortraitPlan(
            data = data,
            skinEnabled = skinEnabled,
            autoHealVersion = spec.autoHealVersion,
            wrinkleVersion = spec.wrinkleVersion,
            detailVersion = spec.detailVersion,
            faces =
                faces.map { (face, parameters) ->
                    PortraitFacePlan(
                        faceId = face.id,
                        mesh = face.mesh,
                        parameters = parameters,
                        effects =
                            PortraitEffects(
                                skin = parameters.active,
                                heal =
                                    parameters.heal > 0.0 ||
                                        (spec.autoHealVersion == 3 && parameters.healTone > 0.0),
                                forehead = parameters.forehead > 0.0,
                                glabella = parameters.glabella > 0.0,
                                nasolabial = parameters.nasolabial > 0.0,
                                eyeWrinkle = parameters.eyeWrinkle > 0.0,
                                darkCircle = parameters.darkCircle > 0.0,
                                teeth = parameters.teeth > 0.0,
                                sclera = parameters.sclera > 0.0,
                                eyeClarity = parameters.eyeClarity > 0.0,
                            ),
                    )
                },
        )
    }

    private fun planHash(
        request: RenderRequest,
        assets: String,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val text =
            listOf(
                request.recipe.hash,
                request.sourceRevision,
                request.maxSide.toString(),
                request.purpose.name,
                request.includePresentation.toString(),
                assets,
            ).joinToString("\u001F")
        return digest.digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
