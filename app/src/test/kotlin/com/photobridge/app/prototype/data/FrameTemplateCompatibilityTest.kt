package com.photobridge.app.prototype.data

import com.photobridge.app.prototype.domain.FrameTemplate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FrameTemplateCompatibilityTest {
    @Test
    fun removedVivoFramesAreNotOffered() {
        val names = FrameTemplate.entries.map { it.name }
        assertFalse("ROUNDED_GOLD" in names)
        assertFalse("VIVO" in names)
    }

    @Test
    fun legacyGoldWatermarkIsDisabledInsteadOfFallingBackToText() {
        val legacy = JSONObject()
            .put("enabled", true)
            .put("text", "PHOTO BRIDGE")
            .put("template", "ROUNDED_GOLD")
            .put("adjustments", JSONObject().put("ROUNDED_GOLD", JSONObject().put("FONT_SIZE", 12)))

        val watermark = parseStoredWatermark(legacy)

        assertFalse(watermark.enabled)
        assertNull(watermark.template)
        assertTrue(watermark.adjustments.isEmpty())
    }

    @Test
    fun legacyVivoWatermarkIsDisabled() {
        val legacy = JSONObject().put("enabled", true).put("template", "VIVO")

        val watermark = parseStoredWatermark(legacy)

        assertFalse(watermark.enabled)
        assertNull(watermark.template)
    }

    @Test
    fun knownTemplateKeepsSettingsAndIgnoresRemovedEntries() {
        val stored = JSONObject()
            .put("enabled", true)
            .put("text", "PHOTO BRIDGE")
            .put("template", "FOOTER")
            .put(
                "adjustments",
                JSONObject()
                    .put("FOOTER", JSONObject().put("FONT_SIZE", 20))
                    .put("ROUNDED_GOLD", JSONObject().put("FONT_SIZE", 30)),
            )

        val watermark = parseStoredWatermark(stored)

        assertTrue(watermark.enabled)
        assertEquals(FrameTemplate.FOOTER, watermark.template)
        assertEquals(20, watermark.settings?.fontSize)
        assertEquals(setOf(FrameTemplate.FOOTER), watermark.adjustments.keys)
    }

    @Test
    fun plainTextWatermarkRemainsEnabled() {
        val stored = JSONObject().put("enabled", true).put("text", "SIGNATURE").put("template", JSONObject.NULL)

        val watermark = parseStoredWatermark(stored)

        assertTrue(watermark.enabled)
        assertNull(watermark.template)
        assertEquals("SIGNATURE", watermark.text)
    }
}
