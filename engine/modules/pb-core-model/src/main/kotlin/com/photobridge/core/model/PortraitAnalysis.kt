package com.photobridge.core.model

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.Collections
import java.util.UUID

data class PortraitFace(
    val id: String,
    val mesh: FaceMesh,
) {
    init {
        require(UUID.fromString(id).toString() == id)
    }
}

class PortraitAnalysisData(
    val sourceHash: String,
    val developHash: String,
    val baseProfile: String,
    val baseWidth: Int,
    val baseHeight: Int,
    val faceProfile: String,
    val faceWidth: Int,
    val faceHeight: Int,
    faces: List<PortraitFace>,
    val segmentation: ColorMatchSegmentation,
    val geometry: String = "EXIF_BASE_V1",
) {
    val faces: List<PortraitFace> = Collections.unmodifiableList(faces.toList())

    init {
        require(listOf(sourceHash, developHash).all { it.matches(Regex("[0-9a-f]{64}")) })
        require(baseProfile.length in 1..4096 && faceProfile.length in 1..512 && geometry == "EXIF_BASE_V1")
        require(
            baseWidth in 1..PipelineLimits.MAX_DIMENSION &&
                baseHeight in 1..PipelineLimits.MAX_DIMENSION &&
                faceWidth in 1..512 &&
                faceHeight in 1..512,
        )
        require(faces.size <= 8 && faces.map { it.id }.distinct().size == faces.size)
        require(segmentation.width == 256 && segmentation.height == 256)
    }
}

data class PortraitAnalysisAsset(
    val versionId: String,
    val name: String,
    val hash: String,
) {
    init {
        require(
            UUID.fromString(versionId).toString() == versionId &&
                name.isNotBlank() &&
                name.length <= 200 &&
                hash.matches(Regex("[0-9a-f]{64}")),
        )
    }
}

object PortraitAnalysisIdentity {
    fun developHash(document: RecipeDocument): String {
        require(document.schemaSupported)
        val develop = document.root["develop"] as JsonObject
        require(develop.members.keys.all { it == "raw" })
        RawDevelopCodec.read(document)
        val raw = develop["raw"] as? JsonObject
        val profile = raw?.get("profile") as? JsonObject
        val portable =
            if (profile == null) {
                develop
            } else {
                JsonObject(
                    develop.members + (
                        "raw" to
                            JsonObject(
                                checkNotNull(raw).members +
                                    ("profile" to JsonObject(profile.members - filterKeys)),
                            )
                    ),
                )
            }
        return contentHash("photobridge.portrait.develop.content.v1\n" + portable.canonical())
    }

    private val filterKeys = setOf("versionId", "name")
}

interface PortraitAnalysisAssetPort {
    fun install(
        name: String,
        data: PortraitAnalysisData,
        isCurrent: () -> Boolean,
    ): PortraitAnalysisAsset

    fun resolve(
        versionId: String,
        expectedHash: String,
        isCurrent: () -> Boolean,
    ): PortraitAnalysisData
}

object PortraitAnalysisPacket {
    const val MAX_BYTES = 256 * 1024

    fun encode(data: PortraitAnalysisData): ByteArray =
        ByteArrayOutputStream().use { bytes ->
            DataOutputStream(bytes).use { out ->
                out.writeBytes("PBPA0001")
                out.writeBytes(data.sourceHash)
                out.writeBytes(data.developHash)
                out.writeUTF(data.geometry)
                out.writeUTF(data.baseProfile)
                out.writeInt(data.baseWidth)
                out.writeInt(data.baseHeight)
                out.writeUTF(data.faceProfile)
                out.writeInt(data.faceWidth)
                out.writeInt(data.faceHeight)
                out.writeInt(data.faces.size)
                data.faces.forEach { face ->
                    out.writeUTF(face.id)
                    face.mesh.copyCoordinates().forEach(out::writeFloat)
                }
                out.writeUTF(data.segmentation.profileId)
                out.writeInt(256)
                out.writeInt(256)
                out.write(data.segmentation.copyClasses())
            }
            bytes.toByteArray().also { require(it.size <= MAX_BYTES) }
        }

    fun decode(bytes: ByteArray): PortraitAnalysisData {
        require(bytes.size in 1..MAX_BYTES)
        return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            fun ascii(n: Int) = ByteArray(n).also(input::readFully).toString(Charsets.US_ASCII)
            require(ascii(8) == "PBPA0001")
            val source = ascii(64)
            val develop = ascii(64)
            val geometry = input.readUTF()
            val base = input.readUTF()
            val baseWidth = input.readInt()
            val baseHeight = input.readInt()
            val profile = input.readUTF()
            val faceWidth = input.readInt()
            val faceHeight = input.readInt()
            val count = input.readInt()
            require(count in 0..8)
            val faces = List(count) { PortraitFace(input.readUTF(), FaceMesh(FloatArray(478 * 3) { input.readFloat() })) }
            val segmentationProfile = input.readUTF()
            val w = input.readInt()
            val h = input.readInt()
            require(w == 256 && h == 256)
            val classes = ByteArray(256 * 256).also(input::readFully)
            require(input.read() == -1)
            PortraitAnalysisData(
                source,
                develop,
                base,
                baseWidth,
                baseHeight,
                profile,
                faceWidth,
                faceHeight,
                faces,
                ColorMatchSegmentation(segmentationProfile, w, h, classes),
                geometry,
            )
        }
    }
}
