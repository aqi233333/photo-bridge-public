package com.photobridge.app.prototype.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import com.photobridge.core.model.FaceAnalysisKey
import com.photobridge.core.model.PortraitAnalysisData
import com.photobridge.core.model.PortraitFace
import com.photobridge.core.model.ViewportSpec
import com.photobridge.core.plan.ViewportPlanner
import com.photobridge.core.render.RenderPurpose
import com.photobridge.engine.analysis.FaceLandmarkModel
import com.photobridge.engine.analysis.IsolatedFaceAnalysis
import com.photobridge.engine.analysis.IsolatedPortraitAnalysis
import java.io.File
import java.util.UUID
import java.util.concurrent.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class PortraitInput(
    val baseWidth: Int,
    val baseHeight: Int,
    val decodeWidth: Int,
    val decodeHeight: Int,
)

internal fun portraitInput(viewport: ViewportSpec, width: Int, height: Int): PortraitInput {
    val plan = ViewportPlanner.plan(viewport, width, height, RecipeCodec.PORTRAIT_MAX_SIDE, RenderPurpose.PREVIEW)
    return PortraitInput(width, height, plan.decodeWidth, plan.decodeHeight)
}

class PortraitAnalyzer(
    context: Context,
    private val baseProfile: () -> String,
) {
    private val faceAnalysis = IsolatedFaceAnalysis(context)
    private val portraitAnalysis = IsolatedPortraitAnalysis(context)

    sealed interface Outcome {
        data class Analyzed(val data: PortraitAnalysisData) : Outcome

        data object NoFace : Outcome
    }

    fun analyze(
        source: File,
        sourceHash: String,
        developHash: String,
        viewport: ViewportSpec,
        isCurrent: () -> Boolean,
    ): Outcome {
        val dims = probe(source)
        if (dims.mime != "image/jpeg" && dims.mime != "image/png") {
            error("人像分析仅支持 JPEG/PNG")
        }
        val plan = portraitInput(viewport, dims.width, dims.height)
        if (!isCurrent()) throw CancellationException()
        val base = decode(source, plan.decodeWidth, plan.decodeHeight)
        try {
            val scale = min(1f, 512f / max(base.width, base.height).toFloat())
            val faceWidth = max(1, (base.width * scale).roundToInt())
            val faceHeight = max(1, (base.height * scale).roundToInt())
            val faceBitmap =
                if (faceWidth == base.width && faceHeight == base.height) {
                    base
                } else {
                    Bitmap.createScaledBitmap(base, faceWidth, faceHeight, true)
                }
            try {
                val key = FaceAnalysisKey("sha256:$sourceHash", developHash)
                val detected = faceAnalysis.detect(faceBitmap, key, isCurrent)
                check(detected.profile == FaceLandmarkModel.PROFILE) { "人脸模型档案不一致" }
                check(detected.width == faceWidth && detected.height == faceHeight) { "人脸输入尺寸不一致" }
                if (detected.faces.isEmpty()) return Outcome.NoFace
                val faces = detected.faces.map { PortraitFace(UUID.randomUUID().toString(), it) }
                val segmentation = portraitAnalysis.classify(faceBitmap, sourceHash, isCurrent)
                return Outcome.Analyzed(
                    PortraitAnalysisData(
                        sourceHash = sourceHash,
                        developHash = developHash,
                        baseProfile = baseProfile(),
                        baseWidth = plan.baseWidth,
                        baseHeight = plan.baseHeight,
                        faceProfile = detected.profile,
                        faceWidth = faceWidth,
                        faceHeight = faceHeight,
                        faces = faces,
                        segmentation = segmentation,
                    ),
                )
            } finally {
                if (faceBitmap !== base) faceBitmap.recycle()
            }
        } finally {
            if (!base.isRecycled) base.recycle()
        }
    }

    private class Dims(val width: Int, val height: Int, val mime: String)

    private fun probe(source: File): Dims {
        var width = 0
        var height = 0
        var mime = ""
        val probe =
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
                width = info.size.width
                height = info.size.height
                mime = info.mimeType
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize(1, 1)
            }
        probe.recycle()
        require(width > 0 && height > 0) { "无法读取原片尺寸" }
        return Dims(width, height, mime)
    }

    private fun decode(
        source: File,
        width: Int,
        height: Int,
    ): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = false
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            decoder.setTargetSize(width, height)
            decoder.setOnPartialImageListener { false }
        }
}
