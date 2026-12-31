package com.photobridge.core.model

data class PngMetadataCapability(
    val profileId: String,
    val writesExif: Boolean,
    val exifContainer: String,
    val colorChunks: Set<String>,
    val alpha: String,
    val metadataPolicies: Set<MetadataPolicy>,
)

object PngMetadataTable {
    const val METADATA_UNSUPPORTED = "PNG_METADATA_UNSUPPORTED"

    const val PNG8_PROFILE = "android-bitmap-png-srgb8-alpha-no-metadata-v1"

    const val PNG16_PROFILE = "pb16-png-rgba16-encoder-v1"

    val PNG8 =
        PngMetadataCapability(
            profileId = PNG8_PROFILE,
            writesExif = false,
            exifContainer = "NONE",
            colorChunks = emptySet(),
            alpha = "STRAIGHT_RGBA8",
            metadataPolicies = setOf(MetadataPolicy.NONE),
        )

    val PNG16 =
        PngMetadataCapability(
            profileId = PNG16_PROFILE,
            writesExif = true,
            exifContainer = "TIFF",
            colorChunks = setOf("cHRM", "gAMA"),
            alpha = "STRAIGHT_RGBA16",
            metadataPolicies = setOf(MetadataPolicy.NONE, MetadataPolicy.CAMERA_ONLY),
        )

    fun plan(
        profileId: String,
        policy: MetadataPolicy,
    ): String? =
        when {
            policy == MetadataPolicy.NONE -> null
            profileId == PNG16_PROFILE && policy == MetadataPolicy.CAMERA_ONLY -> null
            else -> METADATA_UNSUPPORTED
        }
}
