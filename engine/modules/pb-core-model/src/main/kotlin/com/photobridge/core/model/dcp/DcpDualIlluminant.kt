package com.photobridge.core.model.dcp

class DcpIlluminantException(
    val code: String,
    message: String,
) : Exception(message)

object DcpDualIlluminant {
    const val SECOND_ILLUMINANT_MISSING = "DCP_SECOND_ILLUMINANT_MISSING"
    const val DEFAULT_FIRST = "DEFAULT_FIRST"
    const val DEFAULT_SECOND = "DEFAULT_SECOND"
    const val FIXED_VALUE = "FIXED_VALUE"
    const val USER = "USER"

    fun available(profile: DcpProfile): Boolean = profile.hasSecondIlluminant

    fun defaultMix(profile: DcpProfile): Double = if (available(profile)) 1.0 else 0.0

    fun defaultReason(profile: DcpProfile): String = if (available(profile)) DEFAULT_SECOND else DEFAULT_FIRST

    fun effectiveMix(
        profile: DcpProfile,
        mix: Float,
    ): Float = if (available(profile)) mix else 0f

    fun requireMix(
        profile: DcpProfile,
        mix: Float,
        matrixMixReason: String,
    ): Float {
        require(mix.isFinite() && mix in 0f..1f) { "matrixMix out of range" }
        if (mix > 0f && !available(profile) && matrixMixReason != FIXED_VALUE) {
            throw DcpIlluminantException(SECOND_ILLUMINANT_MISSING, "该 DCP 没有完整的第二标定，不能使用 mix=$mix")
        }
        return effectiveMix(profile, mix)
    }

    fun consistent(
        matrixMix: Double,
        matrixMixReason: String,
    ): Boolean =
        when (matrixMixReason) {
            DEFAULT_FIRST -> matrixMix == 0.0
            DEFAULT_SECOND -> matrixMix == 1.0
            else -> true
        }
}
