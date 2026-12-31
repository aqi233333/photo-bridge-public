package com.photobridge.core.model

import com.photobridge.core.model.precision.PrecisionProfile


data class EncodingCapability(
    val format: OutputFormat,
    val profileId: String,
    val colorSpaces: Set<String>,
    val bitDepth: Int,
    val alpha: Boolean,
    val metadataPolicies: Set<MetadataPolicy>,
    val icc: Boolean,
    val fixedIccChunk: Boolean,
    val subsamplingControl: Boolean,
    val progressiveControl: Boolean,
) {
    init {
        require(profileId.isNotBlank() && colorSpaces.isNotEmpty() && bitDepth > 0 && metadataPolicies.isNotEmpty())
    }
}

enum class JpegSubsampling { UNSPECIFIED, YUV_444, YUV_422, YUV_420 }

data class JpegOptions(
    val quality: Int = 92,
    val subsampling: JpegSubsampling = JpegSubsampling.UNSPECIFIED,
    val progressive: Boolean = false,
    val bitDepth: Int = 8,
    val icc: Boolean = false,
)

object JpegCapability {
    const val PROFILE = "android-bitmap-jpeg-srgb-androidx141-v2"

    val CAPABILITY =
        EncodingCapability(
            format = OutputFormat.JPEG,
            profileId = PROFILE,
            colorSpaces = setOf(PrecisionProfile.STANDARD_SRGB8.id),
            bitDepth = 8,
            alpha = false,
            metadataPolicies = setOf(MetadataPolicy.NONE, MetadataPolicy.CAMERA_ONLY),
            icc = false,
            fixedIccChunk = true,
            subsamplingControl = false,
            progressiveControl = false,
        )

    const val QUALITY_UNSUPPORTED = "JPEG_QUALITY_UNSUPPORTED"
    const val SUBSAMPLING_UNSUPPORTED = "JPEG_SUBSAMPLING_UNSUPPORTED"
    const val PROGRESSIVE_UNSUPPORTED = "JPEG_PROGRESSIVE_UNSUPPORTED"
    const val BITDEPTH_UNSUPPORTED = "JPEG_BITDEPTH_UNSUPPORTED"
    const val ICC_UNSUPPORTED = "JPEG_ICC_UNSUPPORTED"
    const val COLOR_SPACE_UNSUPPORTED = "JPEG_COLOR_SPACE_UNSUPPORTED"

    fun plan(
        options: JpegOptions,
        precision: PrecisionProfile,
    ): String? =
        when {
            options.quality !in 1..100 -> QUALITY_UNSUPPORTED
            options.subsampling != JpegSubsampling.UNSPECIFIED -> SUBSAMPLING_UNSUPPORTED
            options.progressive -> PROGRESSIVE_UNSUPPORTED
            options.bitDepth != CAPABILITY.bitDepth -> BITDEPTH_UNSUPPORTED
            options.icc -> ICC_UNSUPPORTED
            precision.id !in CAPABILITY.colorSpaces -> COLOR_SPACE_UNSUPPORTED
            else -> null
        }
}
