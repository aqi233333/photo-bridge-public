package com.photobridge.core.model

import java.util.UUID

data class LutInstance(
    val instanceId: String,
    val versionId: String,
    val hash: String,
    val amount: Double,
    val enabled: Boolean,
)

object LutCodec {
    const val TYPE = "photobridge.style.cube.srgb8.v1"
    const val BUILTIN_INSTANCE = "style.builtin.filter"
    const val USER_INSTANCE = "style.user.lut"

    private fun nodes(document: RecipeDocument): List<JsonObject> {
        require(document.schemaSupported)
        return (document.root["nodes"] as JsonArray).values.map { it as JsonObject }
    }

    fun instances(document: RecipeDocument): List<LutInstance> =
        nodes(document)
            .filter { (it["type"] as JsonString).value == TYPE }
            .map { node ->
                require((node["nodeSchema"] as JsonNumber).value.intValueExact() == 1)
                require(
                    node.members.keys.all { it in setOf("instanceId", "type", "nodeSchema", "enabled", "params", "assets", "extensions") },
                )
                val params = node["params"] as JsonObject
                require(params.members.keys == setOf("amount"))
                val amount = (params["amount"] as JsonNumber).value.toDouble()
                require(amount.isFinite() && amount in 0.0..1.0)
                val ref = (node["assets"] as JsonArray).values.single() as JsonObject
                require(ref.members.keys == setOf("versionId", "hash", "kind", "inputDomain", "outputDomain", "interpolation"))

                fun value(key: String) = (ref[key] as JsonString).value
                require(
                    value("kind") == "LUT" &&
                        value("inputDomain") == "sRGB8" &&
                        value("outputDomain") == "sRGB8" &&
                        value("interpolation") == "trilinear",
                )
                val version = value("versionId")
                require(UUID.fromString(version).toString() == version)
                val hash = value("hash")
                require(hash.matches(Regex("[0-9a-f]{64}")))
                LutInstance((node["instanceId"] as JsonString).value, version, hash, amount, (node["enabled"] as JsonBoolean).value)
            }.also { require(it.size <= 8) { "At most eight LUT instances are supported" } }

    fun toneDocument(document: RecipeDocument): RecipeDocument {
        instances(document)
        return replace(document, nodes(document).filter { (it["type"] as JsonString).value != TYPE })
    }

    fun add(
        document: RecipeDocument,
        asset: LutAsset,
    ): RecipeDocument {
        val entries = nodes(document).toMutableList()
        val ref =
            JsonObject(
                mapOf(
                    "versionId" to JsonString(asset.versionId),
                    "hash" to JsonString(asset.contentHash),
                    "kind" to JsonString("LUT"),
                    "inputDomain" to JsonString("sRGB8"),
                    "outputDomain" to JsonString("sRGB8"),
                    "interpolation" to JsonString("trilinear"),
                ),
            )
        entries +=
            JsonObject(
                mapOf(
                    "instanceId" to JsonString(UUID.randomUUID().toString()),
                    "type" to JsonString(TYPE),
                    "nodeSchema" to JsonNumber("1"),
                    "enabled" to JsonBoolean(true),
                    "params" to JsonObject(mapOf("amount" to JsonNumber("1"))),
                    "assets" to JsonArray(listOf(ref)),
                    "extensions" to JsonObject(emptyMap()),
                ),
            )
        return replace(document, entries).also { instances(it) }
    }

    fun amount(
        document: RecipeDocument,
        id: String,
        amount: Double,
    ): RecipeDocument {
        require(amount.isFinite() && amount in 0.0..1.0)
        return edit(document, id) { JsonObject(it.members + ("params" to JsonObject(mapOf("amount" to JsonNumber(amount.toString()))))) }
    }

    fun selectedBuiltinId(document: RecipeDocument): String? =
        nodes(document)
            .firstOrNull {
                (it["instanceId"] as JsonString).value == BUILTIN_INSTANCE && (it["type"] as JsonString).value == TYPE
            }?.let { ((it["extensions"] as JsonObject)["builtinFilterId"] as? JsonString)?.value }

    fun selectBuiltin(
        document: RecipeDocument,
        asset: LutAsset?,
        filterId: String?,
    ): RecipeDocument {
        require((asset == null) == (filterId == null))
        val old = instances(document).firstOrNull { it.instanceId == BUILTIN_INSTANCE }
        if (asset == null) return if (old == null) document else remove(document, BUILTIN_INSTANCE)
        require(!filterId.isNullOrBlank())
        val template = nodes(add(RecipeDocument.empty(), asset)).single()
        val previous = nodes(document).firstOrNull { (it["instanceId"] as JsonString).value == BUILTIN_INSTANCE }
        val extensions = (previous?.get("extensions") as? JsonObject)?.members ?: emptyMap()
        val selected =
            JsonObject(
                template.members +
                    mapOf(
                        "instanceId" to JsonString(BUILTIN_INSTANCE),
                        "params" to JsonObject(mapOf("amount" to JsonNumber((old?.amount ?: 1.0).toString()))),
                        "extensions" to JsonObject(extensions + ("builtinFilterId" to JsonString(filterId))),
                    ),
            )
        val entries = nodes(document).toMutableList()
        if (old ==
            null
        ) {
            entries += selected
        } else {
            entries[entries.indexOfFirst { (it["instanceId"] as JsonString).value == BUILTIN_INSTANCE }] = selected
        }
        return replace(document, entries).also { instances(it) }
    }

    fun selectUserLut(
        document: RecipeDocument,
        asset: LutAsset?,
    ): RecipeDocument {
        val old = instances(document).firstOrNull { it.instanceId == USER_INSTANCE }
        if (asset == null) return if (old == null) document else remove(document, USER_INSTANCE)
        val template = nodes(add(RecipeDocument.empty(), asset)).single()
        val selected =
            JsonObject(
                template.members +
                    mapOf(
                        "instanceId" to JsonString(USER_INSTANCE),
                        "params" to JsonObject(mapOf("amount" to JsonNumber((old?.amount ?: 1.0).toString()))),
                        "extensions" to JsonObject(emptyMap()),
                    ),
            )
        val entries = nodes(document).toMutableList()
        val index = entries.indexOfFirst { (it["instanceId"] as JsonString).value == USER_INSTANCE }
        if (index < 0) entries += selected else entries[index] = selected
        return replace(document, entries).also { instances(it) }
    }

    fun enable(
        document: RecipeDocument,
        id: String,
        enabled: Boolean,
    ) = edit(document, id) {
        JsonObject(
            it.members + ("enabled" to JsonBoolean(enabled)),
        )
    }

    fun remove(
        document: RecipeDocument,
        id: String,
    ): RecipeDocument {
        require(instances(document).any { it.instanceId == id })
        return replace(document, nodes(document).filter { (it["instanceId"] as JsonString).value != id })
    }

    fun move(
        document: RecipeDocument,
        id: String,
        delta: Int,
    ): RecipeDocument {
        require(delta == -1 || delta == 1)
        val entries = nodes(document).toMutableList()
        val order = instances(document).map { it.instanceId }
        val from = order.indexOf(id)
        require(from >= 0)
        val to = from + delta
        if (to !in order.indices) return document
        val a = entries.indexOfFirst { (it["instanceId"] as JsonString).value == id }
        val b = entries.indexOfFirst { (it["instanceId"] as JsonString).value == order[to] }
        val item = entries[a]
        entries[a] = entries[b]
        entries[b] = item
        return replace(document, entries)
    }

    private fun edit(
        document: RecipeDocument,
        id: String,
        update: (JsonObject) -> JsonObject,
    ): RecipeDocument {
        require(instances(document).any { it.instanceId == id })
        return replace(document, nodes(document).map { if ((it["instanceId"] as JsonString).value == id) update(it) else it })
    }

    private fun replace(
        document: RecipeDocument,
        entries: List<JsonObject>,
    ) = RecipeDocument.parse(
        JsonObject(
            document.root.members + ("nodes" to JsonArray(entries)),
        ).canonical(),
    )
}
