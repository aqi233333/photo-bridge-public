package com.photobridge.engine.raw

import com.photobridge.core.model.dcp.DcpProfile

internal class RawDcpInput(profile: DcpProfile) {
    @JvmField
    val fields = arrayOf(
        profile.colorMatrix1,
        profile.colorMatrix2,
        profile.forwardMatrix1,
        profile.forwardMatrix2,
        profile.hueSatMap1,
        profile.hueSatMap2,
        profile.lookTable,
        profile.toneCurve,
    )

    @JvmField
    val dimensions = arrayOf(profile.hueSatMapDim, profile.lookTableDim)

    @JvmField
    val names = arrayOf(profile.profileName, profile.cameraModel, profile.groupName)

    @JvmField
    val flags = intArrayOf(
        if (profile.illuminant2 != null) 1 else 0,
        if (profile.hueSatMapEncoding) 1 else 0,
        if (profile.lookTableEncoding) 1 else 0,
        profile.dynamicRange,
        if (profile.defaultBlackRender != null) 1 else 0,
        profile.defaultBlackRender ?: 0,
        (if (profile.baselineExposure != null) 1 else 0) or
            (if (profile.baselineExposureOffset != null) 2 else 0) or
            (if (profile.baselineOffset != null) 4 else 0),
    )

    @JvmField
    val baseline = floatArrayOf(
        profile.baselineExposure ?: 0f,
        profile.baselineExposureOffset ?: 0f,
        profile.baselineOffset ?: 0f,
    )
}
