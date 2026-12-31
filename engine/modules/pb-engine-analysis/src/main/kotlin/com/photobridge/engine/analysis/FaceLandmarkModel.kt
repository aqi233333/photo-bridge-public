package com.photobridge.engine.analysis

import com.photobridge.core.render.RenderLimit
import java.io.FileNotFoundException
import java.io.InputStream
import java.security.MessageDigest

object FaceLandmarkModel {
    const val ASSET = "portrait-analysis/face_landmarker.task"
    const val HASH = "64184e229b263107bc2b804c6625db1341ff2bb731874b0bcc2fe6544e0bc9ff"
    const val PROFILE = "face478;sha256=$HASH;mediapipe-1.1.1-cpu-image;max8-conf0.5;exif-base-jpeg95-max512-v1"

    fun verify(open: () -> InputStream) {
        val digest = MessageDigest.getInstance("SHA-256")
        var length = 0L
        try {
            open().use { input ->
                val buffer = ByteArray(65536)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    length += count
                    if (length > 8 * 1024 * 1024) throw RenderLimit("FACE_MODEL_INTEGRITY_FAILED", "Face model size invalid")
                    digest.update(buffer, 0, count)
                }
            }
        } catch (_: FileNotFoundException) {
            throw RenderLimit("FACE_MODEL_MISSING", "Face model unavailable")
        }
        if (length != 3_758_596L || digest.digest().joinToString("") { "%02x".format(it) } != HASH) {
            throw RenderLimit("FACE_MODEL_INTEGRITY_FAILED", "Face model hash invalid")
        }
    }
}
