package com.photobridge.engine.gpu.source

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import com.photobridge.core.render.RenderLimit
import java.io.File
import java.util.concurrent.CancellationException

internal fun interface SourceDecoder {
    fun decode(
        source: File,
        target: (Int, Int) -> Pair<Int, Int>,
        isCurrent: () -> Boolean,
    ): Bitmap
}

internal object ImageDecoderSource : SourceDecoder {
    const val ID = "image-decoder-srgb8-v1"

    override fun decode(
        source: File,
        target: (Int, Int) -> Pair<Int, Int>,
        isCurrent: () -> Boolean,
    ): Bitmap =
        try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
                if (!isCurrent()) throw CancellationException()
                if (info.mimeType !in SUPPORTED_MIME) {
                    throw RenderLimit("SOURCE_FORMAT_UNSUPPORTED", "Only JPEG/PNG decoding is integrated")
                }
                val (width, height) = target(info.size.width, info.size.height)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.isMutableRequired = false
                decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                decoder.setTargetSize(width, height)
                decoder.setOnPartialImageListener { false }
            }
        } catch (e: ImageDecoder.DecodeException) {
            throw RenderLimit("SOURCE_DECODE_FAILED", "Cannot decode source image", e)
        }

    private val SUPPORTED_MIME = setOf("image/jpeg", "image/png")
}
