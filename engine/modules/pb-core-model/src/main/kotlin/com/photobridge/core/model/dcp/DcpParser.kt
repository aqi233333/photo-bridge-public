package com.photobridge.core.model.dcp

import java.io.File

object DcpParser {
    const val MAX_BYTES = 16 * 1024 * 1024

    private const val TAG_CAMERA_MODEL = 0xC614
    private const val TAG_COLOR_MATRIX_1 = 0xC621
    private const val TAG_COLOR_MATRIX_2 = 0xC622
    private const val TAG_BASELINE_EXPOSURE = 0xC62A
    private const val TAG_BASELINE_OFFSET = 0xC62B
    private const val TAG_CALIBRATION_ILLUMINANT_1 = 0xC65A
    private const val TAG_CALIBRATION_ILLUMINANT_2 = 0xC65B
    private const val TAG_PROFILE_NAME = 0xC6F8
    private const val TAG_HUE_SAT_MAP_DIMS = 0xC6F9
    private const val TAG_HUE_SAT_MAP_1 = 0xC6FA
    private const val TAG_HUE_SAT_MAP_2 = 0xC6FB
    private const val TAG_TONE_CURVE = 0xC6FC
    private const val TAG_PROFILE_COPYRIGHT = 0xC6FE
    private const val TAG_FORWARD_MATRIX_1 = 0xC714
    private const val TAG_FORWARD_MATRIX_2 = 0xC715
    private const val TAG_LOOK_TABLE_DIMS = 0xC725
    private const val TAG_LOOK_TABLE = 0xC726
    private const val TAG_HUE_SAT_MAP_ENCODING = 0xC7A3
    private const val TAG_LOOK_TABLE_ENCODING = 0xC7A4
    private const val TAG_BASELINE_EXPOSURE_OFFSET = 0xC7A5


    fun parse(file: File): DcpProfile {
        require(file.length() in 10..MAX_BYTES.toLong())
        return parse(file.readBytes())
    }

    fun parse(bytes: ByteArray): DcpProfile {
        if (bytes.size !in 10..MAX_BYTES) throw DcpFormatException("DCP length is unsupported: ${bytes.size}")

        val magic = String(bytes, 0, 4, Charsets.US_ASCII)
        val little =
            when {
                magic.startsWith("II") -> true
                magic.startsWith("MM") -> false
                else -> throw DcpFormatException("not a DCP (magic=$magic)")
            }

        val ifdOffset =
            if (magic in setOf("IIRC", "MMRC", "MMCR")) {
                8
            } else {
                Reader(bytes, little).u32(4).toInt()
            }

        val reader = Reader(bytes, little)
        if (magic in setOf("IIRC", "MMRC", "MMCR")) {
            require(reader.u32(4) == 8L) { "Unsupported DCP directory offset" }
        } else {
            require(reader.u16(2) == 42) { "Not a TIFF/DCP header" }
        }
        val count = reader.u16(ifdOffset)
        require(count in 1..256)
        reader.require(ifdOffset + 2, count * 12 + 4)
        require(reader.u32(ifdOffset + 2 + count * 12) == 0L) { "Multiple DCP directories are unsupported" }
        var entry = ifdOffset + 2
        val seen = hashSetOf<Int>()

        var profileName: String? = null
        var cameraModel: String? = null
        var copyright: String? = null
        var colorMatrix1: FloatArray? = null
        var colorMatrix2: FloatArray? = null
        var forwardMatrix1: FloatArray? = null
        var forwardMatrix2: FloatArray? = null
        var illuminant1: Int? = null
        var illuminant2: Int? = null
        var hueSatDim: IntArray? = null
        var hueSat1: FloatArray? = null
        var hueSat2: FloatArray? = null
        var lookDim: IntArray? = null
        var lookTable: FloatArray? = null
        var toneCurve: FloatArray? = null
        var baselineExposure: Float? = null
        var baselineOffset: Float? = null
        var hueSatMapEncoding = false
        var lookTableEncoding = false
        var baselineExposureOffset: Float? = null
        var defaultBlackRender: Int? = null
        var groupName: String? = null
        var dynamicRange = 0

        repeat(count) {
            val tag = reader.u16(entry)
            val type = reader.u16(entry + 2)
            val n = reader.u32(entry + 4).toInt()
            require(seen.add(tag)) { "Duplicate DCP tag" }
            val expected =
                when (tag) {
                    TAG_PROFILE_NAME, TAG_CAMERA_MODEL, TAG_PROFILE_COPYRIGHT, 0xC6F4, 0xCD48 -> setOf(2)
                    0xCD47 -> setOf(7)
                    TAG_COLOR_MATRIX_1, TAG_COLOR_MATRIX_2, TAG_FORWARD_MATRIX_1, TAG_FORWARD_MATRIX_2 -> setOf(10)
                    TAG_BASELINE_EXPOSURE, TAG_BASELINE_OFFSET, TAG_BASELINE_EXPOSURE_OFFSET -> setOf(5, 10, 11)
                    TAG_CALIBRATION_ILLUMINANT_1, TAG_CALIBRATION_ILLUMINANT_2 -> setOf(3)
                    TAG_HUE_SAT_MAP_DIMS, TAG_LOOK_TABLE_DIMS, TAG_HUE_SAT_MAP_ENCODING, TAG_LOOK_TABLE_ENCODING, 0xC6FD, 0xC7A6 -> setOf(4)
                    TAG_HUE_SAT_MAP_1, TAG_HUE_SAT_MAP_2, TAG_LOOK_TABLE, TAG_TONE_CURVE -> setOf(11)
                    else -> error("Unsupported DCP tag ${tag.toString(16)}")
                }
            require(type in expected && n in 1..1_000_000) { "Unsupported DCP field" }
            val valueField = entry + 8
            val size = typeSize(type, n)
            if (size < 0) throw DcpFormatException("bad type/count tag=$tag type=$type count=$n")
            val dataOffset = if (size <= 4) valueField else reader.u32(valueField).toInt()
            reader.require(dataOffset, size)

            when (tag) {
                TAG_PROFILE_NAME -> profileName = reader.ascii(dataOffset, n)
                TAG_CAMERA_MODEL -> cameraModel = reader.ascii(dataOffset, n)
                TAG_PROFILE_COPYRIGHT -> copyright = reader.ascii(dataOffset, n)
                TAG_COLOR_MATRIX_1 -> colorMatrix1 = reader.rationals(dataOffset, n)
                TAG_COLOR_MATRIX_2 -> colorMatrix2 = reader.rationals(dataOffset, n)
                TAG_FORWARD_MATRIX_1 -> forwardMatrix1 = reader.rationals(dataOffset, n)
                TAG_FORWARD_MATRIX_2 -> forwardMatrix2 = reader.rationals(dataOffset, n)
                TAG_BASELINE_EXPOSURE -> {
                    require(n == 1)
                    baselineExposure = reader.numbers(type, dataOffset, n).single()
                }
                TAG_BASELINE_OFFSET -> {
                    require(n == 1)
                    baselineOffset = reader.numbers(type, dataOffset, n).single()
                }
                TAG_CALIBRATION_ILLUMINANT_1 -> {
                    require(n == 1)
                    illuminant1 = reader.shorts(dataOffset, n).single()
                }
                TAG_CALIBRATION_ILLUMINANT_2 -> {
                    require(n == 1)
                    illuminant2 = reader.shorts(dataOffset, n).single()
                }
                TAG_HUE_SAT_MAP_DIMS -> hueSatDim = reader.longs(dataOffset, n).map { it.toInt() }.toIntArray()
                TAG_HUE_SAT_MAP_1 -> hueSat1 = reader.floats(dataOffset, n)
                TAG_HUE_SAT_MAP_2 -> hueSat2 = reader.floats(dataOffset, n)
                TAG_LOOK_TABLE_DIMS -> lookDim = reader.longs(dataOffset, n).map { it.toInt() }.toIntArray()
                TAG_LOOK_TABLE -> lookTable = reader.floats(dataOffset, n)
                TAG_TONE_CURVE -> toneCurve = reader.floats(dataOffset, n)
                TAG_HUE_SAT_MAP_ENCODING -> {
                    val encoding = reader.longs(dataOffset, n).single()
                    require(encoding in 0..1)
                    hueSatMapEncoding = encoding == 1L
                }
                TAG_LOOK_TABLE_ENCODING -> {
                    val encoding = reader.longs(dataOffset, n).single()
                    require(encoding in 0..1)
                    lookTableEncoding = encoding == 1L
                }
                TAG_BASELINE_EXPOSURE_OFFSET -> {
                    require(n == 1)
                    baselineExposureOffset = reader.numbers(type, dataOffset, n).single()
                }
                0xC7A6 -> {
                    require(n == 1)
                    val value = reader.longs(dataOffset, n).single()
                    require(value == 1L) { "Automatic DCP black rendering is unsupported" }
                    defaultBlackRender =
                        1
                }
                0xCD48 -> {
                    require(n <= 1024)
                    groupName = reader.ascii(dataOffset, n)
                }
                0xCD47 -> {
                    require(n == 8 && reader.u16(dataOffset) == 1) { "Unsupported DCP dynamic range version" }
                    dynamicRange = reader.u16(dataOffset + 2)
                    if (dynamicRange !=
                        0
                    ) {
                        throw DcpFormatException(
                            "HDR DCP requires a high precision output pipeline (dynamicRange=$dynamicRange)",
                            DcpFormatException.HDR_UNSUPPORTED,
                        )
                    }
                    val hint = reader.floats(dataOffset + 4, 1).single()
                    require(hint.isFinite() && hint >= 0)
                }
            }
            entry += 12
        }

        val name = profileName?.trim().orEmpty()
        if (name.isEmpty()) throw DcpFormatException("missing ProfileName (0xC6F8)")
        val cm1 = colorMatrix1 ?: throw DcpFormatException("missing ColorMatrix1 (0xC621)")
        requireShape("ColorMatrix1", cm1)
        colorMatrix2?.let { requireShape("ColorMatrix2", it) }
        forwardMatrix1?.let { requireShape("ForwardMatrix1", it) }
        forwardMatrix2?.let { requireShape("ForwardMatrix2", it) }

        return DcpProfile(
            profileName = name,
            cameraModel = cameraModel?.trim()?.takeIf { it.isNotEmpty() },
            copyright = copyright?.trim()?.takeIf { it.isNotEmpty() },
            colorMatrix1 = cm1,
            colorMatrix2 = colorMatrix2,
            illuminant1 = illuminant1 ?: 0,
            illuminant2 = illuminant2,
            forwardMatrix1 = forwardMatrix1,
            forwardMatrix2 = forwardMatrix2,
            hueSatMapDim = hueSatDim,
            hueSatMap1 = hueSat1,
            hueSatMap2 = hueSat2,
            lookTableDim = lookDim,
            lookTable = lookTable,
            toneCurve = toneCurve,
            baselineExposure = baselineExposure,
            baselineOffset = baselineOffset,
            hueSatMapEncoding = hueSatMapEncoding,
            lookTableEncoding = lookTableEncoding,
            baselineExposureOffset = baselineExposureOffset,
            defaultBlackRender = defaultBlackRender,
            groupName = groupName,
            dynamicRange = dynamicRange,
        ).also { DcpValidation.validate(it) }
    }

    private fun requireShape(
        name: String,
        matrix: FloatArray,
    ) {
        if (matrix.size == 9) return
        throw DcpFormatException(
            "$name size=${matrix.size}, expected 9",
            if (matrix.size == 12) DcpFormatException.FOUR_CHANNEL_UNSUPPORTED else DcpFormatException.MATRIX_SHAPE_UNSUPPORTED,
        )
    }

    private fun typeSize(
        type: Int,
        count: Int,
    ): Int =
        when (type) {
            1, 2, 6, 7 -> count
            3, 8 -> count * 2
            4, 9, 11 -> count * 4
            5, 10, 12 -> count * 8
            else -> -1
        }

    private class Reader(
        private val b: ByteArray,
        private val little: Boolean,
    ) {
        fun numbers(
            type: Int,
            offset: Int,
            count: Int,
        ): FloatArray =
            when (type) {
                11 -> floats(offset, count)
                5 ->
                    FloatArray(count) { i ->
                        val denominator = u32(offset + i * 8 + 4)
                        require(denominator != 0L)
                        u32(offset + i * 8).toFloat() /
                            denominator.toFloat()
                    }
                else -> rationals(offset, count)
            }

        fun require(
            offset: Int,
            size: Int,
        ) {
            if (offset < 0 || size < 0 || offset.toLong() + size > b.size) {
                throw DcpFormatException("DCP read out of bounds: offset=$offset size=$size total=${b.size}")
            }
        }

        fun u16(offset: Int): Int {
            require(offset, 2)
            return if (little) {
                (b[offset].toInt() and 0xFF) or ((b[offset + 1].toInt() and 0xFF) shl 8)
            } else {
                ((b[offset].toInt() and 0xFF) shl 8) or (b[offset + 1].toInt() and 0xFF)
            }
        }

        fun u32(offset: Int): Long {
            require(offset, 4)
            var v = 0L
            if (little) {
                for (i in 3 downTo 0) v = (v shl 8) or (b[offset + i].toLong() and 0xFF)
            } else {
                for (i in 0..3) v = (v shl 8) or (b[offset + i].toLong() and 0xFF)
            }
            return v
        }

        fun ascii(
            offset: Int,
            count: Int,
        ): String {
            require(offset, count)
            val end = (0 until count).firstOrNull { b[offset + it].toInt() == 0 } ?: count
            return String(b, offset, end, Charsets.UTF_8)
        }

        fun shorts(
            offset: Int,
            count: Int,
        ): IntArray {
            val out = IntArray(count)
            var p = offset
            for (i in 0 until count) {
                out[i] = u16(p)
                p += 2
            }
            return out
        }

        fun longs(
            offset: Int,
            count: Int,
        ): LongArray {
            val out = LongArray(count)
            var p = offset
            for (i in 0 until count) {
                out[i] = u32(p)
                p += 4
            }
            return out
        }

        fun rationals(
            offset: Int,
            count: Int,
        ): FloatArray {
            val out = FloatArray(count)
            var p = offset
            for (i in 0 until count) {
                val num = u32(p).toInt()
                val den = u32(p + 4).toInt()
                require(den != 0) { "Zero DCP rational denominator" }
                out[i] = num.toFloat() / den.toFloat()
                p += 8
            }
            return out
        }

        fun floats(
            offset: Int,
            count: Int,
        ): FloatArray {
            val out = FloatArray(count)
            var p = offset
            for (i in 0 until count) {
                out[i] = Float.fromBits(u32(p).toInt())
                p += 4
            }
            return out
        }
    }
}
