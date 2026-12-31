package com.photobridge.core.model.dcp

data class DcpProfile(
    val profileName: String,
    val cameraModel: String?,
    val copyright: String?,
    val colorMatrix1: FloatArray,
    val colorMatrix2: FloatArray?,
    val illuminant1: Int,
    val illuminant2: Int?,
    val forwardMatrix1: FloatArray?,
    val forwardMatrix2: FloatArray?,
    val hueSatMapDim: IntArray?,
    val hueSatMap1: FloatArray?,
    val hueSatMap2: FloatArray?,
    val lookTableDim: IntArray?,
    val lookTable: FloatArray?,
    val toneCurve: FloatArray?,
    val baselineExposure: Float?,
    val baselineOffset: Float?,
    val hueSatMapEncoding: Boolean = false,
    val lookTableEncoding: Boolean = false,
    val baselineExposureOffset: Float? = null,
    val defaultBlackRender: Int? = null,
    val groupName: String? = null,
    val dynamicRange: Int = 0,
) {
    val hasHueSatMap: Boolean
        get() = hueSatMapDim != null && hueSatMap1 != null

    val hasLookTable: Boolean
        get() = lookTableDim != null && lookTable != null

    val hasToneCurve: Boolean
        get() = toneCurve != null && toneCurve.isNotEmpty()

    val hasSecondIlluminant: Boolean
        get() {
            val usesForward = forwardMatrix1 != null || forwardMatrix2 != null
            val branch =
                if (usesForward) {
                    forwardMatrix1 != null && forwardMatrix2 != null
                } else {
                    colorMatrix2 != null && illuminant2 != null
                }
            val tables = hueSatMap1 == null || hueSatMap2 != null
            return branch && tables
        }

    val secondIlluminantIncomplete: Boolean
        get() = (colorMatrix2 == null) != (illuminant2 == null)
}

class DcpFormatException(
    message: String,
    val code: String = FORMAT_INVALID,
) : Exception(message) {
    companion object {
        const val FORMAT_INVALID = "DCP_FORMAT_INVALID"

        const val FOUR_CHANNEL_UNSUPPORTED = "DCP_FOUR_CHANNEL_UNSUPPORTED"

        const val HDR_UNSUPPORTED = "DCP_HDR_UNSUPPORTED"

        const val MATRIX_SHAPE_UNSUPPORTED = "DCP_MATRIX_SHAPE_UNSUPPORTED"
    }
}
