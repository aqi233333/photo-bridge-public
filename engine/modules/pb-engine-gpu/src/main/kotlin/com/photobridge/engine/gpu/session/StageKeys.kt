package com.photobridge.engine.gpu.session

import java.security.MessageDigest

internal data class StageKey(
    val stageId: String,
    val algorithmVersion: String,
    val digest: String,
)

internal object StageKeys {
    fun of(
        stageId: String,
        algorithmVersion: String,
        vararg parts: Any?,
    ): StageKey {
        val text = parts.joinToString("\u0000") { it?.toString() ?: "-" }
        return StageKey(stageId, algorithmVersion, sha256(text))
    }

    fun sha256(text: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return buildString(bytes.size * 2) {
            for (byte in bytes) append("%02x".format(byte.toInt() and 0xFF))
        }
    }
}
