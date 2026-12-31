package com.photobridge.core.model

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

class CubeLut private constructor(
    val size: Int,
    private val samples: FloatArray,
) {
    fun copySamples() = samples.copyOf()

    companion object {
        const val MAX_BYTES = 16 * 1024 * 1024

        fun fromSamples(
            size: Int,
            samples: FloatArray,
        ): CubeLut {
            require(size in 2..65 && samples.size == size * size * size * 3 && samples.all { it.isFinite() })
            return CubeLut(size, samples.copyOf())
        }

        fun parseCurve33(bytes: ByteArray): CubeLut {
            require(bytes.size in 1..MAX_BYTES)
            val text =
                Charsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(
                        CodingErrorAction.REPORT,
                    ).decode(ByteBuffer.wrap(bytes))
                    .toString()
                    .removePrefix("\uFEFF")
            var size = 0
            var curve = FloatArray(0)
            var position = 0
            val headers = hashSetOf<String>()
            for (raw in text.lineSequence()) {
                val line = raw.substringBefore('#').trim()
                if (line.isEmpty()) continue
                val tokens = line.split(Regex("\\s+"))
                when (tokens[0]) {
                    "TITLE" -> require(position == 0)
                    "LUT_1D_SIZE" -> {
                        require(size == 0 && tokens.size == 2)
                        size = tokens[1].toInt()
                        require(size in 2..65536)
                        curve = FloatArray(size * 3)
                    }
                    "DOMAIN_MIN", "DOMAIN_MAX" -> {
                        require(position == 0 && tokens.size == 4 && headers.add(tokens[0]))
                        val expected = if (tokens[0] == "DOMAIN_MIN") 0.0 else 1.0
                        require(tokens.drop(1).all { it.toDouble() == expected })
                    }
                    "LUT_1D_INPUT_RANGE" -> {
                        require(position == 0 && tokens.size == 3 && headers.add(tokens[0]))
                        require(
                            tokens[1].toDouble() == 0.0 && tokens[2].toDouble() == 1.0,
                        )
                    }
                    else -> {
                        require(size > 0 && tokens.size == 3 && position + 3 <= curve.size)
                        for (token in tokens) {
                            val value = token.toFloat()
                            require(value.isFinite())
                            curve[position++] = value.coerceIn(0f, 1f)
                        }
                    }
                }
            }
            require(size > 0 && position == curve.size)

            fun sample(
                channel: Int,
                coordinate: Int,
            ): Float {
                val p = coordinate / 32f * (size - 1)
                val a = p.toInt().coerceIn(0, size - 1)
                val b = minOf(a + 1, size - 1)
                val t = p - a
                return curve[a * 3 + channel] * (1 - t) + curve[b * 3 + channel] * t
            }
            val values = FloatArray(33 * 33 * 33 * 3)
            var output = 0
            for (b in 0..32) {
                for (g in 0..32) {
                    for (r in 0..32) {
                        values[output++] = sample(0, r)
                        values[output++] = sample(1, g)
                        values[output++] = sample(2, b)
                    }
                }
            }
            return CubeLut(33, values)
        }

        fun parse(bytes: ByteArray): CubeLut {
            require(bytes.size in 1..MAX_BYTES)
            val text =
                Charsets.UTF_8
                    .newDecoder()
                    .onMalformedInput(
                        CodingErrorAction.REPORT,
                    ).decode(ByteBuffer.wrap(bytes))
                    .toString()
                    .removePrefix("\uFEFF")
            var size = 0
            var samples = FloatArray(0)
            var position = 0
            val domains = hashSetOf<String>()
            for (raw in text.lineSequence()) {
                val line = raw.substringBefore('#').trim()
                if (line.isEmpty()) continue
                val tokens = line.split(Regex("\\s+"))
                when (tokens[0]) {
                    "TITLE" -> require(position == 0)
                    "LUT_3D_SIZE" -> {
                        require(size == 0 && tokens.size == 2)
                        size = tokens[1].toInt()
                        require(size in 2..65)
                        samples = FloatArray(size * size * size * 3)
                    }
                    "DOMAIN_MIN", "DOMAIN_MAX" -> {
                        require(position == 0 && tokens.size == 4 && domains.add(tokens[0]))
                        val expected = if (tokens[0] == "DOMAIN_MIN") 0.0 else 1.0
                        require(tokens.drop(1).all { it.toDouble() == expected }) { "Only normalized 0..1 CUBE domains are supported" }
                    }
                    else -> {
                        require(size > 0 && tokens.size == 3 && position + 3 <= samples.size) { "Unsupported or excess CUBE data" }
                        for (token in tokens) {
                            val value = token.toFloat()
                            require(value.isFinite())
                            samples[position++] = value
                        }
                    }
                }
            }
            require(size > 0 && position == samples.size) { "Incomplete CUBE" }
            return CubeLut(size, samples)
        }
    }
}

enum class LutFormat(
    val storageKind: String,
) {
    CUBE("LUT_SRGB8_CUBE"),
    IMAGE_TILED("LUT_SRGB8_TILE_V1"),
    IMAGE_STRIP("LUT_SRGB8_STRIP_V1"),
    IMAGE_HALD("LUT_SRGB8_HALD_V1"),
    CUBE_1D("LUT_SRGB8_CURVE33_V1"),
}

data class LutAsset(
    val versionId: String,
    val name: String,
    val contentHash: String,
    val size: Int,
    val format: LutFormat = LutFormat.CUBE,
)
