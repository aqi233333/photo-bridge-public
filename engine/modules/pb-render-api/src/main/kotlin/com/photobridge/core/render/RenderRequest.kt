package com.photobridge.core.render

import com.photobridge.core.model.ExportSpec
import com.photobridge.core.model.OutputFormat
import com.photobridge.core.model.PipelineLimits
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.precision.CoordinateSpace
import com.photobridge.core.model.precision.PrecisionProfile
import java.io.File

enum class RenderPurpose { PREVIEW, FIXED_OUTPUT, LEGACY }

data class RenderResourceLimit(
    val maxWorkingBytes: Long = Long.MAX_VALUE,
    val maxPixels: Long = PipelineLimits.MAX_PIXELS,
) {
    init {
        require(maxWorkingBytes > 0 && maxPixels > 0)
    }
}

data class RenderRequest(
    val source: File,
    val sourceRevision: String,
    val recipe: RecipeDocument,
    val maxSide: Int,
    val purpose: RenderPurpose,
    val resources: RenderResourceLimit = RenderResourceLimit(),
    val includePresentation: Boolean = true,
    val precision: PrecisionProfile = PrecisionProfile.STANDARD_SRGB8,
) {
    init {
        require(sourceRevision.isNotBlank() && (maxSide == 0 || maxSide in 1..PipelineLimits.MAX_DIMENSION))
    }
}

data class ImageDescriptor(
    val width: Int,
    val height: Int,
    val colorSpace: String = "sRGB",
    val precision: String = "RGBA8",
    val alpha: String = "PRESERVED",
    val coordinates: CoordinateSpace = CoordinateSpace.FINAL_VIEWPORT,
    val presentationApplied: Boolean = true,
    val baseGeometry: com.photobridge.core.model.RasterWarpField? = null,
)

interface OutputEncoder {
    val format: OutputFormat
    val profileId: String

    fun write(
        frame: BitmapFrame,
        source: File,
        spec: ExportSpec,
        target: File,
        isCurrent: () -> Boolean,
    ): String
}
