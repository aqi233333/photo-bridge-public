package com.photobridge.core.model.dcp

object DcpValidation {
    private fun normalized(value: String) = value.uppercase(java.util.Locale.ROOT).filter { it in 'A'..'Z' || it in '0'..'9' }

    fun sourceKey(
        make: String,
        model: String,
    ): String {
        val maker = normalized(make)
        return maker + ":" + normalized(model).removePrefix(maker)
    }

    fun validate(profile: DcpProfile) {
        require(profile.defaultBlackRender == null || profile.defaultBlackRender == 1)
        require(profile.dynamicRange == 0 && (profile.groupName?.length ?: 0) <= 1024)
        require(
            profile.profileName.isNotBlank() &&
                profile.profileName.length <= 512 &&
                !profile.cameraModel.isNullOrBlank() &&
                profile.cameraModel.length <= 512,
        )
        for (matrix in listOfNotNull(profile.colorMatrix1, profile.colorMatrix2, profile.forwardMatrix1, profile.forwardMatrix2)) {
            if (matrix.size != 9) {
                throw DcpFormatException(
                    "DCP matrix size=${matrix.size}, expected 9",
                    if (matrix.size == 12) DcpFormatException.FOUR_CHANNEL_UNSUPPORTED else DcpFormatException.MATRIX_SHAPE_UNSUPPORTED,
                )
            }
            require(matrix.all { it.isFinite() && kotlin.math.abs(it) < 100 })
            val det =
                matrix[0] * (matrix[4] * matrix[8] - matrix[5] * matrix[7]) - matrix[1] * (matrix[3] * matrix[8] - matrix[5] * matrix[6]) +
                    matrix[2] * (matrix[3] * matrix[7] - matrix[4] * matrix[6])
            require(kotlin.math.abs(det) > 1e-10) { "Singular DCP matrix" }
        }

        fun table(
            dim: IntArray?,
            data: FloatArray?,
        ) {
            if (dim == null) {
                require(data == null)
                return
            }
            require(dim.size == 3 && dim[0] in 2..360 && dim[1] in 2..256 && dim[2] in 1..256)
            val count = dim.fold(3L) { value, n -> value * n }
            require(count <= 1_000_000)
            require(data != null && data.size.toLong() == count && data.all { it.isFinite() })
            for (i in data.indices step 3) require(data[i] in -360f..360f && data[i + 1] in 0f..100f && data[i + 2] in 0f..100f)
        }
        table(profile.hueSatMapDim, profile.hueSatMap1)
        profile.hueSatMap2?.let { table(profile.hueSatMapDim, it) }
        table(profile.lookTableDim, profile.lookTable)
        profile.toneCurve?.let { curve ->
            require(curve.size in 4..8192 && curve.size % 2 == 0 && curve.all { it.isFinite() && it in 0f..1f })
            for (i in 2 until curve.size step 2) require(curve[i] > curve[i - 2])
        }
        for (value in listOfNotNull(profile.baselineExposure, profile.baselineExposureOffset, profile.baselineOffset)) {
            require(
                value.isFinite() && value in -16f..16f,
            )
        }
    }

    fun matches(
        profile: DcpProfile,
        make: String,
        model: String,
    ): Boolean {
        val camera =
            profile.cameraModel ?: return false
        return matchesModel(camera, make, model)
    }

    fun matchesModel(
        profileModel: String,
        make: String,
        model: String,
    ): Boolean {
        val camera = normalized(profileModel)
        val modelKey = normalized(model)
        return modelKey.isNotEmpty() && (camera == modelKey || camera == normalized(make) + modelKey)
    }
}
