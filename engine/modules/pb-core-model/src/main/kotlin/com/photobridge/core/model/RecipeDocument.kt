package com.photobridge.core.model

import java.security.MessageDigest

class RecipeDocument private constructor(
    val originalJson: String,
    val root: JsonObject,
    val schema: Int,
    private val immutableMark: Boolean = false,
) {
    val schemaSupported get() = schema <= CURRENT_SCHEMA

    val immutable get() = immutableMark

    val writable get() = schemaSupported && !immutable

    val readOnly get() = !writable

    fun asReadOnly() = if (immutable) this else RecipeDocument(originalJson, root, schema, true)

    val canonicalJson: String by lazy { root.canonical() }
    val hash: String by lazy {
        MessageDigest
            .getInstance("SHA-256")
            .digest(("photobridge.recipe.canonical.v1\n" + canonicalJson).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    fun enabledNodeTypes(): List<String> {
        val nodes = root["nodes"] as? JsonArray ?: return emptyList()
        return nodes.values.mapNotNull { node ->
            if ((node as? JsonObject)?.let { (it["enabled"] as? JsonBoolean)?.value } !=
                true
            ) {
                null
            } else {
                ((node["type"] as? JsonString)?.value)
            }
        }
    }

    companion object {
        const val CURRENT_SCHEMA = 1

        fun empty(): RecipeDocument = parse("""{"schema":1,"develop":{},"nodes":[],"canvas":{},"presentation":{},"extensions":{}}""")

        fun parse(text: String): RecipeDocument {
            val root = FrozenJson.parse(text) as? JsonObject ?: error("Recipe must be an object")
            val schema = (root["schema"] as? JsonNumber)?.value?.intValueExact() ?: error("Recipe schema is required")
            require(schema >= 1)
            if (schema == CURRENT_SCHEMA) {
                for (key in listOf(
                    "develop",
                    "canvas",
                    "presentation",
                    "extensions",
                )) {
                    require(root[key] is JsonObject) { "Missing $key object" }
                }
                val nodes = (root["nodes"] as? JsonArray)?.values ?: error("Missing nodes array")
                val ids = hashSetOf<String>()
                for (value in nodes) {
                    val node = value as? JsonObject ?: error("Invalid node")
                    val id = (node["instanceId"] as? JsonString)?.value ?: error("Missing instanceId")
                    require(id.isNotBlank() && ids.add(id)) { "Duplicate/empty instanceId" }
                    require((node["type"] as? JsonString)?.value?.isNotBlank() == true)
                    require((node["nodeSchema"] as? JsonNumber)?.value?.intValueExact()?.let { it >= 1 } == true)
                    require(
                        node["enabled"] is JsonBoolean &&
                            node["params"] is JsonObject &&
                            node["assets"] is JsonArray &&
                            node["extensions"] is JsonObject,
                    )
                }
            }
            return RecipeDocument(text, root, schema)
        }
    }
}

data class RecipeHead(
    val photoId: String,
    val revisionId: String,
    val version: Long,
    val savedSequence: Long,
    val document: RecipeDocument,
)

sealed interface SaveResult {
    data class Saved(
        val head: RecipeHead,
    ) : SaveResult

    data class Conflict(
        val branchRevisionId: String,
        val current: RecipeHead,
    ) : SaveResult

    data class Stale(
        val current: RecipeHead,
    ) : SaveResult
}
