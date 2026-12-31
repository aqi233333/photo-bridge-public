package com.photobridge.engine.jpeg

import com.photobridge.core.model.GeometryFrame
import com.photobridge.core.model.GeometryIdentity
import com.photobridge.core.model.GeometrySpace
import com.photobridge.core.model.OrderedWarpField
import com.photobridge.core.model.PersonWarp
import com.photobridge.core.model.PortraitAnalysisAssetPort
import com.photobridge.core.model.PortraitAnalysisIdentity
import com.photobridge.core.model.PortraitAnalysisPacket
import com.photobridge.core.model.PortraitCodec
import com.photobridge.core.model.PortraitShapeCodec
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.render.EffectCompilation
import com.photobridge.core.render.EffectProcessor
import com.photobridge.core.render.PreparedGeometryEffect
import com.photobridge.core.render.RenderLimit
import com.photobridge.core.render.RenderRequest
import com.photobridge.engine.color.PortraitFaceShapeV10
import com.photobridge.engine.color.PortraitFaceShapeV11
import com.photobridge.engine.color.PortraitFaceShapeV12
import com.photobridge.engine.color.PortraitFaceShapeV2
import com.photobridge.engine.color.PortraitFaceShapeV3
import com.photobridge.engine.color.PortraitFaceShapeV4
import com.photobridge.engine.color.PortraitFaceShapeV5
import com.photobridge.engine.color.PortraitFaceShapeV6
import com.photobridge.engine.color.PortraitFaceShapeV7
import com.photobridge.engine.color.PortraitFaceShapeV8
import com.photobridge.engine.color.PortraitFaceShapeV9
import com.photobridge.engine.color.PortraitSmallFace
import com.photobridge.engine.color.PortraitWarpGrid
import java.security.MessageDigest
import java.util.concurrent.CancellationException

class PortraitShapeProcessor(
    private val assets: PortraitAnalysisAssetPort,
    private val supportedFaceProfile: String,
    private val baseProfile: () -> String,
) : EffectProcessor {
    init {
        require(supportedFaceProfile.isNotBlank() && supportedFaceProfile.length <= 512)
    }

    override val id = PortraitShapeCodec.TYPE

    companion object {
        const val PREPARATION_BYTES = PortraitAnalysisPacket.MAX_BYTES * 6L + 327680L * 10 + 262144L
    }

    override fun compile(
        document: RecipeDocument,
        request: RenderRequest,
    ) = compile(document, request) { true }

    override fun compile(
        document: RecipeDocument,
        request: RenderRequest,
        isCurrent: () -> Boolean,
    ): EffectCompilation {
        fun current() {
            if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
        }
        current()
        val spec = PortraitShapeCodec.read(document) ?: return EffectCompilation(document, null)
        val remaining = PortraitShapeCodec.without(document)
        if (!PortraitShapeCodec.enabled(document)) return EffectCompilation(document, null, setOf(id))
        if (PREPARATION_BYTES > request.resources.maxWorkingBytes) {
            throw RenderLimit("MEMORY_BUDGET_EXCEEDED", "Fixed shape preparation exceeds the request budget")
        }
        check(
            PortraitShapeCodec.GRID == PortraitWarpGrid.VERSION &&
                PortraitShapeCodec.COMPOSITION == OrderedWarpField.VERSION &&
                PortraitShapeCodec.SAMPLING == PortraitWarpSampler.ORDERED_VERSION &&
                PortraitShapeCodec.PIPELINE == PreparedGeometryEffect.ORDERED_PROFILE,
        )
        val fixed = spec.source
        if (fixed.sourceHash != request.sourceRevision.substringAfterLast(':')) {
            throw RenderLimit("RECIPE_SOURCE_MISMATCH", "Shape belongs to another fixed source")
        }
        if (fixed.developHash != PortraitAnalysisIdentity.developHash(request.recipe) || fixed.baseProfile != baseProfile()) {
            throw RenderLimit("PORTRAIT_ANALYSIS_STALE", "Base development or processing profile changed")
        }
        val sourceHash =
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                request.source.inputStream().use { input ->
                    val buffer = ByteArray(16384)
                    while (true) {
                        current()
                        val n = input.read(buffer)
                        if (n < 0) break
                        digest.update(buffer, 0, n)
                    }
                }
                current()
                hex(digest.digest())
            } catch (
                e: CancellationException,
            ) {
                throw e
            } catch (_: java.io.IOException) {
                throw RenderLimit("SOURCE_MISSING_OR_INVALID", "Fixed shape source cannot be read")
            }
        if (sourceHash != fixed.sourceHash) throw RenderLimit("RECIPE_SOURCE_MISMATCH", "Source bytes differ from the fixed shape analysis")
        val data =
            try {
                assets.resolve(spec.asset.versionId, spec.asset.hash, isCurrent)
            } catch (
                e: CancellationException,
            ) {
                throw e
            } catch (_: Exception) {
                throw RenderLimit("ASSET_MISSING_OR_INVALID", "Restore the fixed shape analysis version")
            }
        current()
        val packetHash = hex(MessageDigest.getInstance("SHA-256").digest(PortraitAnalysisPacket.encode(data)))
        if (packetHash !=
            spec.asset.hash
        ) {
            throw RenderLimit("ASSET_MISSING_OR_INVALID", "Resolved analysis does not match its fixed content hash")
        }
        if (data.faceProfile != supportedFaceProfile) {
            throw RenderLimit(
                "PORTRAIT_FACE_PROFILE_UNSUPPORTED",
                "Fixed landmark producer profile is not supported by these control indices",
            )
        }
        if (data.sourceHash != fixed.sourceHash ||
            data.developHash != fixed.developHash ||
            data.baseProfile != fixed.baseProfile ||
            data.baseWidth != fixed.baseWidth ||
            data.baseHeight != fixed.baseHeight
        ) {
            throw RenderLimit("PORTRAIT_ANALYSIS_STALE", "Fixed shape and analysis Base identity differ")
        }
        val faces = data.faces.associateBy { it.id }
        val bound =
            spec.bindings.map { binding ->
                binding to (
                    faces[binding.faceId]
                        ?: throw RenderLimit("PORTRAIT_FACE_BINDING_MISSING", "The fixed analysis has no bound face")
                )
            }
        val base = GeometryFrame(GeometrySpace.BASE, fixed.baseWidth, fixed.baseHeight)
        val identity = GeometryIdentity(request.sourceRevision, spec.asset.hash, PortraitWarpGrid.VERSION)
        val people =
            bound.map { (binding, face) ->
                current()
                val grid =
                    try {
                        when (spec.algorithmVersion) {
                            1 -> PortraitSmallFace.build(base, identity, face.mesh, binding.parameters, isCurrent)
                            2 -> PortraitFaceShapeV2.build(base, identity, face.mesh, binding.parameters, isCurrent)
                            3 -> PortraitFaceShapeV3.build(base, identity, face.mesh, binding.parameters, isCurrent)
                            4 -> PortraitFaceShapeV4.build(base, identity, face.mesh, binding.parameters, isCurrent)
                            5 -> PortraitFaceShapeV5.build(base, identity, face.mesh, binding.parameters, isCurrent)
                            6 -> PortraitFaceShapeV6.build(base, identity, face.mesh, binding.parameters, isCurrent)
                            7 -> PortraitFaceShapeV7.build(base, identity, face.mesh, binding.parameters, isCurrent)
                            8 -> PortraitFaceShapeV8.build(base, identity, face.mesh, binding.parameters, isCurrent)
                            9 -> PortraitFaceShapeV9.build(base, identity, face.mesh, binding.parameters, isCurrent)
                            10 -> PortraitFaceShapeV10.build(base, identity, face.mesh, binding.parameters, isCurrent)
                            11 -> PortraitFaceShapeV11.build(base, identity, face.mesh, binding.parameters, isCurrent)
                            12 -> PortraitFaceShapeV12.build(base, identity, face.mesh, binding.parameters, isCurrent)
                            else -> throw IllegalArgumentException("Unsupported shape control version")
                        }
                    } catch (
                        e: CancellationException,
                    ) {
                        throw e
                    } catch (
                        _: IllegalArgumentException,
                    ) {
                        throw RenderLimit("PORTRAIT_GEOMETRY_INVALID", "Face landmarks cannot form a supported shape field")
                    }
                PersonWarp(binding.personId, grid)
            }
        current()
        if (spec.bindings.all { !it.parameters.active }) return EffectCompilation(remaining, null, setOf(id))
        if (PortraitCodec.enabled(request.recipe) != spec.legacySkin) {
            throw RenderLimit(
                "PORTRAIT_STAGE_COMBINATION_UNSUPPORTED",
                "Legacy before-tone skin requires an explicit shape combination profile",
            )
        }
        if (spec.legacySkin) PortraitCodec.read(request.recipe)
        val scene =
            OrderedWarpField(base, base.copy(space = GeometrySpace.EDIT), identity.copy(algorithm = OrderedWarpField.VERSION), people)
        current()
        val geometry = FixedPortraitGeometry(scene, request.resources.maxWorkingBytes)
        return EffectCompilation(
            remaining,
            object : PreparedGeometryEffect by geometry {
                override val workingBytes = PREPARATION_BYTES
                override val pipelineProfile =
                    if (spec.legacySkin) PreparedGeometryEffect.LEGACY_SKIN_ORDERED_PROFILE else geometry.pipelineProfile
            },
            setOf(id),
        )
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
}
