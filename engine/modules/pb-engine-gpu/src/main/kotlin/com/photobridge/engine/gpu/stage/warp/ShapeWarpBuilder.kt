package com.photobridge.engine.gpu.stage.warp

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
import com.photobridge.core.model.PortraitShapeBinding
import com.photobridge.core.model.PortraitShapeSpec
import com.photobridge.core.model.PortraitFace
import com.photobridge.core.model.RasterWarpField
import com.photobridge.core.plan.WarpPlan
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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.CancellationException

internal class ShapeWarpBuilder(
    private val supportedFaceProfile: String,
) {
    private val cache = LinkedHashMap<String, WarpPlan>(8, 0.75f, true)

    fun compile(
        request: RenderRequest,
        assets: PortraitAnalysisAssetPort?,
        baseProfile: () -> String,
        isCurrent: () -> Boolean,
    ): WarpPlan? {
        fun current() {
            if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
        }
        current()
        val spec =
            try {
                PortraitShapeCodec.read(request.recipe)
            } catch (e: IllegalArgumentException) {
                throw RenderLimit("RECIPE_UNSUPPORTED", e.message ?: "Effect compilation rejected the recipe", e)
            } catch (e: IllegalStateException) {
                throw RenderLimit("RECIPE_UNSUPPORTED", e.message ?: "Effect compilation failed", e)
            } ?: return null
        if (!spec.enabled) return null
        check(
            PortraitShapeCodec.GRID == PortraitWarpGrid.VERSION &&
                PortraitShapeCodec.COMPOSITION == OrderedWarpField.VERSION &&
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
            } catch (e: CancellationException) {
                throw e
            } catch (_: java.io.IOException) {
                throw RenderLimit("SOURCE_MISSING_OR_INVALID", "Fixed shape source cannot be read")
            }
        if (sourceHash != fixed.sourceHash) throw RenderLimit("RECIPE_SOURCE_MISMATCH", "Source bytes differ from the fixed shape analysis")
        val data =
            try {
                assets?.resolve(spec.asset.versionId, spec.asset.hash, isCurrent)
                    ?: throw IllegalStateException("Portrait analysis resolver is unavailable")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw RenderLimit("ASSET_MISSING_OR_INVALID", "Restore the fixed shape analysis version", e)
            }
        current()
        val packetHash = hex(MessageDigest.getInstance("SHA-256").digest(PortraitAnalysisPacket.encode(data)))
        if (packetHash != spec.asset.hash) {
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
        current()
        val key = keyOf(request, spec, bound)
        cache[key]?.let { return it }
        val base = GeometryFrame(GeometrySpace.BASE, fixed.baseWidth, fixed.baseHeight)
        val identity = GeometryIdentity(request.sourceRevision, spec.asset.hash, PortraitWarpGrid.VERSION)
        val people =
            bound.map { (binding, face) ->
                current()
                val grid =
                    try {
                        when (spec.algorithmVersion) {
                            1 -> PortraitSmallFace.buildWithSampler(base, identity, face.mesh, binding.parameters, isCurrent, NativeWarpGrid::build)
                            2 -> PortraitFaceShapeV2.buildWithSampler(base, identity, face.mesh, binding.parameters, isCurrent, NativeWarpGrid::build)
                            3 -> PortraitFaceShapeV3.buildWithSampler(base, identity, face.mesh, binding.parameters, isCurrent, NativeWarpGrid::build)
                            4 -> PortraitFaceShapeV4.buildWithSampler(base, identity, face.mesh, binding.parameters, isCurrent, NativeWarpGrid::build)
                            5 -> PortraitFaceShapeV5.buildWithSampler(base, identity, face.mesh, binding.parameters, isCurrent, NativeWarpGrid::build)
                            6 -> PortraitFaceShapeV6.buildWithSampler(base, identity, face.mesh, binding.parameters, isCurrent, NativeWarpGrid::build)
                            7 -> PortraitFaceShapeV7.buildWithSampler(base, identity, face.mesh, binding.parameters, isCurrent, NativeWarpGrid::build)
                            8 -> PortraitFaceShapeV8.buildWithSampler(base, identity, face.mesh, binding.parameters, isCurrent, NativeWarpGrid::build)
                            9 -> PortraitFaceShapeV9.buildWithSampler(base, identity, face.mesh, binding.parameters, isCurrent, NativeWarpGrid::build)
                            10 -> PortraitFaceShapeV10.buildWithSampler(base, identity, face.mesh, binding.parameters, isCurrent, NativeWarpGrid::build)
                            11 -> PortraitFaceShapeV11.buildWithSampler(base, identity, face.mesh, binding.parameters, isCurrent, NativeWarpGrid::build)
                            12 -> PortraitFaceShapeV12.buildWithSampler(base, identity, face.mesh, binding.parameters, isCurrent, NativeWarpGrid::build)
                            else -> throw IllegalArgumentException("Unsupported shape control version")
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: IllegalArgumentException) {
                        throw RenderLimit("PORTRAIT_GEOMETRY_INVALID", "Face landmarks cannot form a supported shape field")
                    }
                PersonWarp(binding.personId, grid)
            }
        current()
        if (spec.bindings.all { !it.parameters.active }) return null
        if (PortraitCodec.enabled(request.recipe) != spec.legacySkin) {
            throw RenderLimit(
                "PORTRAIT_STAGE_COMBINATION_UNSUPPORTED",
                "Legacy before-tone skin requires an explicit shape combination profile",
            )
        }
        if (spec.legacySkin) PortraitCodec.read(request.recipe)
        val scene: RasterWarpField =
            OrderedWarpField(
                base,
                base.copy(space = GeometrySpace.EDIT),
                identity.copy(algorithm = OrderedWarpField.VERSION),
                people,
            )
        val plan =
            WarpPlan(
                grid = scene,
                pipelineProfile =
                    if (spec.legacySkin) {
                        PreparedGeometryEffect.LEGACY_SKIN_ORDERED_PROFILE
                    } else {
                        PreparedGeometryEffect.ORDERED_PROFILE
                    },
                from = base,
                to = base.copy(space = GeometrySpace.EDIT),
            )
        cache[key] = plan
        while (cache.size > CACHE_ENTRIES) {
            val eldest = cache.entries.iterator()
            if (!eldest.hasNext()) break
            cache.remove(eldest.next().key)
        }
        return plan
    }

    private fun keyOf(
        request: RenderRequest,
        spec: PortraitShapeSpec,
        bound: List<Pair<PortraitShapeBinding, PortraitFace>>,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        listOf(
            request.sourceRevision,
            spec.asset.hash,
            "${spec.source.baseWidth}x${spec.source.baseHeight}",
            spec.algorithmVersion.toString(),
            spec.legacySkin.toString(),
        ).forEach { digest.update(it.toByteArray(Charsets.UTF_8)); digest.update(0) }
        bound.forEach { (binding, face) ->
            listOf(binding.personId, binding.faceId, binding.parameters.toString()).forEach {
                digest.update(it.toByteArray(Charsets.UTF_8))
                digest.update(0)
            }
            val coordinates = face.mesh.copyCoordinates()
            val bytes = ByteBuffer.allocate(coordinates.size * 4).order(ByteOrder.nativeOrder())
            coordinates.forEach(bytes::putFloat)
            digest.update(bytes.array())
        }
        return hex(digest.digest())
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it.toInt() and 255) }

    private companion object {
        const val CACHE_ENTRIES = 4
    }
}
