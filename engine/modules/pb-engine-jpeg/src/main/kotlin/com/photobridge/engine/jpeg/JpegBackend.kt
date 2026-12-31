package com.photobridge.engine.jpeg

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.Build
import com.photobridge.core.model.AffineGeometry
import com.photobridge.core.model.CubeLut
import com.photobridge.core.model.DisplacementGrid
import com.photobridge.core.model.FrameGeometry
import com.photobridge.core.model.GeometryFrame
import com.photobridge.core.model.GeometryIdentity
import com.photobridge.core.model.GeometrySpace
import com.photobridge.core.model.LutCodec
import com.photobridge.core.model.LutInstance
import com.photobridge.core.model.OrderedWarpField
import com.photobridge.core.model.PipelineLimits
import com.photobridge.core.model.PortraitCodec
import com.photobridge.core.model.PortraitShapeCodec
import com.photobridge.core.model.RasterWarpField
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.RecipeValidator
import com.photobridge.core.model.ToneCodec
import com.photobridge.core.model.ToneParameters
import com.photobridge.core.model.ViewportCodec
import com.photobridge.core.model.ViewportSpec
import com.photobridge.core.model.precision.CoordinateSpace
import com.photobridge.core.plan.FrameGeometryBuilder
import com.photobridge.core.plan.RenderBudget
import com.photobridge.core.plan.ViewportGeometry
import com.photobridge.core.plan.ViewportPlanner
import com.photobridge.core.render.BitmapFrame
import com.photobridge.core.render.EffectProcessor
import com.photobridge.core.render.EffectStage
import com.photobridge.core.render.ImageBackend
import com.photobridge.core.render.ImageDescriptor
import com.photobridge.core.render.ImageWorkAdmission
import com.photobridge.core.render.PreparedBaseEffect
import com.photobridge.core.render.PreparedEffect
import com.photobridge.core.render.PreparedGeometryEffect
import com.photobridge.core.render.RenderLimit
import com.photobridge.core.render.RenderPurpose
import com.photobridge.core.render.RenderRequest
import com.photobridge.core.render.RenderResourceLimit
import com.photobridge.engine.color.CpuRenderAdapters
import com.photobridge.engine.color.NativeColor
import com.photobridge.engine.color.NativeColorFailure
import java.io.File
import java.util.concurrent.CancellationException

open class JpegBackend(
    private val budgetBytes: Long = minOf(256L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 2),
    private val resolveLut: ((String, String) -> CubeLut)? = null,
    private val processors: List<EffectProcessor> = emptyList(),
) : ImageBackend {
    init {
        require(processors.map { it.id }.distinct().size == processors.size)
    }

    override val profileId =
        "image-decoder-srgb8-v1;${NativeColor.ALGORITHM_VERSION};style-cube-trilinear-v1;viewport-quarterturn-v1;" +
            "android-${Build.VERSION.SDK_INT}"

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
    ): BitmapFrame = ImageWorkAdmission.run(isCurrent) { renderAdmitted(request, isCurrent) }

    private class PreparedStages(
        val effects: List<PreparedEffect>,
        val baseEffects: List<PreparedBaseEffect>,
        val warp: PreparedGeometryEffect?,
        val luts: List<LutInstance>,
        val viewport: ViewportSpec,
        val parameters: ToneParameters,
    )

    private class WorkingBitmap(
        var bitmap: Bitmap,
    )

    private fun renderAdmitted(
        request: RenderRequest,
        isCurrent: () -> Boolean,
    ): BitmapFrame {
        precisionPlan(request)?.let { throw RenderLimit(it.code, "${it.stage ?: "plan"}: ${it.message}") }
        RecipeValidator.firstIssue(request.recipe)?.let { throw RenderLimit(it.code, it.message) }
        val maxSide = request.maxSide
        if (maxSide != 0 &&
            maxSide !in 1..PipelineLimits.MAX_DIMENSION
        ) {
            throw RenderLimit("OUTPUT_SPEC_INVALID", "maxSide $maxSide is outside 1..32768")
        }
        if (!isCurrent()) throw CancellationException()
        val stages = prepareEffects(request, isCurrent)
        val effectBudget = minOf(budgetBytes, request.resources.maxWorkingBytes)
        val effectBytes =
            stages.effects.fold(0L) { used, effect ->
                if (effect.workingBytes >
                    effectBudget - used
                ) {
                    throw RenderLimit("MEMORY_BUDGET_EXCEEDED", "Combined effects exceed request budget")
                }
                used + effect.workingBytes
            }
        if (effectBytes > effectBudget) throw RenderLimit("MEMORY_BUDGET_EXCEEDED", "Effect resources exceed request budget")
        var geometry: ViewportGeometry? = null
        var working: WorkingBitmap? = null
        try {
            val tables = resolveTables(stages.luts, isCurrent)
            val tableBytes = tables.map { it.size.toLong() * it.size * it.size * 3 * 4 }
            val lutMemory = tableBytes.sum() + 2 * (tableBytes.maxOrNull() ?: 0L)
            val decoded =
                decodeSource(request.source, request.recipe, { width, height ->
                    if (!isCurrent()) throw CancellationException()
                    stages.baseEffects.forEach { it.validateBase(width, height) }
                    stages.warp?.let {
                        if (it.grid.from.width != width || it.grid.from.height != height) {
                            throw RenderLimit(
                                "WARP_GEOMETRY_MISMATCH",
                                "Warp Base dimensions changed",
                            )
                        }
                        it.validateBase(width, height)
                    }
                    val plan = ViewportPlanner.plan(stages.viewport, width, height, maxSide, request.purpose)
                    geometry = plan
                    RenderBudget.plan(
                        request = request,
                        geometry = plan,
                        baseScratchBytes = stages.baseEffects.maxOfOrNull { it.plannedBytes(plan.decodeWidth, plan.decodeHeight) } ?: 0L,
                        warpPlannedBytes = stages.warp?.plannedBytes(plan.decodeWidth, plan.decodeHeight),
                        lutBytes = lutMemory,
                        effectBytes = effectBytes,
                        effectBudget = effectBudget,
                        scratchBytesPerPixel = stages.parameters.scratchBytesPerPixel(),
                    )
                    plan.decodeWidth to plan.decodeHeight
                }, isCurrent, request.resources)
            working = WorkingBitmap(decoded)
            if (decoded.config != Bitmap.Config.ARGB_8888) {
                val converted = checkNotNull(decoded.copy(Bitmap.Config.ARGB_8888, true))
                decoded.recycle()
                working.bitmap = converted
            }
            if (!isCurrent()) throw CancellationException()
            val plan = checkNotNull(geometry)
            working.bitmap = NativeColor.runPipeline(
                working.bitmap, stages.parameters, stages.warp != null, tables,
                stages.luts.map { it.amount }.toDoubleArray(), plan.sourceWidth, plan.sourceHeight,
                plan.width, plan.height, stages.viewport, pixelAdapters(stages, tables, isCurrent),
            )
            if (!isCurrent()) throw CancellationException()
            val metadata =
                frameGeometry(request, plan, working.bitmap.width, working.bitmap.height, stages.viewport, stages.warp?.grid)
            val snapshot = checkNotNull(working.bitmap.copy(Bitmap.Config.ARGB_8888, false))
            return BitmapFrame(
                snapshot,
                request.sourceRevision,
                request.recipe.hash,
                maxSide,
                request.purpose != RenderPurpose.FIXED_OUTPUT && maxSide > 0,
                plan.sourceWidth,
                plan.sourceHeight,
                request.includePresentation,
                metadata,
            )
        } catch (e: NativeColorFailure) {
            throw RenderLimit(e.code, e.message ?: "Native processing failed", e)
        } catch (e: OutOfMemoryError) {
            throw RenderLimit("MEMORY_BUDGET_EXCEEDED", "Unable to reserve the requested image buffers", e)
        } catch (e: LinkageError) {
            throw RenderLimit("NATIVE_BACKEND_UNAVAILABLE", "Native processing is unavailable on this device", e)
        } finally {
            working?.bitmap?.let { if (!it.isRecycled) it.recycle() }
        }
    }

    private fun prepareEffects(
        request: RenderRequest,
        isCurrent: () -> Boolean,
    ): PreparedStages {
        val recipe = request.recipe
        var effectRecipe = recipe
        val effects = mutableListOf<PreparedEffect>()
        try {
            effectRecipe = effectDocument(recipe)
            for (processor in processors) {
                if (!isCurrent()) throw CancellationException()
                val result =
                    processor.compile(
                        effectRecipe,
                        request.copy(
                            resources = request.resources.copy(maxWorkingBytes = minOf(budgetBytes, request.resources.maxWorkingBytes)),
                        ),
                        isCurrent,
                    )
                effectRecipe = result.remaining
                result.prepared?.let {
                    require(it.workingBytes >= 0)
                    if (it.stage in setOf(EffectStage.BASE_PORTRAIT, EffectStage.PORTRAIT_GEOMETRY) ||
                        request.includePresentation
                    ) {
                        effects += it
                    }
                }
            }
        } catch (
            e: RenderLimit,
        ) {
            throw e
        } catch (
            e: CancellationException,
        ) {
            throw e
        } catch (
            e: NativeColorFailure,
        ) {
            throw RenderLimit(e.code, e.message ?: "Native effect preparation failed", e)
        } catch (
            e: OutOfMemoryError,
        ) {
            throw RenderLimit("MEMORY_BUDGET_EXCEEDED", "Effect preparation allocation failed", e)
        } catch (
            e: LinkageError,
        ) {
            throw RenderLimit("EFFECT_PLATFORM_UNSUPPORTED", "Effect platform APIs unavailable", e)
        } catch (
            e: IllegalArgumentException,
        ) {
            throw RenderLimit("RECIPE_UNSUPPORTED", e.message ?: "Effect compilation rejected the recipe", e)
        } catch (
            e: IllegalStateException,
        ) {
            throw RenderLimit("RECIPE_UNSUPPORTED", e.message ?: "Effect compilation failed", e)
        }
        if (effects.count { it.stage == EffectStage.BASE_PORTRAIT } > 1) {
            throw RenderLimit("RECIPE_UNSUPPORTED", "At most one base portrait contribution is supported")
        }
        check(effects.all { (it.stage == EffectStage.BASE_PORTRAIT) == (it is PreparedBaseEffect) })
        val baseEffects = effects.filterIsInstance<PreparedBaseEffect>()
        if (effects.any { (it.stage == EffectStage.PORTRAIT_GEOMETRY) != (it is PreparedGeometryEffect) } ||
            effects.count { it is PreparedGeometryEffect } > 1
        ) {
            throw RenderLimit("RECIPE_UNSUPPORTED", "Exactly one certified geometry contribution is supported")
        }
        val warp = effects.filterIsInstance<PreparedGeometryEffect>().singleOrNull()
        warp?.let {
            if (it.grid !is DisplacementGrid &&
                it.grid !is OrderedWarpField
            ) {
                throw RenderLimit("RECIPE_UNSUPPORTED", "Uncertified raster geometry")
            }
            val expectedProfile =
                if (it.grid is OrderedWarpField) PreparedGeometryEffect.ORDERED_PROFILE else PreparedGeometryEffect.PROFILE
            val legacyCombination =
                it.grid is OrderedWarpField &&
                    it.pipelineProfile == PreparedGeometryEffect.LEGACY_SKIN_ORDERED_PROFILE &&
                    baseEffects.size == 1 &&
                    PortraitCodec.enabled(recipe) &&
                    PortraitShapeCodec.read(recipe)?.legacySkin == true
            if ((it.pipelineProfile != expectedProfile && !legacyCombination) ||
                it.grid.from.space != GeometrySpace.BASE ||
                it.grid.to != it.grid.from.copy(space = GeometrySpace.EDIT) ||
                it.grid.identity.sourceRevision != request.sourceRevision ||
                it.workingBytes < it.grid.storageBytes
            ) {
                throw RenderLimit("RECIPE_UNSUPPORTED", "Unverified geometry profile/source")
            }
        }
        val luts: List<LutInstance>
        val viewport: ViewportSpec
        val parameters =
            try {
                luts = LutCodec.instances(recipe).filter { it.enabled }
                viewport = ViewportCodec.read(recipe)
                ToneCodec.compile(ViewportCodec.withoutViewport(LutCodec.toneDocument(effectRecipe)))
            } catch (
                e: IllegalArgumentException,
            ) {
                throw RenderLimit("RECIPE_UNSUPPORTED", e.message ?: "Unsupported recipe", e)
            } catch (
                e: IllegalStateException,
            ) {
                throw RenderLimit("RECIPE_UNSUPPORTED", e.message ?: "Unsupported recipe", e)
            }
        return PreparedStages(effects, baseEffects, warp, luts, viewport, parameters)
    }

    private fun resolveTables(
        luts: List<LutInstance>,
        isCurrent: () -> Boolean,
    ): List<CubeLut> =
        luts.map { lut ->
            if (!isCurrent()) throw CancellationException()
            try {
                resolveLut?.invoke(lut.versionId, lut.hash) ?: throw IllegalStateException("LUT resolver unavailable")
            } catch (e: CancellationException) {
                throw e
            } catch (
                e: Exception,
            ) {
                throw RenderLimit("ASSET_MISSING_OR_INVALID", e.message ?: "LUT unavailable")
            }
        }

    private fun pixelAdapters(
        stages: PreparedStages,
        tables: List<CubeLut>,
        isCurrent: () -> Boolean,
    ): CpuRenderAdapters = object : CpuRenderAdapters {
        override fun current() = isCurrent()

        override fun applyBase(bitmap: Bitmap) {
            val descriptor = ImageDescriptor(bitmap.width, bitmap.height, coordinates = CoordinateSpace.SOURCE_NORMALIZED)
            stages.baseEffects.forEach { it.apply(bitmap, descriptor, isCurrent) }
        }

        override fun warp(bitmap: Bitmap): Bitmap {
            val moved = checkNotNull(stages.warp).warp(bitmap, isCurrent)
            if (moved === bitmap || !moved.isMutable || moved.config != Bitmap.Config.ARGB_8888 ||
                moved.colorSpace != bitmap.colorSpace || moved.width != bitmap.width || moved.height != bitmap.height
            ) {
                if (moved !== bitmap) moved.recycle()
                throw RenderLimit("WARP_GEOMETRY_MISMATCH", "Warp violated bitmap ownership or dimensions")
            }
            return moved
        }

        override fun lut(index: Int) = tables[index].copySamples()
    }

    private fun frameGeometry(
        request: RenderRequest,
        plan: ViewportGeometry,
        width: Int,
        height: Int,
        viewport: ViewportSpec,
        grid: RasterWarpField?,
    ): FrameGeometry? = FrameGeometryBuilder.build(request, plan, width, height, viewport, grid, ::sourceGeometry)

    protected open fun sourceGeometry(
        source: File,
        base: GeometryFrame,
        identity: GeometryIdentity,
    ): AffineGeometry? {
        val orientation =
            try {
                androidx.exifinterface.media
                    .ExifInterface(
                        source,
                    ).getAttributeInt(androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION, 1)
                    .let {
                        if (it ==
                            0
                        ) {
                            1
                        } else {
                            it
                        }
                    }
            } catch (_: java.io.IOException) {
                return null
            }
        if (orientation !in 1..8) return null
        val w = if (orientation >= 5) base.height else base.width
        val h = if (orientation >= 5) base.width else base.height
        val terms =
            when (orientation) {
                1 -> doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
                2 -> doubleArrayOf(-1.0, 0.0, 0.0, 1.0, w.toDouble(), 0.0)
                3 -> doubleArrayOf(-1.0, 0.0, 0.0, -1.0, w.toDouble(), h.toDouble())
                4 -> doubleArrayOf(1.0, 0.0, 0.0, -1.0, 0.0, h.toDouble())
                5 -> doubleArrayOf(0.0, 1.0, 1.0, 0.0, 0.0, 0.0)
                6 -> doubleArrayOf(0.0, -1.0, 1.0, 0.0, h.toDouble(), 0.0)
                7 -> doubleArrayOf(0.0, -1.0, -1.0, 0.0, h.toDouble(), w.toDouble())
                else -> doubleArrayOf(0.0, 1.0, -1.0, 0.0, 0.0, w.toDouble())
            }
        return AffineGeometry(
            GeometryFrame(GeometrySpace.FILE, w, h),
            base,
            identity,
            terms[0],
            terms[1],
            terms[2],
            terms[3],
            terms[4],
            terms[5],
        )
    }

    protected open fun effectDocument(recipe: RecipeDocument) = recipe

    protected open fun decodeSource(
        source: File,
        recipe: RecipeDocument,
        target: (Int, Int) -> Pair<Int, Int>,
        isCurrent: () -> Boolean,
        resources: RenderResourceLimit,
    ): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
            if (!isCurrent()) throw CancellationException()
            if (info.mimeType !in
                setOf(
                    "image/jpeg",
                    "image/png",
                )
            ) {
                throw RenderLimit("SOURCE_FORMAT_UNSUPPORTED", "Only JPEG/PNG decoding is integrated")
            }
            val (width, height) = target(info.size.width, info.size.height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            decoder.setTargetSize(width, height)
            decoder.setOnPartialImageListener { false }
        }
}
