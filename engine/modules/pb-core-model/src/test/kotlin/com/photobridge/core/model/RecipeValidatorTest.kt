package com.photobridge.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeValidatorTest {
    private fun recipe(vararg nodes: String) =
        RecipeDocument.parse(
            """{"schema":1,"develop":{},"canvas":{},"presentation":{},"extensions":{},"nodes":[${nodes.joinToString(",")}]}""",
        )

    private fun node(
        type: String,
        enabled: Boolean = true,
        id: String = type,
    ) = """{"instanceId":"$id","type":"$type","nodeSchema":1,"enabled":$enabled,"params":{},"assets":[],"extensions":{}}"""

    @Test
    fun duplicateToneNodesAreRejected() {
        val issues =
            RecipeValidator.validate(
                recipe(
                    node(ToneCodec.TYPE, id = "tone-1"),
                    node(ToneCodec.TYPE, id = "tone-2"),
                ),
            )
        assertEquals(listOf(RecipeValidator.NODE_DUPLICATE), issues.map { it.code })
        assertEquals("tone-2", issues.single().nodeId)
    }

    @Test
    fun unknownEnabledNodeIsRejectedButUnknownDisabledNodeIsAllowed() {
        val enabled = RecipeValidator.validate(recipe(node("future.kind")))
        assertEquals(listOf(RecipeValidator.NODE_UNSUPPORTED), enabled.map { it.code })
        assertTrue(RecipeValidator.validate(recipe(node("future.kind", enabled = false))).isEmpty())
    }

    @Test
    fun emptyRecipeHasNoIssues() {
        assertTrue(RecipeValidator.validate(RecipeDocument.empty()).isEmpty())
    }
}
