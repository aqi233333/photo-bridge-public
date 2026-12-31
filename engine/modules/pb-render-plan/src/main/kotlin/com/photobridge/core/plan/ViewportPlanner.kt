package com.photobridge.core.plan

import com.photobridge.core.model.ViewportSpec
import com.photobridge.core.render.RenderPurpose
import kotlin.math.roundToInt

object ViewportPlanner {
    fun plan(
        spec: ViewportSpec,
        width: Int,
        height: Int,
        maxSide: Int,
        purpose: RenderPurpose = RenderPurpose.LEGACY,
    ): ViewportGeometry {
        val crop = spec.pixelCrop(width, height)
        val referenceEdge = if (purpose == RenderPurpose.PREVIEW) maxOf(width, height) else maxOf(crop.width, crop.height)
        val scale = if (maxSide == 0) 1.0 else minOf(1.0, maxSide.toDouble() / referenceEdge)
        return ViewportGeometry(
            width,
            height,
            maxOf(1, (width * scale).roundToInt()),
            maxOf(1, (height * scale).roundToInt()),
            maxOf(1, (crop.width * scale).roundToInt()),
            maxOf(
                1,
                (
                    crop.height *
                        scale
                ).roundToInt(),
            ),
        )
    }
}
