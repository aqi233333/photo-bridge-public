package com.photobridge.data.export

import android.graphics.Bitmap
import com.photobridge.core.model.ExportSpec
import com.photobridge.core.model.JsonNumber
import com.photobridge.core.model.JsonObject
import com.photobridge.core.model.JsonString
import com.photobridge.core.model.MetadataPolicy
import com.photobridge.core.model.OutputFormat
import com.photobridge.core.model.PngMetadataTable
import com.photobridge.core.render.BitmapFrame
import com.photobridge.core.render.OutputEncoder
import com.photobridge.core.render.RenderLimit
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CancellationException

class PngEncoder(
    private val budgetBytes: Long = minOf(128L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 4),
) : OutputEncoder {
    companion object {
        const val PROFILE = PngMetadataTable.PNG8_PROFILE
    }

    override val format = OutputFormat.PNG
    override val profileId = PROFILE

    override fun write(
        frame: BitmapFrame,
        source: File,
        spec: ExportSpec,
        target: File,
        isCurrent: () -> Boolean,
    ): String =
        com.photobridge.core.render.ImageWorkAdmission
            .run(isCurrent) { writeAdmitted(frame, source, spec, target, isCurrent) }

    private fun writeAdmitted(
        frame: BitmapFrame,
        source: File,
        spec: ExportSpec,
        target: File,
        isCurrent: () -> Boolean,
    ): String {
        if (spec.format != format) throw RenderLimit("OUTPUT_FORMAT_UNSUPPORTED", "PNG encoder cannot write ${spec.format}")
        if (spec.metadata != MetadataPolicy.NONE) throw RenderLimit("OUTPUT_SPEC_INVALID", PngMetadataTable.METADATA_UNSUPPORTED)
        if (!isCurrent()) throw CancellationException()
        val bitmap = frame.bitmap
        if (bitmap.config != Bitmap.Config.ARGB_8888 || bitmap.colorSpace?.isSrgb != true) {
            throw RenderLimit("FRAME_CONTRACT_INVALID", "PNG supports only the current sRGB8 frame contract")
        }
        if (spec.maxSide != 0 && maxOf(bitmap.width, bitmap.height) > spec.maxSide) {
            throw RenderLimit(
                "OUTPUT_SPEC_INVALID",
                "spec.maxSide ${spec.maxSide} is smaller than the frame ${bitmap.width}x${bitmap.height}",
            )
        }
        if (bitmap.width.toLong() * bitmap.height * 12 >
            budgetBytes
        ) {
            throw RenderLimit("MEMORY_BUDGET_EXCEEDED", "PNG encoder exceeds its working budget")
        }
        try {
            FileOutputStream(target).use { output ->
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                    throw RenderLimit("OUTPUT_ENCODE_FAILED", "Platform PNG encoder rejected the frame")
                }
                output.fd.sync()
            }
            if (!isCurrent()) throw CancellationException()
            return JsonObject(
                mapOf(
                    "schema" to JsonNumber("1"),
                    "encoder" to JsonString(PROFILE),
                    "format" to JsonString("PNG"),
                    "width" to JsonNumber(bitmap.width.toString()),
                    "height" to JsonNumber(bitmap.height.toString()),
                    "alpha" to JsonString("PRESERVE"),
                    "metadata" to JsonString("NONE"),
                    "colorPolicy" to JsonString("sRGB8 pixels"),
                ),
            ).canonical()
        } catch (_: OutOfMemoryError) {
            throw RenderLimit("MEMORY_BUDGET_EXCEEDED", "PNG encoder allocation failed")
        }
    }
}

class OutputEncoders(
    encoders: List<OutputEncoder> = listOf(JpegEncoder(), PngEncoder()),
) {
    private val entries = encoders.associateBy { it.format }

    init {
        require(entries.size == encoders.size && entries.isNotEmpty())
    }

    val profileId = entries.toSortedMap(compareBy { it.name }).values.joinToString(";") { it.profileId }

    fun encoder(format: OutputFormat) = entries[format] ?: throw RenderLimit("OUTPUT_FORMAT_UNSUPPORTED", "No encoder for $format")
}
