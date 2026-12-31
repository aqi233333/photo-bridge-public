package com.photobridge.engine.gpu

import android.content.res.AssetManager
import android.graphics.Bitmap
import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.core.model.CubeLut
import com.photobridge.core.model.LutInstance
import com.photobridge.core.model.PortraitAnalysisAssetPort
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.RecipeValidator
import com.photobridge.core.model.ToneParameters
import com.photobridge.core.model.ViewportCodec
import com.photobridge.core.model.ViewportSpec
import com.photobridge.core.plan.FrameGeometryBuilder
import com.photobridge.core.plan.RenderPlan
import com.photobridge.core.plan.RenderPlanCompiler
import com.photobridge.core.plan.ViewportPlanner
import com.photobridge.core.plan.WarpPlan
import com.photobridge.core.render.BitmapFrame
import com.photobridge.core.render.ImageBackend
import com.photobridge.core.render.ImageWorkAdmission
import com.photobridge.core.render.RenderLimit
import com.photobridge.core.render.RenderPurpose
import com.photobridge.core.render.RenderRequest
import com.photobridge.engine.color.NativeColor
import com.photobridge.engine.gpu.context.GpuContext
import com.photobridge.engine.gpu.context.GpuThread
import com.photobridge.engine.gpu.readback.Readback
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TexturePool
import com.photobridge.engine.gpu.resource.LutTextureCache
import com.photobridge.engine.gpu.session.GpuSession
import com.photobridge.engine.gpu.session.StageCache
import com.photobridge.engine.gpu.source.BitmapSourceCache
import com.photobridge.engine.gpu.source.ImageDecoderSource
import com.photobridge.engine.gpu.source.NativeRawSource
import com.photobridge.engine.gpu.source.SourceGeometry
import com.photobridge.engine.gpu.source.SourceKey
import com.photobridge.engine.gpu.source.SourceMetadata
import com.photobridge.engine.gpu.stage.StageGraph
import com.photobridge.engine.gpu.stage.portrait.mask.SkinMaskStage
import com.photobridge.engine.gpu.stage.warp.ShapeWarpBuilder
import com.photobridge.engine.gpu.stage.warp.WarpAtlasCache
import com.photobridge.engine.raw.RawBackend
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class GpuRenderBackend(
    private val cpuFallback: ImageBackend?,
    private val resolveLut: ((String, String) -> CubeLut)?,
    private val assets: PortraitAnalysisAssetPort?,
    private val baseProfile: () -> String,
    private val shaderAssets: AssetManager,
    private val config: GpuBackendConfig = GpuBackendConfig(),
    supportedFaceProfile: String = "",
    val resolution: ResolutionController = ResolutionController(),
    private val rawSource: RawBackend? = cpuFallback as? RawBackend,
) : ImageBackend {
    override val profileId =
        "gles30-fragment-v1;${NativeColor.ALGORITHM_VERSION};${StageGraph.LUT_VERSION};${StageGraph.USM_VERSION};" +
            "${StageGraph.VIEWPORT_VERSION};${StageGraph.WARP_VERSION};${StageGraph.SOURCE_VERSION};${StageGraph.SKIN_VERSION};" +
            "${StageGraph.BLEMISH_VERSION};${StageGraph.FOREHEAD_VERSION};${StageGraph.DETAILS_VERSION}"

    private val sourceCache = BitmapSourceCache(config.sourceCacheBytes)
    private val lutCache = LutTextureCache()
    private val warpAtlasCache = WarpAtlasCache()
    private val warpBuilder = ShapeWarpBuilder(supportedFaceProfile)
    private val skinMasks = SkinMaskStage()
    private val blemishMasks = SkinMaskStage()
    private val lock = Any()
    private val lifecycle = ReentrantLock()

    private var thread: GpuThread? = null
    private var session: GpuSession? = null
    private var capabilities: GpuCapabilities? = null

    private var consecutiveErrors = 0
    @Volatile private var breakerOpen = false

    @Volatile
    var lastRoute: GpuRoute = GpuRoute.FALLBACK_DISABLED
        private set

    internal var failNextGpuForTest: GpuFailure? = null

    internal var measureStageChainForTest = false

    @Volatile internal var lastStageChainNanos: Long = -1

    override fun precisionPlan(request: RenderRequest) = cpuFallback?.precisionPlan(request) ?: super.precisionPlan(request)

    override fun render(
        source: File,
        sourceRevision: String,
        recipe: RecipeDocument,
        maxSide: Int,
        isCurrent: () -> Boolean,
    ): BitmapFrame = render(RenderRequest(source, sourceRevision, recipe, maxSide, RenderPurpose.LEGACY), isCurrent)

    override fun render(
        request: RenderRequest,
        isCurrent: () -> Boolean,
    ): BitmapFrame = ImageWorkAdmission.run(isCurrent) { lifecycle.withLock { renderAdmitted(request, isCurrent) } }

    fun renderPreview(
        source: File,
        sourceRevision: String,
        recipe: RecipeDocument,
        isCurrent: () -> Boolean,
    ): BitmapFrame =
        render(RenderRequest(source, sourceRevision, recipe, resolution.maxSide(), RenderPurpose.PREVIEW), isCurrent)

    fun advise(request: RenderRequest): RenderAdvice {
        check(synchronized(lock) { thread?.isCurrentThread() != true }) { "Advise outside the GPU render callback" }
        return ImageWorkAdmission.run { lifecycle.withLock { adviseAdmitted(request) } }
    }

    private fun adviseAdmitted(request: RenderRequest): RenderAdvice {
        val plan = try {
            compilePlan(request, { true })
                ?: throw RenderLimit("SOURCE_DECODE_FAILED", "Cannot plan image rendering")
        } catch (failure: GpuFailure) {
            val size = orientedSourceSize(request.source)
                ?: throw RenderLimit("SOURCE_DECODE_FAILED", "Cannot plan image rendering")
            val geometry = ViewportPlanner.plan(readViewportOrNull(request.recipe) ?: ViewportSpec(),
                size.first, size.second, request.maxSide, request.purpose)
            val route = when (failure.code) {
                GpuFailure.Code.RESOURCE_BUDGET -> GpuRoute.FALLBACK_BUDGET
                GpuFailure.Code.UNSUPPORTED -> GpuRoute.FALLBACK_UNSUPPORTED
                GpuFailure.Code.EGL_INIT, GpuFailure.Code.CONTEXT_LOST -> GpuRoute.FALLBACK_CONTEXT_LOST
                else -> GpuRoute.FALLBACK_ERROR
            }
            return RenderAdvice(route, failure.message.orEmpty(), request.maxSide,
                geometry.decodeWidth, geometry.decodeHeight, 0L, config.maxWorkingSide)
        }
        val estimate = estimateBytes(plan, { true })
        val decodeWidth = plan.geometry.decodeWidth
        val decodeHeight = plan.geometry.decodeHeight
        val gpuMaxSide = capabilities?.let { minOf(config.maxWorkingSide, it.maxTextureSize) } ?: config.maxWorkingSide
        fun advice(
            route: GpuRoute,
            reason: String,
        ) = RenderAdvice(route, reason, request.maxSide, decodeWidth, decodeHeight, estimate, gpuMaxSide)

        if (cpuFallback != null && request.purpose == RenderPurpose.FIXED_OUTPUT) return advice(GpuRoute.FALLBACK_DISABLED, "Fixed output always renders on CPU")
        if (!config.enabled) return advice(GpuRoute.FALLBACK_DISABLED, "GPU backend disabled by config")
        if (breakerOpen) return advice(GpuRoute.FALLBACK_DISABLED, "GPU circuit breaker is open")
        val caps =
            try {
                ensureGpu()
            } catch (_: GpuFailure) {
                return advice(GpuRoute.FALLBACK_CONTEXT_LOST, "GL context unavailable")
            }
        if (caps == null) return advice(GpuRoute.FALLBACK_UNSUPPORTED, "OpenGL ES 3.0 context unavailable")
        if (denylisted(caps)) return advice(GpuRoute.FALLBACK_DISABLED, "Device denylisted: ${caps.renderer}")
        if (maxOf(decodeWidth, decodeHeight) > config.maxWorkingSide) {
            return advice(GpuRoute.FALLBACK_UNSUPPORTED, "Working side exceeds ${config.maxWorkingSide}")
        }
        if (!caps.supports(decodeWidth, decodeHeight)) {
            return advice(GpuRoute.FALLBACK_UNSUPPORTED, "GPU capabilities do not cover ${decodeWidth}x$decodeHeight")
        }
        val budgetCap = minOf(config.gpuBudgetBytes, request.resources.maxWorkingBytes)
        if (estimate > budgetCap) {
            return advice(GpuRoute.FALLBACK_BUDGET, "Estimated $estimate B exceeds budget $budgetCap B")
        }
        return advice(GpuRoute.GPU, "Estimated $estimate B within budget")
    }

    fun resetCircuitBreaker() {
        synchronized(lock) {
            consecutiveErrors = 0
            breakerOpen = false
        }
    }

    fun close() {
        check(synchronized(lock) { thread?.isCurrentThread() != true }) { "Close the GPU backend outside its render callback" }
        lifecycle.withLock {
            val active = synchronized(lock) {
                val active = thread
                thread = null
                session = null
                capabilities = null
                active
            }
            active?.close()
            sourceCache.clear()
        }
    }

    private fun renderAdmitted(
        request: RenderRequest,
        isCurrent: () -> Boolean,
    ): BitmapFrame {
        if (!config.enabled || breakerOpen) return fallback(request, GpuRoute.FALLBACK_DISABLED, isCurrent)
        if (cpuFallback != null && request.purpose == RenderPurpose.FIXED_OUTPUT) {
            return fallback(request, GpuRoute.FALLBACK_DISABLED, isCurrent)
        }

        val plan = try {
            compilePlan(request, isCurrent)
                ?: throw RenderLimit("SOURCE_DECODE_FAILED", "Cannot plan image rendering")
        } catch (failure: GpuFailure) {
            return handleGpuFailure(request, failure, isCurrent)
        }
        val caps =
            try {
                ensureGpu()
            } catch (failure: GpuFailure) {
                return handleGpuFailure(request, failure, isCurrent)
            }
        if (caps == null) return fallback(request, GpuRoute.FALLBACK_UNSUPPORTED, isCurrent)
        if (denylisted(caps)) return fallback(request, GpuRoute.FALLBACK_DISABLED, isCurrent)

        val decodeWidth = plan.geometry.decodeWidth
        val decodeHeight = plan.geometry.decodeHeight
        if (maxOf(decodeWidth, decodeHeight) > config.maxWorkingSide || !caps.supports(decodeWidth, decodeHeight)) {
            return fallback(request, GpuRoute.FALLBACK_UNSUPPORTED, isCurrent)
        }
        val estimate = estimateBytes(plan, isCurrent)
        val budgetCap = minOf(config.gpuBudgetBytes, request.resources.maxWorkingBytes)
        if (estimate > budgetCap) return fallback(request, GpuRoute.FALLBACK_BUDGET, isCurrent)

        return try {
            val sourceKey = NativeRawSource.sourceKey(request, plan.geometry.decodeWidth, plan.geometry.decodeHeight)
            val source = sourceBitmap(request, sourceKey, isCurrent)
            val bitmap = renderOnGpu(request, plan, source, sourceKey, isCurrent)
            lastRoute = GpuRoute.GPU
            frameOf(request, plan, bitmap)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (limit: RenderLimit) {
            throw limit
        } catch (failure: GpuFailure) {
            handleGpuFailure(request, failure, isCurrent)
        }
    }

    private fun compilePlan(
        request: RenderRequest,
        isCurrent: () -> Boolean,
    ): RenderPlan? {
        precisionPlan(request)?.let { throw RenderLimit(it.code, "${it.stage ?: "plan"}: ${it.message}") }
        RecipeValidator.firstIssue(request.recipe)?.let { throw RenderLimit(it.code, it.message) }
        if (!isCurrent()) throw CancellationException()

        val oriented = orientedSourceSize(request.source) ?: return null
        val viewport = readViewportOrNull(request.recipe)
        val geometry = ViewportPlanner.plan(viewport ?: ViewportSpec(), oriented.first, oriented.second, request.maxSide, request.purpose)
        if (maxOf(geometry.decodeWidth, geometry.decodeHeight) <= 0) return null
        val warp = buildWarp(request, oriented.first, oriented.second, isCurrent)
        return RenderPlanCompiler.compile(
            request = request,
            decodeWidth = oriented.first,
            decodeHeight = oriented.second,
            assets = assets,
            baseProfile = baseProfile,
            warp = warp,
            sourceHandlesRawDevelop = rawSource != null && !NativeRawSource.isRaster(request.source),
            isCurrent = isCurrent,
        )
    }

    private fun orientedSourceSize(source: File): Pair<Int, Int>? =
        if (NativeRawSource.isRaster(source)) {
            try {
                SourceMetadata.orientedSize(source)
            } catch (_: RenderLimit) {
                null
            }
        } else {
            NativeRawSource.orientedSize(source)
        }

    private fun buildWarp(
        request: RenderRequest,
        sourceWidth: Int,
        sourceHeight: Int,
        isCurrent: () -> Boolean,
    ): WarpPlan? {
        val warp =
            try {
                warpBuilder.compile(request, assets, baseProfile, isCurrent)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (limit: RenderLimit) {
                throw limit
            } catch (e: IllegalArgumentException) {
                throw RenderLimit("RECIPE_UNSUPPORTED", e.message ?: "Shape compilation rejected the recipe", e)
            } catch (e: IllegalStateException) {
                throw RenderLimit("RECIPE_UNSUPPORTED", e.message ?: "Shape compilation failed", e)
            }
        if (warp != null && (warp.from.width != sourceWidth || warp.from.height != sourceHeight)) {
            throw RenderLimit("WARP_GEOMETRY_MISMATCH", "Fixed Base changed")
        }
        return warp
    }

    private fun readViewportOrNull(recipe: RecipeDocument): ViewportSpec? =
        try {
            ViewportCodec.read(recipe)
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IllegalStateException) {
            null
        }

    private fun estimateBytes(
        plan: RenderPlan,
        isCurrent: () -> Boolean,
    ): Long {
        val width = plan.geometry.decodeWidth
        val height = plan.geometry.decodeHeight
        val pixels = width.toLong() * height
        val working = pixels * 4 * 2
        val aux = pixels * 2 * 4
        val small = (width / 4).toLong() * (height / 4) * 8 * 6
        val warpBytes = plan.warp?.let { it.grid.storageBytes + WarpAtlasCache.atlasBytes(it.grid) } ?: 0L
        val lut =
            plan.luts.fold(0L) { total, instance ->
                if (!isCurrent()) throw CancellationException()
                val table =
                    try {
                        resolveLut?.invoke(instance.versionId, instance.hash)
                            ?: throw IllegalStateException("LUT resolver unavailable")
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (e: Exception) {
                        throw RenderLimit("ASSET_MISSING_OR_INVALID", e.message ?: "LUT unavailable", e)
                    }
                total + table.size.toLong() * table.size * table.size * 8
            }
        return working + aux + small + lut + warpBytes + config.sourceCacheBytes
    }

    private fun denylisted(capabilities: GpuCapabilities): Boolean =
        config.deviceDenylist.any { capabilities.vendor.contains(it, true) || capabilities.renderer.contains(it, true) }

    private fun renderOnGpu(
        request: RenderRequest,
        plan: RenderPlan,
        source: Bitmap,
        sourceKey: SourceKey,
        isCurrent: () -> Boolean,
    ): Bitmap {
        val gpu =
            synchronized(lock) { thread }
                ?: throw GpuFailure(GpuFailure.Code.EGL_INIT, "GPU thread is unavailable")
        return gpu.submit { context ->
            failNextGpuForTest?.let { injected ->
                failNextGpuForTest = null
                throw injected
            }
            val current = sessionFor(context)
            try {
                executeStageChain(current, request, plan, source, sourceKey, isCurrent)
            } catch (failure: GpuFailure) {
                if (failure.code == GpuFailure.Code.CONTEXT_LOST) discardSession()
                throw failure
            }
        }
    }

    private fun sessionFor(context: GpuContext): GpuSession =
        synchronized(lock) {
            val existing = session
            if (existing != null && existing.context === context && existing.generation == context.generation) {
                existing
            } else {
                val pool = TexturePool(config.gpuBudgetBytes)
                GpuSession(context, pool, ProgramCache.assets(shaderAssets), StageCache(pool, config.stageCacheBytes))
                    .also { if (thread?.isCurrentThread() == true) session = it }
            }
        }

    internal fun stageCacheForTest(): StageCache? = synchronized(lock) { session?.stages }

    internal fun drainPoolsForTest(): Long {
        val active = synchronized(lock) {
            val gpu = thread ?: return 0L
            val current = session ?: return 0L
            gpu to current
        }
        return active.first.submit { context ->
            val current = active.second
            if (current.generation != context.generation) return@submit 0L
            current.stages.clear()
            current.pool.trimTo(0)
            current.pool.bytes
        }
    }

    private fun executeStageChain(
        session: GpuSession,
        request: RenderRequest,
        plan: RenderPlan,
        source: Bitmap,
        sourceKey: SourceKey,
        isCurrent: () -> Boolean,
    ): Bitmap {
        val geometry = plan.geometry
        if (measureStageChainForTest) {
            session.stages.clear()
            NativeGpu.finish()
        }
        val measureStart = System.nanoTime()
        val lutTables = resolveLutTables(plan.luts, isCurrent)
        val tone = plan.tone.toNative()
        val cache = session.stages
        val floatSmall = capabilities?.supportsColorBufferFloat == true


        val current = { isCurrent() && !Thread.currentThread().isInterrupted }
        var executionLease = 0L

        try {
            val portrait = plan.portrait
            val faces = portrait?.faces.orEmpty()
            val identities = faces.map { face ->
                skinMasks.identityKey(sourceKey.sourceRevision, source.width, source.height, face.faceId,
                    face.mesh, requireNotNull(portrait).data.segmentation)
            }
            fun masks(stage: SkinMaskStage) = faces.mapIndexed { index, face ->
                stage.nativeInput(identities[index], source, face.mesh, requireNotNull(portrait).data.segmentation,
                    request.resources.maxWorkingBytes, isCurrent)
            }.toTypedArray()
            val faceAmounts = faces.flatMap { face ->
                val p = face.parameters
                listOf(p.smooth, p.texture, p.whiten, p.rosy, p.temperature, p.unify, p.matte, p.clarity,
                    p.faceAmount, p.neckAmount, p.heal, p.healTone, p.forehead, p.glabella, p.nasolabial,
                    p.eyeWrinkle, p.darkCircle, p.teeth, p.sclera, p.eyeClarity)
            }.toDoubleArray()
            val warp = plan.warp
            val grids = warp?.let {
                val base = com.photobridge.core.model.GeometrySpace.BASE
                val edit = com.photobridge.core.model.GeometrySpace.EDIT
                if (it.from.space != base || it.to != it.from.copy(space = edit)) {
                    throw GpuFailure(GpuFailure.Code.UNSUPPORTED, "Warp plan does not map BASE to EDIT")
                }
                WarpAtlasCache.gridsOf(it.grid).also { regions ->
                    if (regions.isEmpty() || regions.size > com.photobridge.core.model.OrderedWarpField.MAX_PEOPLE ||
                        regions.any { grid -> grid.from != it.from || grid.to != it.to }) {
                        throw GpuFailure(GpuFailure.Code.UNSUPPORTED, "Invalid warp grid frames or people count")
                    }
                }
            }.orEmpty()
            val warpMetadata = grids.flatMap { grid ->
                listOf(grid.left, grid.top, grid.width, grid.height, grid.columns.toDouble(), grid.rows.toDouble())
            }.toDoubleArray()
            val view = plan.viewport
            val result = NativeGpu.runProductionSteps(
                current, cache.nativeHandle(),
                session.programs.nativeHandle(), tone, ToneParameters.NativeLayout.SHARPEN, floatSmall,
                NativeColor.ALGORITHM_VERSION, StageGraph.USM_VERSION,
                source, sourceKey.sourceRevision, sourceKey.decoderId, geometry.decodeWidth, geometry.decodeHeight,
                intArrayOf(geometry.sourceWidth, geometry.sourceHeight, geometry.width, geometry.height,
                    view.turns, if (view.flipH) 1 else 0, if (view.flipV) 1 else 0),
                doubleArrayOf(view.left, view.top, view.right, view.bottom), view.aspect != null,
                plan.luts.flatMap { listOf(it.versionId, it.hash) }.toTypedArray(),
                plan.luts.map { it.amount }.toDoubleArray(), lutTables.map { it.size }.toIntArray(),
                warp?.let { arrayOf(it.grid.contentHash, it.pipelineProfile) } ?: emptyArray(),
                warp?.let { intArrayOf(it.from.width, it.from.height, it.to.width, it.to.height) } ?: intArrayOf(),
                warpMetadata,
                NativeGpu.RenderAssetSource { index ->
                    if (index < 0) warpAtlasCache.obtain(requireNotNull(warp).grid, isCurrent).toLong()
                    else lutCache.obtain(plan.luts[index].hash, lutTables[index]).toLong()
                },
                faces.flatMapIndexed { index, face -> listOf(identities[index], face.faceId) }.toTypedArray(),
                faces.map { it.mesh.copyCoordinates() }.toTypedArray(), faceAmounts,
                masks(skinMasks), masks(blemishMasks), portrait?.autoHealVersion ?: 0, portrait?.wrinkleVersion ?: 0,
            )
            val final = session.pool.adoptNative(result, "render_output")
            executionLease = final.resourceId
            if (measureStageChainForTest) {
                NativeGpu.finish()
                lastStageChainNanos = System.nanoTime() - measureStart
            }
            return Readback.toImmutableBitmap(session, final, current)
        } finally {
            if (executionLease != 0L) NativeGpu.releaseTexture(session.pool.nativeHandle(), executionLease)
        }
    }

    private fun resolveLutTables(        luts: List<LutInstance>,
        isCurrent: () -> Boolean,
    ): List<CubeLut> =
        luts.map { instance ->
            if (!isCurrent()) throw CancellationException()
            try {
                resolveLut?.invoke(instance.versionId, instance.hash)
                    ?: throw IllegalStateException("LUT resolver unavailable")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                throw RenderLimit("ASSET_MISSING_OR_INVALID", e.message ?: "LUT unavailable", e)
            }
        }

    private fun sourceBitmap(
        request: RenderRequest,
        key: SourceKey,
        isCurrent: () -> Boolean,
    ): Bitmap {
        sourceCache.get(key)?.let { return it }
        val bitmap =
            if (key.decoderId == ImageDecoderSource.ID) {
                val decoded = ImageDecoderSource.decode(request.source, { _, _ -> key.width to key.height }, isCurrent)
                if (decoded.config == Bitmap.Config.ARGB_8888) {
                    decoded
                } else {
                    checkNotNull(decoded.copy(Bitmap.Config.ARGB_8888, false)).also { decoded.recycle() }
                }
            } else {
                val developed = NativeRawSource.decode(rawSource, request, key.width, key.height, isCurrent)
                if (developed.config == Bitmap.Config.ARGB_8888 && !developed.isMutable) {
                    developed
                } else {
                    checkNotNull(developed.copy(Bitmap.Config.ARGB_8888, false)).also { developed.recycle() }
                }
            }
        sourceCache.put(key, bitmap)
        return bitmap
    }

    private fun frameOf(
        request: RenderRequest,
        plan: RenderPlan,
        bitmap: Bitmap,
    ): BitmapFrame {
        val geometry =
            FrameGeometryBuilder.build(
                request = request,
                geometry = plan.geometry,
                width = bitmap.width,
                height = bitmap.height,
                viewport = plan.viewport,
                grid = plan.warp?.grid,
                sourceGeometry = if (NativeRawSource.isRaster(request.source)) SourceGeometry::exif else SourceGeometry::rawNone,
            )
        return BitmapFrame(
            bitmap,
            request.sourceRevision,
            request.recipe.hash,
            request.maxSide,
            request.purpose != RenderPurpose.FIXED_OUTPUT && request.maxSide > 0,
            plan.geometry.sourceWidth,
            plan.geometry.sourceHeight,
            request.includePresentation,
            geometry,
        )
    }

    private fun handleGpuFailure(
        request: RenderRequest,
        failure: GpuFailure,
        isCurrent: () -> Boolean,
    ): BitmapFrame {
        val route =
            when (failure.code) {
                GpuFailure.Code.CONTEXT_LOST -> {
                    discardSession()
                    sourceCache.clear()
                    GpuRoute.FALLBACK_CONTEXT_LOST
                }
                GpuFailure.Code.EGL_INIT -> {
                    synchronized(lock) {
                        thread?.close()
                        thread = null
                        session = null
                        capabilities = null
                    }
                    GpuRoute.FALLBACK_CONTEXT_LOST
                }
                GpuFailure.Code.RESOURCE_BUDGET -> GpuRoute.FALLBACK_BUDGET
                GpuFailure.Code.UNSUPPORTED -> GpuRoute.FALLBACK_UNSUPPORTED
                GpuFailure.Code.SHADER_COMPILE, GpuFailure.Code.GL_ERROR, GpuFailure.Code.FBO_INCOMPLETE -> {
                    synchronized(lock) {
                        consecutiveErrors += 1
                        if (consecutiveErrors >= config.failureCircuitBreaker) breakerOpen = true
                    }
                    GpuRoute.FALLBACK_ERROR
                }
            }
        if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
        return fallback(request, route, isCurrent, failure)
    }

    private fun discardSession() {
        synchronized(lock) {
            session = null
            capabilities = null
        }
    }

    private fun ensureGpu(): GpuCapabilities? {
        val gpu =
            synchronized(lock) {
                thread ?: GpuThread.open().also { thread = it }
            }
        capabilities?.let { return it }
        val probed = gpu.submit { GpuCapabilityProbe.probe() }
        capabilities = probed
        if (probed == null) {
            synchronized(lock) {
                gpu.close()
                thread = null
            }
        }
        return probed
    }

    private fun fallback(
        request: RenderRequest,
        route: GpuRoute,
        isCurrent: () -> Boolean,
        failure: GpuFailure? = null,
    ): BitmapFrame {
        if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
        lastRoute = route
        val backend = cpuFallback ?: throw RenderLimit(
            "GPU_RENDER_UNAVAILABLE", failure?.message ?: "GPU render unavailable ($route)", failure,
        )
        return backend.render(request, isCurrent)
    }
}
