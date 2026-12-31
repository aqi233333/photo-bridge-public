package com.photobridge.core.render

import android.graphics.Bitmap
import com.photobridge.core.model.ColorMatchSegmentation

fun interface PortraitAnalysisPort {
    fun classify(
        bitmap: Bitmap,
        sourceHash: String,
        isCurrent: () -> Boolean,
    ): ColorMatchSegmentation
}
