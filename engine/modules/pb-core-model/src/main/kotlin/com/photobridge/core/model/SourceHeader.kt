package com.photobridge.core.model

data class SourceHeader(
    val width: Int,
    val height: Int,
    val mime: String,
) {
    init {
        require(width > 0 && height > 0 && mime.isNotBlank())
    }
}

object SourceSignatures {
    fun rasterMime(file: java.io.File): String? {
        val bytes = ByteArray(8)
        val size = file.inputStream().use { it.read(bytes) }
        if (size >= 3 && bytes[0] == 0xff.toByte() && bytes[1] == 0xd8.toByte() && bytes[2] == 0xff.toByte()) return "image/jpeg"
        if (size == 8 && bytes.contentEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))) return "image/png"
        return null
    }
}

fun interface SourceHeaderProbe {
    fun probe(file: java.io.File): SourceHeader?
}
