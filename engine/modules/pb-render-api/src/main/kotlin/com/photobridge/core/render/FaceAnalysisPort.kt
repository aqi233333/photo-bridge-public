package com.photobridge.core.render

import android.graphics.Bitmap
import com.photobridge.core.model.FaceAnalysisKey
import com.photobridge.core.model.FaceAnalysisResult

fun interface FaceAnalysisPort {
    fun detect(
        bitmap: Bitmap,
        key: FaceAnalysisKey,
        isCurrent: () -> Boolean,
    ): FaceAnalysisResult
}
