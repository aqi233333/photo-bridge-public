package com.photobridge.engine.gpu.source

import android.graphics.Bitmap
import com.photobridge.core.model.JsonObject
import com.photobridge.core.model.SourceSignatures
import com.photobridge.core.render.RenderLimit
import com.photobridge.core.render.RenderRequest
import com.photobridge.engine.raw.NativeRaw
import com.photobridge.engine.raw.RawBackend
import java.io.File

internal object NativeRawSource {
    const val ID = "raw-develop-v1"

    fun isRaster(source: File): Boolean = SourceSignatures.rasterMime(source) != null

    fun sourceKey(request: RenderRequest, width: Int, height: Int): SourceKey {
        if (!isRaster(request.source)) {
            return SourceKey(NativeRaw.sourceIdentity(request.sourceRevision, request.recipe), width, height, ID)
        }
        if ((request.recipe.root["develop"] as? JsonObject)?.get("raw") != null) {
            throw RenderLimit("RECIPE_UNSUPPORTED", "RAW development cannot be applied to JPEG/PNG")
        }
        return SourceKey(request.sourceRevision, width, height, ImageDecoderSource.ID)
    }

    fun orientedSize(source: File): Pair<Int, Int>? =
        if (isRaster(source)) {
            null
        } else {
            NativeRaw.probe(source)?.let { it.width to it.height }
        }

    fun decode(
        backend: RawBackend?,
        request: RenderRequest,
        width: Int,
        height: Int,
        isCurrent: () -> Boolean,
    ): Bitmap {
        val raw =
            backend ?: throw RenderLimit("SOURCE_FORMAT_UNSUPPORTED", "RAW source decoder unavailable")
        return raw.decodeSource(request.source, request.recipe, { _, _ -> width to height }, isCurrent, request.resources)
    }
}
