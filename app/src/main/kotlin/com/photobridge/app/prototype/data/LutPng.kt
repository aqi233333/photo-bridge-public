package com.photobridge.app.prototype.data

import android.graphics.BitmapFactory
import com.photobridge.core.model.CubeLut
import com.photobridge.core.model.LutFormat

object LutPng {

    private val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    fun isPng(bytes: ByteArray): Boolean =
        bytes.size >= signature.size && signature.indices.all { bytes[it] == signature[it] }

    fun decode(bytes: ByteArray): Pair<CubeLut, LutFormat> {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        val tiled = width == height && width % 8 == 0 && width / 8 in 2..64
        val strip = height in 2..65 && width == height * height
        require(tiled || strip) { "不支持的 LUT PNG 布局：${width}×$height" }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("无法解码 LUT PNG")
        try {
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            fun put(x: Int, y: Int, samples: FloatArray, at: Int) {
                val p = pixels[y * width + x]
                samples[at] = ((p shr 16) and 0xff) / 255f
                samples[at + 1] = ((p shr 8) and 0xff) / 255f
                samples[at + 2] = (p and 0xff) / 255f
            }
            if (tiled) {
                val n = width / 8
                val samples = FloatArray(n * n * n * 3)
                var out = 0
                for (b in 0 until n) {
                    val x0 = (b % 8) * n
                    val y0 = (b / 8) * n
                    for (g in 0 until n) {
                        for (r in 0 until n) {
                            put(x0 + r, y0 + g, samples, out)
                            out += 3
                        }
                    }
                }
                return CubeLut.fromSamples(n, samples) to LutFormat.IMAGE_TILED
            }
            val n = height
            val samples = FloatArray(n * n * n * 3)
            var out = 0
            for (b in 0 until n) {
                for (g in 0 until n) {
                    for (r in 0 until n) {
                        put(b * n + r, g, samples, out)
                        out += 3
                    }
                }
            }
            return CubeLut.fromSamples(n, samples) to LutFormat.IMAGE_STRIP
        } finally {
            bitmap.recycle()
        }
    }
}
