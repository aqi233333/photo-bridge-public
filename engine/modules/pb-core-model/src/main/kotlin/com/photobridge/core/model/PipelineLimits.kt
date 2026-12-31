package com.photobridge.core.model

object PipelineLimits {
    const val MAX_PIXELS = 100_000_000L
    const val MAX_DIMENSION = 32768
    const val MASK_GRID = 65536

    const val BASE_BITMAP_BYTES_PER_PIXEL = 24L

    const val INVERSE_ROW_BYTES_PER_PIXEL = 32L

    const val LOCAL_MASK_BYTES = 224L

    const val BRUSH_STROKE_POINT_BYTES = 128L
}
