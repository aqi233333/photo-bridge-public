package com.photobridge.core.model

import java.security.MessageDigest
import java.util.Collections

data class FaceAnalysisKey(
    val sourceRevision: String,
    val developHash: String,
    val geometry: String = "EXIF_BASE_V1",
) {
    init {
        require(sourceRevision.matches(Regex("[A-Za-z0-9:._-]{1,256}")))
        require(developHash.matches(Regex("[0-9a-f]{64}")) && geometry == "EXIF_BASE_V1")
    }

    val digest: String get() =
        MessageDigest
            .getInstance("SHA-256")
            .digest("photobridge.face.key.v1\n$sourceRevision\n$developHash\n$geometry".toByteArray())
            .joinToString("") { "%02x".format(it) }
}

class FaceMesh(
    coordinates: FloatArray,
) {
    private val values = coordinates.copyOf()

    init {
        require(values.size == POINTS * 3 && values.all { it.isFinite() && kotlin.math.abs(it) <= 16f })
    }

    fun copyCoordinates() = values.copyOf()

    companion object {
        const val POINTS = 478
    }
}

class FaceAnalysisResult(
    val key: FaceAnalysisKey,
    val profile: String,
    val width: Int,
    val height: Int,
    faces: List<FaceMesh>,
) {
    val faces: List<FaceMesh> = Collections.unmodifiableList(faces.toList())

    init {
        require(profile.isNotBlank() && profile.length <= 512 && width in 1..512 && height in 1..512 && faces.size <= 8)
    }
}

enum class FaceAnalysisStatus { IDLE, RUNNING, NO_FACE, DETECTED, FAILED, CANCELLED }

data class FaceAnalysisState(
    val status: FaceAnalysisStatus = FaceAnalysisStatus.IDLE,
    val result: FaceAnalysisResult? = null,
    val errorCode: String? = null,
) {
    init {
        require((status in setOf(FaceAnalysisStatus.NO_FACE, FaceAnalysisStatus.DETECTED)) == (result != null))
        if (status == FaceAnalysisStatus.NO_FACE) require(result!!.faces.isEmpty())
        if (status == FaceAnalysisStatus.DETECTED) require(result!!.faces.isNotEmpty())
        require((status == FaceAnalysisStatus.FAILED) == (errorCode != null))
    }
}
