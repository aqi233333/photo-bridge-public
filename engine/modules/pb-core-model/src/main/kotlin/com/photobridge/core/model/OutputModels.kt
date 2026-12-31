package com.photobridge.core.model

import java.net.URI
import java.security.MessageDigest

enum class MetadataPolicy { CAMERA_ONLY, NONE, INCLUDE_GPS }

enum class OutputFormat(
    val mimeType: String,
    val extension: String,
) {
    JPEG("image/jpeg", "jpg"),
    PNG("image/png", "png"),
}

data class ExportSpec(
    val maxSide: Int = 2560,
    val quality: Int = 92,
    val backgroundArgb: Int = -1,
    val metadata: MetadataPolicy = MetadataPolicy.CAMERA_ONLY,
    val format: OutputFormat = OutputFormat.JPEG,
) {
    init {
        require(maxSide == 0 || maxSide in 1..PipelineLimits.MAX_DIMENSION)
        require(quality in 1..100)
        require(backgroundArgb ushr 24 == 255)
        if (format == OutputFormat.PNG) require(quality == 100 && metadata == MetadataPolicy.NONE && backgroundArgb == -1)
    }

    fun json(): String =
        JsonObject(
            mapOf(
                "schema" to
                    JsonNumber(
                        if (format ==
                            OutputFormat.JPEG
                        ) {
                            "1"
                        } else {
                            "2"
                        },
                    ),
                "format" to JsonString(format.name),
                "profile" to JsonString("StandardSrgb8"),
                "maxSide" to JsonNumber(maxSide.toString()),
                "quality" to JsonNumber(quality.toString()),
                "backgroundArgb" to JsonNumber(backgroundArgb.toString()),
                "metadata" to JsonString(metadata.name),
            ) +
                if (format == OutputFormat.PNG) mapOf("alpha" to JsonString("PRESERVE")) else emptyMap(),
        ).canonical()

    companion object {
        fun png(maxSide: Int = 2560) = ExportSpec(maxSide, 100, -1, MetadataPolicy.NONE, OutputFormat.PNG)

        fun parse(text: String): ExportSpec {
            val root = FrozenJson.parse(text) as JsonObject
            val format = OutputFormat.valueOf((root["format"] as JsonString).value)
            require(
                root.members.keys ==
                    setOf("schema", "format", "profile", "maxSide", "quality", "backgroundArgb", "metadata") +
                    if (format == OutputFormat.PNG) setOf("alpha") else emptySet(),
            )
            require((root["schema"] as JsonNumber).value.intValueExact() == if (format == OutputFormat.JPEG) 1 else 2)
            require((root["profile"] as JsonString).value == "StandardSrgb8")
            if (format == OutputFormat.PNG) require(root["alpha"] == JsonString("PRESERVE"))
            return ExportSpec(
                (root["maxSide"] as JsonNumber).value.intValueExact(),
                (root["quality"] as JsonNumber).value.intValueExact(),
                (root["backgroundArgb"] as JsonNumber).value.intValueExact(),
                MetadataPolicy.valueOf((root["metadata"] as JsonString).value),
                format,
            )
        }
    }
}

enum class DestinationKind { LOCAL, MEDIA_STORE, DOCUMENT_TREE }

data class DestinationSpec(
    val kind: DestinationKind,
    val treeUri: String? = null,
) {
    init {
        if (kind ==
            DestinationKind.DOCUMENT_TREE
        ) {
            require(treeUri != null && URI(treeUri).scheme == "content")
        } else {
            require(treeUri == null)
        }
    }

    fun json(): String =
        JsonObject(
            mapOf("schema" to JsonNumber("1"), "kind" to JsonString(kind.name)) +
                if (treeUri == null) emptyMap() else mapOf("treeUri" to JsonString(treeUri)),
        ).canonical()

    companion object {
        fun parse(text: String): DestinationSpec {
            val root = FrozenJson.parse(text) as JsonObject
            require(
                (root["schema"] as JsonNumber).value.intValueExact() == 1 &&
                    root.members.keys.all { it in setOf("schema", "kind", "treeUri") },
            )
            return DestinationSpec(DestinationKind.valueOf((root["kind"] as JsonString).value), (root["treeUri"] as? JsonString)?.value)
        }
    }
}

fun contentHash(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") {
        "%02x".format(it)
    }

data class ArtifactRecord(
    val id: String,
    val renderKey: String,
    val sourceId: String,
    val sourceHash: String,
    val recipeRevisionId: String,
    val spec: ExportSpec,
    val engineProfile: String,
    val state: String,
    val hash: String?,
    val bytes: Long?,
    val width: Int?,
    val height: Int?,
    val actualJson: String?,
)

data class PublicationRecord(
    val id: String,
    val artifactId: String,
    val requestId: String,
    val destination: DestinationSpec,
    val state: String,
    val uri: String?,
    val writeApproved: Boolean,
)

data class OutputRegistration(
    val requestId: String,
    val artifactId: String,
    val renderJobId: String?,
)

interface PersistentJobHandler {
    val kind: JobKind

    fun recover() {}

    fun run(job: ClaimedJob)

    fun onBlocked(
        job: ClaimedJob,
        reason: JobBlocked,
    ) {}
}

class JobBlocked(
    val state: JobState,
    val code: String,
    val conditionStamp: Long? = null,
) : Exception(code) {
    init {
        require(state in setOf(JobState.WAITING_INPUT, JobState.WAITING_RESOURCE, JobState.WAITING_DEVICE, JobState.NEEDS_CONFIRMATION))
    }
}

class JobRejected(
    val code: String,
) : Exception(code)
