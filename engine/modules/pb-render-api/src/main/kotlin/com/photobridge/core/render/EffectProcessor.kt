package com.photobridge.core.render

import android.graphics.Bitmap
import com.photobridge.core.model.RecipeDocument

enum class EffectStage { BASE_PORTRAIT, PORTRAIT_GEOMETRY }

interface EffectProcessor {
    val id: String

    fun compile(
        document: RecipeDocument,
        request: RenderRequest,
    ): EffectCompilation

    fun compile(
        document: RecipeDocument,
        request: RenderRequest,
        isCurrent: () -> Boolean,
    ): EffectCompilation {
        if (!isCurrent()) throw java.util.concurrent.CancellationException()
        return compile(document, request)
    }
}

data class EffectCompilation(
    val remaining: RecipeDocument,
    val prepared: PreparedEffect?,
    val consumed: Set<String> = emptySet(),
)

interface PreparedEffect {
    val stage: EffectStage

    val workingBytes: Long

    fun plannedBytes(
        width: Int,
        height: Int,
    ): Long = 0L

    fun apply(
        bitmap: Bitmap,
        descriptor: ImageDescriptor,
        isCurrent: () -> Boolean,
    )
}

interface PreparedBaseEffect : PreparedEffect {
    override val stage get() = EffectStage.BASE_PORTRAIT

    fun scratchBytes(
        width: Int,
        height: Int,
    ): Long

    override fun plannedBytes(
        width: Int,
        height: Int,
    ) = scratchBytes(width, height)

    fun validateBase(
        width: Int,
        height: Int,
    )
}

interface PreparedGeometryEffect : PreparedEffect {
    override val stage get() = EffectStage.PORTRAIT_GEOMETRY
    val grid: com.photobridge.core.model.RasterWarpField
    val pipelineProfile: String get() = if (grid is com.photobridge.core.model.OrderedWarpField) ORDERED_PROFILE else PROFILE

    fun scratchBytes(
        width: Int,
        height: Int,
    ): Long

    override fun plannedBytes(
        width: Int,
        height: Int,
    ) = scratchBytes(width, height)

    fun validateBase(
        width: Int,
        height: Int,
    )

    fun warp(
        bitmap: Bitmap,
        isCurrent: () -> Boolean,
    ): Bitmap

    override fun apply(
        bitmap: Bitmap,
        descriptor: ImageDescriptor,
        isCurrent: () -> Boolean,
    ) {
        error("Geometry requires warp")
    }

    companion object {
        const val PROFILE = "srgb8-tone-warp-base-local-style-output-finish-v1"
        const val ORDERED_PROFILE = "srgb8-tone-ordered-warp-base-local-style-output-finish-v2"
        const val LEGACY_SKIN_ORDERED_PROFILE = "srgb8-legacy-skin-before-tone-ordered-warp-base-local-style-output-finish-v3"
    }
}
