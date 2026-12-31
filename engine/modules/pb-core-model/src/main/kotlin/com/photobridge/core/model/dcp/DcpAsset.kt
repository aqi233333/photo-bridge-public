package com.photobridge.core.model.dcp

data class DcpAsset(
    val versionId: String,
    val name: String,
    val hash: String,
    val cameraModel: String,
)

data class DcpReference(
    val versionId: String,
    val hash: String,
    val name: String,
    val cameraModel: String,
    val sourceMake: String,
    val sourceModel: String,
    val matrixMix: Double = 1.0,
    val reason: String = "USER_EXACT_MODEL",
    val matrixMixReason: String = "FIXED_VALUE",
) {
    val modelKey: String get() = DcpValidation.sourceKey(sourceMake, sourceModel)

    init {
        require(
            java.util.UUID
                .fromString(versionId)
                .toString() == versionId &&
                hash.matches(Regex("[0-9a-f]{64}")),
        )
        require(listOf(name, cameraModel, sourceMake, sourceModel).all { it.isNotBlank() && it.length <= 512 })
        require(
            matrixMix.isFinite() &&
                matrixMix in 0.0..1.0 &&
                reason in
                setOf(
                    "USER_EXACT_MODEL",
                    "BUILTIN_EXACT_MODEL",
                    "AUTO_EXACT_MODEL_ADOBE_V1",
                ),
        )
        require(
            matrixMixReason in
                setOf(
                    DcpDualIlluminant.FIXED_VALUE,
                    DcpDualIlluminant.DEFAULT_SECOND,
                    DcpDualIlluminant.DEFAULT_FIRST,
                    DcpDualIlluminant.USER,
                ),
        ) { "Unsupported matrixMixReason" }
        require(DcpDualIlluminant.consistent(matrixMix, matrixMixReason)) { "matrixMixReason does not match matrixMix" }
    }
}
