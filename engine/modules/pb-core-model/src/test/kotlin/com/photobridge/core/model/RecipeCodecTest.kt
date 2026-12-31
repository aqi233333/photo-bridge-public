package com.photobridge.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeCodecTest {
    @Test
    fun toneUpdateRoundTripsThroughCanonicalJson() {
        val updated = ToneCodec.update(ToneCodec.update(RecipeDocument.empty(), "exposure", 0.4), "contrast", 10.0)
        val reparsed = RecipeDocument.parse(updated.canonicalJson)
        assertEquals(updated.hash, reparsed.hash)
        val parameters = ToneCodec.read(reparsed)
        assertEquals(0.4, parameters.value("exposure"), 1e-9)
        assertEquals(10.0, parameters.value("contrast"), 1e-9)
    }

    @Test
    fun toneCompileAcceptsUpdatedRecipe() {
        val recipe = ToneCodec.update(RecipeDocument.empty(), "saturation", 1.2)
        assertEquals(1.2, ToneCodec.compile(recipe).value("saturation"), 1e-9)
    }

    @Test
    fun toneCompileRejectsUnknownEnabledNode() {
        val recipe =
            RecipeDocument.parse(
                """{"schema":1,"develop":{},"canvas":{},"presentation":{},"extensions":{},"nodes":[
 {"instanceId":"x","type":"future","nodeSchema":1,"enabled":true,"params":{},"assets":[],"extensions":{}}]}""",
            )
        try {
            ToneCodec.compile(recipe)
            org.junit.Assert.fail("expected rejection")
        } catch (expected: IllegalArgumentException) {
        }
    }

    @Test
    fun updatePreservesUnknownDisabledNodes() {
        val withUnknown =
            RecipeDocument.parse(
                """{"schema":1,"develop":{},"canvas":{},"presentation":{},"extensions":{},"nodes":[
 {"instanceId":"x","type":"future","nodeSchema":1,"enabled":false,"params":{},"assets":[],"extensions":{}}]}""",
            )
        val updated = ToneCodec.update(withUnknown, "exposure", 0.1)
        val types = (updated.root["nodes"] as JsonArray).values.map { ((it as JsonObject)["type"] as JsonString).value }
        assertTrue(types.contains("future"))
        assertTrue(types.contains(ToneCodec.TYPE))
    }
}
