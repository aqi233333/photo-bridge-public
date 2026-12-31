package com.photobridge.core.model

import kotlin.math.ceil
import kotlin.math.floor

data class PixelCrop(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width get() = right - left
    val height get() = bottom - top
}

data class ViewportSpec(
    val turns: Int = 0,
    val flipH: Boolean = false,
    val flipV: Boolean = false,
    val left: Double = 0.0,
    val top: Double = 0.0,
    val right: Double = 1.0,
    val bottom: Double = 1.0,
    val aspect: Double? = null,
) {
    init {
        require(turns in 0..3 && listOf(left, top, right, bottom).all { it.isFinite() && it in 0.0..1.0 } && left < right && top < bottom)
        require(aspect == null || aspect.isFinite() && aspect in 0.01..100.0)
    }

    fun uncropped() = copy(left = 0.0, top = 0.0, right = 1.0, bottom = 1.0, aspect = null)

    fun rotateClockwise() =
        copy(
            turns = (turns + 1) % 4,
            flipH = flipV,
            flipV = flipH,
            left = 1 - bottom,
            top = left,
            right = 1 - top,
            bottom = right,
            aspect =
                aspect?.let {
                    1 /
                        it
                },
        )

    fun mirrorHorizontal() = copy(flipH = !flipH, left = 1 - right, right = 1 - left)

    fun mirrorVertical() = copy(flipV = !flipV, top = 1 - bottom, bottom = 1 - top)

    fun rotatedWidth(
        width: Int,
        height: Int,
    ) = if (turns % 2 == 0) width else height

    fun rotatedHeight(
        width: Int,
        height: Int,
    ) = if (turns % 2 == 0) height else width

    fun pixelCrop(
        width: Int,
        height: Int,
    ): PixelCrop {
        require(width > 0 && height > 0)
        val w = rotatedWidth(width, height)
        val h = rotatedHeight(width, height)

        fun aligned(value: Double): Double {
            val nearest = kotlin.math.round(value)
            return if (kotlin.math.abs(value - nearest) <
                1e-7
            ) {
                nearest
            } else {
                value
            }
        }
        val l = floor(aligned(left * w)).toInt().coerceIn(0, w - 1)
        val t = floor(aligned(top * h)).toInt().coerceIn(0, h - 1)
        return PixelCrop(l, t, ceil(aligned(right * w)).toInt().coerceIn(l + 1, w), ceil(aligned(bottom * h)).toInt().coerceIn(t + 1, h))
    }

    fun withAspect(
        ratio: Double?,
        width: Int,
        height: Int,
    ): ViewportSpec {
        if (ratio == null) return copy(aspect = null)
        require(ratio.isFinite() && ratio in 0.01..100.0 && width > 0 && height > 0)
        val normalized = ratio * rotatedHeight(width, height) / rotatedWidth(width, height)
        val w = minOf(right - left, (bottom - top) * normalized)
        val h = w / normalized
        val cx = (left + right) / 2
        val cy = (top + bottom) / 2
        return copy(
            left = (cx - w / 2).coerceIn(0.0, 1.0),
            top = (cy - h / 2).coerceIn(0.0, 1.0),
            right = (cx + w / 2).coerceIn(0.0, 1.0),
            bottom = (cy + h / 2).coerceIn(0.0, 1.0),
            aspect = ratio,
        )
    }
}

object ViewportCodec {
    fun read(document: RecipeDocument): ViewportSpec {
        require(document.schemaSupported)
        val value = (document.root["canvas"] as JsonObject)["viewport"] ?: return ViewportSpec()
        val node = value as JsonObject
        require(node.members.keys == setOf("schema", "turns", "flipH", "flipV", "crop", "aspect"))
        require((node["schema"] as JsonNumber).value.intValueExact() == 1)
        val crop = (node["crop"] as JsonArray).values.map { (it as JsonNumber).value.toDouble() }
        require(crop.size == 4)
        val aspect = if (node["aspect"] == JsonNull) null else (node["aspect"] as JsonNumber).value.toDouble()
        return ViewportSpec(
            (node["turns"] as JsonNumber).value.intValueExact(),
            (node["flipH"] as JsonBoolean).value,
            (node["flipV"] as JsonBoolean).value,
            crop[0],
            crop[1],
            crop[2],
            crop[3],
            aspect,
        )
    }

    fun update(
        document: RecipeDocument,
        spec: ViewportSpec,
    ): RecipeDocument {
        read(document)
        val canvas = document.root["canvas"] as JsonObject
        val members = canvas.members.toMutableMap()
        if (spec == ViewportSpec()) {
            members.remove("viewport")
        } else {
            members["viewport"] =
                JsonObject(
                    mapOf(
                        "schema" to JsonNumber("1"),
                        "turns" to JsonNumber(spec.turns.toString()),
                        "flipH" to JsonBoolean(spec.flipH),
                        "flipV" to JsonBoolean(spec.flipV),
                        "crop" to JsonArray(listOf(spec.left, spec.top, spec.right, spec.bottom).map { JsonNumber(it.toString()) }),
                        "aspect" to (spec.aspect?.let { JsonNumber(it.toString()) } ?: JsonNull),
                    ),
                )
        }
        return RecipeDocument.parse(JsonObject(document.root.members + ("canvas" to JsonObject(members))).canonical())
    }

    fun withoutViewport(document: RecipeDocument): RecipeDocument {
        read(document)
        val canvas = document.root["canvas"] as JsonObject
        return RecipeDocument.parse(JsonObject(document.root.members + ("canvas" to JsonObject(canvas.members - "viewport"))).canonical())
    }
}
