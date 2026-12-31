package com.photobridge.core.model

import java.util.UUID

data class PresetResource(
    val versionId: String,
    val hash: String,
    val format: LutFormat,
)

data class PresetSummary(
    val id: String,
    val name: String,
    val createdAt: Long,
    val supported: Boolean,
    val issue: String? = null,
)

data class PresetPreview(
    val id: String,
    val name: String,
    val strength: Double,
    val document: RecipeDocument,
)

class PresetDocument private constructor(
    val originalJson: String,
    val root: JsonObject,
    val schema: Int,
) {
    val canonicalJson get() = root.canonical()
    val hash get() = contentHash("photobridge.preset.canonical.v1\n" + canonicalJson)
    val supported get() =
        runCatching {
            validate()
            true
        }.getOrDefault(false)

    fun recipe(): RecipeDocument = RecipeDocument.parse(checkNotNull(root["recipe"]).canonical())

    fun resources(): List<PresetResource> =
        (root["resources"] as JsonArray)
            .values
            .map { value ->
                val ref = value as JsonObject
                require(ref.members.keys == setOf("versionId", "hash", "format"))
                val id = (ref["versionId"] as JsonString).value
                require(UUID.fromString(id).toString() == id)
                val hash = (ref["hash"] as JsonString).value
                require(hash.matches(Regex("[0-9a-f]{64}")))
                PresetResource(id, hash, LutFormat.valueOf((ref["format"] as JsonString).value))
            }.also { require(it.map { r -> r.versionId }.distinct().size == it.size) }

    private fun validate() {
        require(schema == CURRENT_SCHEMA && root.members.keys.all { it in ROOT_KEYS })
        require((root["mode"] as JsonString).value == "REPLACE_GLOBAL_STYLE")
        require((root["scope"] as JsonArray).values.map { (it as JsonString).value } == listOf("GLOBAL_TONE", "STYLE_LUTS"))
        require(root["extensions"] is JsonObject)
        val patch = recipe()
        require(
            (patch.root["nodes"] as JsonArray).values.all {
                (it as JsonObject)["type"] == JsonString(ToneCodec.TYPE) ||
                    it["type"] == JsonString(LutCodec.TYPE)
            },
        )
        ToneCodec.compile(LutCodec.toneDocument(patch))
        val refs = resources().associateBy { it.versionId }
        val luts = LutCodec.instances(patch)
        require(refs.keys == luts.map { it.versionId }.toSet() && luts.all { refs[it.versionId]?.hash == it.hash })
    }

    fun apply(
        target: RecipeDocument,
        strength: Double,
    ): RecipeDocument {
        validate()
        require(target.writable && strength.isFinite() && strength in 0.0..1.0)
        val patch = recipe()
        val tone = ToneCodec.read(patch)
        var scaled = patch
        for (spec in ToneCodec.specs) {
            val value =
                if (spec.key ==
                    "monochrome"
                ) {
                    (if (strength >= 0.5) tone.value(spec.key) else 0.0)
                } else {
                    spec.default + (tone.value(spec.key) - spec.default) * strength
                }
            scaled = ToneCodec.update(scaled, spec.key, value.coerceIn(spec.min, spec.max))
        }
        val nativeHsl =
            tone.toNative().copyOfRange(
                ToneParameters.NativeLayout.HSL_START,
                ToneParameters.NativeLayout.HSL_START + ToneParameters.NativeLayout.HSL_COUNT,
            )
        scaled = ToneCodec.updateHsl(scaled, nativeHsl.map { it * strength })
        scaled =
            ToneCodec.updateCurve(
                scaled,
                tone.curve.map { point -> ToneCurvePoint(point.x, point.x + (point.y - point.x) * strength) },
            )
        for (channel in 0 until ToneParameters.NativeLayout.CHANNEL_COUNT) {
            val points = tone.channelCurve(channel)
            if (points != ToneCurve.IDENTITY) {
                scaled =
                    ToneCodec.updateChannelCurve(
                        scaled,
                        channel,
                        points.map { point -> ToneCurvePoint(point.x, point.x + (point.y - point.x) * strength) },
                    )
            }
        }
        for (lut in LutCodec.instances(scaled)) scaled = LutCodec.amount(scaled, lut.instanceId, lut.amount * strength)
        val originalTone =
            (patch.root["nodes"] as JsonArray)
                .values
                .map {
                    it as JsonObject
                }.firstOrNull { it["type"] == JsonString(ToneCodec.TYPE) }
        val adjusted =
            (scaled.root["nodes"] as JsonArray).values.map { value ->
                val node = value as JsonObject
                if (node["type"] == JsonString(ToneCodec.TYPE) &&
                    originalTone != null
                ) {
                    JsonObject(node.members + ("enabled" to checkNotNull(originalTone["enabled"])))
                } else {
                    node
                }
            }
        return replaceStyle(target, adjusted)
    }

    fun bind(resolve: (PresetResource) -> String?): PresetDocument {
        validate()
        val refs = resources()
        val mapping = refs.associate { it.versionId to (resolve(it) ?: it.versionId) }
        val patch = recipe()
        val nodes =
            (patch.root["nodes"] as JsonArray).values.map { value ->
                val node = value as JsonObject
                if (node["type"] != JsonString(LutCodec.TYPE)) {
                    node
                } else {
                    val ref = (node["assets"] as JsonArray).values.single() as JsonObject
                    val old = (ref["versionId"] as JsonString).value
                    JsonObject(
                        node.members +
                            ("assets" to JsonArray(listOf(JsonObject(ref.members + ("versionId" to JsonString(mapping.getValue(old))))))),
                    )
                }
            }
        val rebound = JsonObject(patch.root.members + ("nodes" to JsonArray(nodes)))
        val resources = refs.map { it.copy(versionId = mapping.getValue(it.versionId)) }.distinctBy { it.versionId }
        return parse(JsonObject(root.members + mapOf("recipe" to rebound, "resources" to resourceJson(resources))).canonical())
    }

    companion object {
        const val FORMAT = "photobridge.preset"
        const val CURRENT_SCHEMA = 1
        const val MAX_BYTES = 1024 * 1024
        private val ROOT_KEYS = setOf("format", "schema", "scope", "mode", "recipe", "resources", "extensions")

        fun parse(text: String): PresetDocument {
            require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "Preset exceeds 1 MiB" }
            val parsed = FrozenJson.parse(text) as? JsonObject ?: error("Preset must be an object")
            require((parsed["format"] as? JsonString)?.value == FORMAT) { "Unknown preset format" }
            val schema =
                (parsed["schema"] as? JsonNumber)?.value?.let { runCatching { it.intValueExact() }.getOrNull() }
                    ?: error("Preset schema is required")
            require(schema >= 1) { "Invalid preset schema" }
            if (schema > CURRENT_SCHEMA) return PresetDocument(text, parsed, schema)
            val root = normalizeCurrent(parsed)
            val stored = if (root === parsed) text else root.canonical()
            return PresetDocument(stored, root, CURRENT_SCHEMA)
        }

        private fun normalizeCurrent(root: JsonObject): JsonObject {
            val missing = linkedMapOf<String, JsonValue>()
            if (root["scope"] == null) {
                missing["scope"] =
                    JsonArray(listOf(JsonString("GLOBAL_TONE"), JsonString("STYLE_LUTS")))
            }
            if (root["mode"] == null) missing["mode"] = JsonString("REPLACE_GLOBAL_STYLE")
            if (root["resources"] == null) missing["resources"] = JsonArray(emptyList())
            if (root["extensions"] == null) missing["extensions"] = JsonObject(emptyMap())
            return if (missing.isEmpty()) root else JsonObject(root.members + missing)
        }

        private fun resourceJson(refs: List<PresetResource>) =
            JsonArray(
                refs.map { ref ->
                    JsonObject(
                        mapOf(
                            "versionId" to JsonString(ref.versionId),
                            "hash" to JsonString(ref.hash),
                            "format" to JsonString(ref.format.name),
                        ),
                    )
                },
            )

        private fun isStyleNode(node: JsonValue): Boolean {
            val type = (node as JsonObject)["type"]
            return type == JsonString(ToneCodec.TYPE) || type == JsonString(LutCodec.TYPE)
        }

        private fun replaceStyle(target: RecipeDocument, style: List<JsonValue>): RecipeDocument {
            require(target.writable)
            val retained = (target.root["nodes"] as JsonArray).values.filterNot(::isStyleNode)
            return RecipeDocument.parse(JsonObject(target.root.members + ("nodes" to JsonArray(retained + style))).canonical())
        }

        fun copyStyle(source: RecipeDocument, target: RecipeDocument): RecipeDocument {
            require(source.schemaSupported)
            return replaceStyle(target, (source.root["nodes"] as JsonArray).values.filter(::isStyleNode))
        }

        fun capture(
            document: RecipeDocument,
            assets: List<LutAsset>,
        ): PresetDocument {
            require(document.schemaSupported)
            val nodes = (document.root["nodes"] as JsonArray).values.filter(::isStyleNode)
            val patch = RecipeDocument.parse(JsonObject(RecipeDocument.empty().root.members + ("nodes" to JsonArray(nodes))).canonical())
            val refs =
                LutCodec.instances(patch).distinctBy { it.versionId }.map { lut ->
                    val asset = assets.single { it.versionId == lut.versionId && it.contentHash == lut.hash }
                    PresetResource(lut.versionId, lut.hash, asset.format)
                }
            return parse(
                JsonObject(
                    mapOf(
                        "format" to JsonString(FORMAT),
                        "schema" to JsonNumber(CURRENT_SCHEMA.toString()),
                        "scope" to JsonArray(listOf(JsonString("GLOBAL_TONE"), JsonString("STYLE_LUTS"))),
                        "mode" to JsonString("REPLACE_GLOBAL_STYLE"),
                        "recipe" to patch.root,
                        "resources" to resourceJson(refs),
                        "extensions" to JsonObject(emptyMap()),
                    ),
                ).canonical(),
            ).also { it.validate() }
        }
    }
}
