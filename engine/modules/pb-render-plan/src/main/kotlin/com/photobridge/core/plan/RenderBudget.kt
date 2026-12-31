package com.photobridge.core.plan

import com.photobridge.core.model.PipelineLimits
import com.photobridge.core.render.RenderLimit
import com.photobridge.core.render.RenderRequest

object RenderBudget {
    fun plan(
        request: RenderRequest,
        geometry: ViewportGeometry,
        baseScratchBytes: Long,
        warpPlannedBytes: Long?,
        lutBytes: Long,
        effectBytes: Long,
        effectBudget: Long,
        scratchBytesPerPixel: Int,
    ) {
        val targetWidth = geometry.decodeWidth
        val targetHeight = geometry.decodeHeight
        val pixels = targetWidth.toLong() * targetHeight
        val baseScratch = baseScratchBytes
        val warpScratch =
            warpPlannedBytes?.let { claimed ->
                check(claimed >= 0)
                listOf(
                    claimed,
                    PipelineLimits.INVERSE_ROW_BYTES_PER_PIXEL * targetWidth,
                ).fold(0L) { total, bytes ->
                    if (bytes < 0 ||
                        bytes > effectBudget - total
                    ) {
                        throw RenderLimit("MEMORY_BUDGET_EXCEEDED", "Warp scratch exceeds request budget")
                    }
                    total + bytes
                }
            } ?: 0L
        val perPixel = PipelineLimits.BASE_BITMAP_BYTES_PER_PIXEL + scratchBytesPerPixel
        if (pixels >
            minOf(PipelineLimits.MAX_PIXELS, request.resources.maxPixels)
        ) {
            throw RenderLimit("MEMORY_BUDGET_EXCEEDED", "Requested image exceeds pixel cap")
        }
        listOf(
            pixels * perPixel,
            baseScratch,
            warpScratch,
            lutBytes,
            effectBytes,
        ).fold(0L) { total, bytes ->
            if (bytes < 0 ||
                bytes > effectBudget - total
            ) {
                throw RenderLimit("MEMORY_BUDGET_EXCEEDED", "Requested image exceeds whole-image budget; choose a smaller size")
            }
            total + bytes
        }
    }
}
