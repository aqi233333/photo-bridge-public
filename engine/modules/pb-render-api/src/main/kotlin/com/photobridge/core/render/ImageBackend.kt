package com.photobridge.core.render

import android.graphics.Bitmap
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.precision.PrecisionCompiler
import com.photobridge.core.model.precision.PrecisionRejection
import java.io.File

class BitmapFrame(
    val bitmap: Bitmap,
    val sourceRevision: String,
    val recipeHash: String,
    val maxSide: Int,
    val approximate: Boolean,
    val baseWidth: Int = bitmap.width,
    val baseHeight: Int = bitmap.height,
    val presentationApplied: Boolean = true,
    val geometry: com.photobridge.core.model.FrameGeometry? = null,
) {
    init {
        require(!bitmap.isMutable && !bitmap.isRecycled)
        require(
            geometry == null ||
                geometry.output.width == bitmap.width &&
                geometry.output.height == bitmap.height &&
                geometry.identity.sourceRevision == sourceRevision,
        )
    }

    val descriptor get() = ImageDescriptor(bitmap.width, bitmap.height, presentationApplied = presentationApplied)
}

class RenderLimit(
    val code: String,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

interface ImageBackend {
    val profileId: String

    fun precisionPlan(request: RenderRequest): PrecisionRejection? =
        PrecisionCompiler.checkStages(request.precision.id, CurrentPipelineCapabilities.stages)

    fun render(
        request: RenderRequest,
        isCurrent: () -> Boolean = { true },
    ): BitmapFrame {
        if (request.resources !=
            RenderResourceLimit()
        ) {
            throw RenderLimit("RESOURCE_LIMIT_UNSUPPORTED", "Legacy backend cannot honor request-specific resource limits")
        }
        if (!request.includePresentation) throw RenderLimit("RENDER_STAGE_UNSUPPORTED", "Legacy backend cannot suppress presentation")
        return render(request.source, request.sourceRevision, request.recipe, request.maxSide, isCurrent)
    }

    fun render(
        source: File,
        sourceRevision: String,
        recipe: RecipeDocument,
        maxSide: Int,
        isCurrent: () -> Boolean = { true },
    ): BitmapFrame
}
