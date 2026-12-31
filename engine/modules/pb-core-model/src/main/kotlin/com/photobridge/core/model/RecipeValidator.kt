package com.photobridge.core.model

data class RecipeIssue(
    val code: String,
    val nodeId: String?,
    val message: String,
)

object RecipeValidator {
    const val NODE_DUPLICATE = "RECIPE_NODE_DUPLICATE"
    const val NODE_UNSUPPORTED = "RECIPE_NODE_UNSUPPORTED"

    private val knownTypes =
        setOf(
            ToneCodec.TYPE,
            LutCodec.TYPE,
            PortraitCodec.TYPE,
            PortraitShapeCodec.TYPE,
        )

    fun validate(document: RecipeDocument): List<RecipeIssue> {
        require(document.schemaSupported) { "Future recipe schema is unsupported" }
        val nodes = (document.root["nodes"] as JsonArray).values.map { it as JsonObject }

        fun typeOf(node: JsonObject) = (node["type"] as? JsonString)?.value

        fun idOf(node: JsonObject) = (node["instanceId"] as? JsonString)?.value

        fun enabledOf(node: JsonObject) = (node["enabled"] as? JsonBoolean)?.value == true
        val issues = mutableListOf<RecipeIssue>()
        val toneNodes = nodes.filter { typeOf(it) == ToneCodec.TYPE }
        toneNodes.drop(1).forEach { issues += RecipeIssue(NODE_DUPLICATE, idOf(it), "影调节点只能有一个") }
        nodes.filter { enabledOf(it) && typeOf(it) !in knownTypes }.forEach {
            issues += RecipeIssue(NODE_UNSUPPORTED, idOf(it), "启用了当前版本不认识的节点：${typeOf(it)}")
        }
        return issues
    }

    fun firstIssue(document: RecipeDocument): RecipeIssue? = validate(document).firstOrNull()
}
