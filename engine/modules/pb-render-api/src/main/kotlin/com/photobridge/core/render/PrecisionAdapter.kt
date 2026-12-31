package com.photobridge.core.render

import com.photobridge.core.model.OutputFormat
import com.photobridge.core.model.precision.CoordinateSpace
import com.photobridge.core.model.precision.EncoderCapability
import com.photobridge.core.model.precision.ImageDescriptorV2
import com.photobridge.core.model.precision.Locality
import com.photobridge.core.model.precision.PrecisionCompiler
import com.photobridge.core.model.precision.PrecisionError
import com.photobridge.core.model.precision.PrecisionProfile
import com.photobridge.core.model.precision.PrecisionRejection
import com.photobridge.core.model.precision.StageCapability

object LegacySrgb8Adapter {
    fun descriptor(frame: BitmapFrame): ImageDescriptorV2 =
        ImageDescriptorV2(
            width = frame.bitmap.width,
            height = frame.bitmap.height,
            precision = PrecisionProfile.STANDARD_SRGB8,
            coordinates = CoordinateSpace.FINAL_VIEWPORT,
            contentRevision = "${frame.sourceRevision}@${frame.recipeHash}",
        )

    fun toLegacy(descriptor: ImageDescriptorV2): ImageDescriptor {
        if (descriptor.precision != PrecisionProfile.STANDARD_SRGB8) {
            throw PrecisionError(PrecisionError.PRECISION_UNSUPPORTED, "legacy sRGB8 pipeline cannot carry ${descriptor.precision.id}")
        }
        return ImageDescriptor(
            width = descriptor.width,
            height = descriptor.height,
            colorSpace = "sRGB",
            precision = "RGBA8",
            alpha = "PRESERVED",
            coordinates = descriptor.coordinates,
        )
    }
}

object CurrentPipelineCapabilities {
    const val STAGE = "legacy-srgb8"

    val stages: List<StageCapability> =
        listOf(
            StageCapability(
                STAGE,
                setOf(PrecisionProfile.STANDARD_SRGB8.id),
                setOf(PrecisionProfile.STANDARD_SRGB8.id),
                Locality.POINTWISE,
                0,
                512L * 1024 * 1024,
            ),
        )
    val encoders: List<EncoderCapability> =
        listOf(
            EncoderCapability(OutputFormat.JPEG, setOf(PrecisionProfile.STANDARD_SRGB8.id), "jpeg-srgb8"),
            EncoderCapability(OutputFormat.PNG, setOf(PrecisionProfile.STANDARD_SRGB8.id), "png-rgba8"),
        )

    fun rejectionFor(
        descriptor: ImageDescriptorV2,
        output: OutputFormat,
    ): PrecisionRejection? = PrecisionCompiler.check(descriptor, stages, encoders, output)
}
