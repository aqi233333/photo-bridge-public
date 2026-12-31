package com.photobridge.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PresetLoaderTest {
    private val legacyToneRecipe =
        """
        {
          "schema": 1,
          "develop": {},
          "nodes": [{
            "instanceId": "global.tone",
            "type": "photobridge.legacy.global.v1",
            "nodeSchema": 1,
            "enabled": true,
            "params": {"exposure": 1.25},
            "assets": [],
            "extensions": {}
          }],
          "canvas": {},
          "presentation": {},
          "extensions": {}
        }
        """.trimIndent()

    private fun preset(
        recipe: String = legacyToneRecipe,
        schema: Int = 1,
        extra: String = "",
    ): String =
        """
        {
          "format": "photobridge.preset",
          "schema": $schema,
          "scope": ["GLOBAL_TONE", "STYLE_LUTS"],
          "mode": "REPLACE_GLOBAL_STYLE",
          "recipe": $recipe,
          "resources": [],
          "extensions": {"name": "Legacy", "createdAt": 1, "appVersion": "0.4.0"$extra}
        }
        """.trimIndent()

    @Test
    fun capturedPresetRoundTripsAndKeepsMetadata() {
        val captured = PresetDocument.capture(RecipeDocument.empty(), emptyList())
        val withExtensions =
            PresetDocument.parse(
                JsonObject(
                    captured.root.members +
                        ("extensions" to JsonObject(mapOf("name" to JsonString("旧预设"), "appVersion" to JsonString("0.4.0")))),
                ).canonical(),
            )
        val result = PresetLoader.load(withExtensions.originalJson)
        assertTrue(result is PresetLoadResult.Loaded)
        val loaded = (result as PresetLoadResult.Loaded).document
        assertTrue(loaded.supported)
        assertEquals("旧预设", (loaded.root["extensions"] as JsonObject)["name"].let { (it as JsonString).value })
    }

    @Test
    fun legacyToneMissingNewerParametersUsesDefaults() {
        val result = PresetLoader.load(preset())
        assertTrue(result is PresetLoadResult.Loaded)
        val document = (result as PresetLoadResult.Loaded).document
        val tone = ToneCodec.read(document.recipe())
        assertEquals(1.25, tone.value("exposure"), 1e-9)
        assertEquals(1.0, tone.value("whitePoint"), 1e-9)
        assertEquals(0.0, tone.value("fade"), 1e-9)
        assertEquals(ToneCurve.IDENTITY, tone.curve)
        val applied = document.apply(RecipeDocument.empty(), 1.0)
        assertEquals(1.25, ToneCodec.read(applied).value("exposure"), 1e-9)
    }

    @Test
    fun legacyPresetMissingOptionalWrapperFieldsIsNormalized() {
        val text =
            """
            {
              "format": "photobridge.preset",
              "schema": 1,
              "recipe": $legacyToneRecipe
            }
            """.trimIndent()
        val result = PresetLoader.load(text)
        assertTrue(result is PresetLoadResult.Loaded)
        val document = (result as PresetLoadResult.Loaded).document
        assertTrue(document.supported)
        assertTrue(document.root["scope"] is JsonArray)
        assertEquals("REPLACE_GLOBAL_STYLE", (document.root["mode"] as JsonString).value)
        assertTrue(document.root["resources"] is JsonArray)
        assertTrue(document.root["extensions"] is JsonObject)
        assertTrue(PresetLoader.load(document.originalJson) is PresetLoadResult.Loaded)
    }

    @Test
    fun futureSchemaIsUnsupportedButStillDescribed() {
        val future =
            JsonObject(
                PresetDocument.capture(RecipeDocument.empty(), emptyList()).root.members +
                    ("schema" to JsonNumber("2")),
            ).canonical()
        val result = PresetLoader.load(future)
        assertTrue(result is PresetLoadResult.Unsupported)
        val unsupported = result as PresetLoadResult.Unsupported
        assertTrue(unsupported.reason.contains("schema 2"))
        assertEquals(2, unsupported.document?.schema)
        assertFalse(unsupported.document!!.supported)
    }

    @Test
    fun corruptAndUnsupportedPresetFilesReturnReasons() {
        assertTrue(PresetLoader.load("{not json") is PresetLoadResult.Invalid)
        assertTrue(PresetLoader.load("[]") is PresetLoadResult.Invalid)
        assertTrue(PresetLoader.load(preset().replace("photobridge.preset", "other.preset")) is PresetLoadResult.Invalid)
        assertTrue(PresetLoader.load(preset().replace("\"schema\": 1", "\"schema\": 0")) is PresetLoadResult.Invalid)
        assertTrue(PresetLoader.load(preset().replace("\"recipe\":", "\"unexpected\": 1, \"recipe\":")) is PresetLoadResult.Invalid)
        assertTrue(PresetLoader.load(preset().replace("\"exposure\": 1.25", "\"unknownKnob\": 1.25")) is PresetLoadResult.Invalid)
    }
}
