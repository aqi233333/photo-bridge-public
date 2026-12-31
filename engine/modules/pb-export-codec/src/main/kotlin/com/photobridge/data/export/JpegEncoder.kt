package com.photobridge.data.export

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.exifinterface.media.ExifInterface
import com.photobridge.core.model.ExportSpec
import com.photobridge.core.model.JsonNumber
import com.photobridge.core.model.JsonObject
import com.photobridge.core.model.JsonString
import com.photobridge.core.model.JsonValue
import com.photobridge.core.model.MetadataPolicy
import com.photobridge.core.model.OutputFormat
import com.photobridge.core.render.BitmapFrame
import com.photobridge.core.render.RenderLimit
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CancellationException

class JpegEncoder : com.photobridge.core.render.OutputEncoder {
    override val format = OutputFormat.JPEG
    override val profileId = PROFILE

    companion object {
        const val PROFILE = com.photobridge.core.model.JpegCapability.PROFILE
        val capability get() = com.photobridge.core.model.JpegCapability.CAPABILITY
        private val cameraTags =
            listOf(
                "Make",
                "Model",
                "DateTimeOriginal",
                "DateTimeDigitized",
                "ExposureTime",
                "FNumber",
                "PhotographicSensitivity",
                "ISOSpeedRatings",
                "FocalLength",
                "FocalLengthIn35mmFilm",
                "ExposureBiasValue",
                "ExposureProgram",
                "MeteringMode",
                "Flash",
                "WhiteBalance",
                "LensMake",
                "LensModel",
            )
        private val gpsTags =
            listOf(
                "GPSLatitude",
                "GPSLatitudeRef",
                "GPSLongitude",
                "GPSLongitudeRef",
                "GPSAltitude",
                "GPSAltitudeRef",
                "GPSDateStamp",
                "GPSTimeStamp",
                "GPSProcessingMethod",
            )
        private val rationalTags = setOf("ExposureTime", "FNumber", "FocalLength", "ExposureBiasValue", "GPSAltitude")
    }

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
        if (spec.format != format) throw RenderLimit("OUTPUT_FORMAT_UNSUPPORTED", "JPEG encoder cannot write ${spec.format}")

        fun current() {
            if (!isCurrent()) throw CancellationException()
        }
        current()
        val bitmap = frame.bitmap
        if (spec.maxSide != 0 && maxOf(bitmap.width, bitmap.height) > spec.maxSide) {
            throw RenderLimit(
                "OUTPUT_SPEC_INVALID",
                "spec.maxSide ${spec.maxSide} is smaller than the frame ${bitmap.width}x${bitmap.height}",
            )
        }
        val opaque = if (!bitmap.hasAlpha() && bitmap.config == Bitmap.Config.ARGB_8888 && bitmap.colorSpace?.isSrgb == true) {
            bitmap
        } else {
            Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        }
        val copied = linkedMapOf<String, JsonValue>()
        val numericExpected = linkedMapOf<String, Double>()
        try {
            if (bitmap.hasAlpha() && !bitmap.isPremultiplied) {
                val row = IntArray(bitmap.width)
                val background = spec.backgroundArgb
                opaque.setHasAlpha(false)
                for (y in 0 until bitmap.height) {
                    if (y % 32 == 0) current()
                    bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
                    for (x in row.indices) {
                        val pixel = row[x]
                        val alpha = pixel ushr 24
                        val inverse = 255 - alpha
                        val red = (((pixel ushr 16 and 255) * alpha + (background ushr 16 and 255) * inverse + 127) / 255)
                        val green = (((pixel ushr 8 and 255) * alpha + (background ushr 8 and 255) * inverse + 127) / 255)
                        val blue = (((pixel and 255) * alpha + (background and 255) * inverse + 127) / 255)
                        row[x] = (255 shl 24) or (red shl 16) or (green shl 8) or blue
                    }
                    opaque.setPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
                }
            } else if (opaque !== bitmap) {
                opaque.eraseColor(spec.backgroundArgb)
                Canvas(opaque).drawBitmap(bitmap, 0f, 0f, null)
                opaque.setHasAlpha(false)
            }
            FileOutputStream(target).use { output ->
                if (!opaque.compress(Bitmap.CompressFormat.JPEG, spec.quality, output)) {
                    throw RenderLimit("OUTPUT_ENCODE_FAILED", "Platform JPEG encoder rejected the frame")
                }
                output.fd.sync()
            }
            current()
            val outputExif = ExifInterface(target.path)
            if (spec.metadata != MetadataPolicy.NONE) {
                val inputExif = ExifInterface(source.path)
                val tags = cameraTags + if (spec.metadata == MetadataPolicy.INCLUDE_GPS) gpsTags else emptyList()
                for (tag in tags) {
                    inputExif.getAttribute(tag)?.let {
                        copied[tag] = JsonString(it)
                        if (tag in rationalTags) numericExpected[tag] = inputExif.getAttributeDouble(tag, Double.NaN)
                        outputExif.setAttribute(tag, it)
                    }
                }
            }
            outputExif.setAttribute("Orientation", "1")
            outputExif.setAttribute("ImageWidth", bitmap.width.toString())
            outputExif.setAttribute("ImageLength", bitmap.height.toString())
            outputExif.setAttribute("PixelXDimension", bitmap.width.toString())
            outputExif.setAttribute("PixelYDimension", bitmap.height.toString())
            outputExif.setAttribute("ColorSpace", "1")
            outputExif.saveAttributes()
            FileOutputStream(target, true).use { it.fd.sync() }
            current()
            val check = ExifInterface(target.path)
            if (check.getAttributeInt("Orientation", 0) != 1 || check.getAttributeInt("ColorSpace", 0) != 1) {
                throw RenderLimit("OUTPUT_METADATA_FAILED", "EXIF orientation/color space did not round-trip")
            }
            if (check.getAttributeInt("PixelXDimension", 0) != bitmap.width ||
                check.getAttributeInt("PixelYDimension", 0) != bitmap.height
            ) {
                throw RenderLimit("OUTPUT_METADATA_FAILED", "EXIF dimensions did not round-trip")
            }
            if (spec.metadata != MetadataPolicy.INCLUDE_GPS && gpsTags.any { check.getAttribute(it) != null }) {
                throw RenderLimit("OUTPUT_METADATA_FAILED", "GPS metadata leaked into a non-GPS export")
            }
            for (tag in copied.keys.toList()) {
                val expected = (copied.getValue(tag) as JsonString).value
                val actual = check.getAttribute(tag)
                val equivalent =
                    if (tag in rationalTags && actual != null) {
                        val before = numericExpected.getValue(tag)
                        val after = check.getAttributeDouble(tag, Double.NaN)
                        before.isFinite() &&
                            after.isFinite() &&
                            kotlin.math.abs(before - after) <= maxOf(1e-12, kotlin.math.abs(before) * 1e-6)
                    } else {
                        actual == expected
                    }
                if (!equivalent) throw RenderLimit("OUTPUT_METADATA_FAILED", "Metadata did not round-trip: $tag")
                copied[tag] = JsonString(checkNotNull(actual))
            }
            return JsonObject(
                mapOf(
                    "schema" to JsonNumber("1"),
                    "encoder" to JsonString(PROFILE),
                    "quality" to JsonNumber(spec.quality.toString()),
                    "width" to JsonNumber(bitmap.width.toString()),
                    "height" to JsonNumber(bitmap.height.toString()),
                    "orientation" to JsonNumber("1"),
                    "colorPolicy" to JsonString("sRGB pixels; EXIF ColorSpace=1"),
                    "subsampling" to JsonString("platform-selected"),
                    "metadata" to JsonString(spec.metadata.name),
                    "copiedTags" to JsonObject(copied),
                ),
            ).canonical()
        } finally {
            if (opaque !== bitmap) opaque.recycle()
        }
    }
}
