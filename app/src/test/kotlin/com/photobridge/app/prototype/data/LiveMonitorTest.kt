package com.photobridge.app.prototype.data

import com.photobridge.app.prototype.domain.Recipe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveMonitorTest {
    @Test
    fun captureMaskBecomesAnEditableCropInTheRecipe() {
        for ((_, aspect) in frameAspectPresets) {
            assertEquals(aspect, LiveMonitorSettings(aspectMask = aspect).sanitized().aspectMask)
            for ((width, height) in listOf(6000 to 4000, 4000 to 6000)) {
                val crop = captureCropFromMask(width, height, aspect)
                val target = monitorAspectRect(MonitorRect(0f, 0f, width.toFloat(), height.toFloat()), aspect)
                assertEquals(target.width, crop.w * width, 0.001f)
                assertEquals(target.height, crop.h * height, 0.001f)
                val document = RecipeCodec.toDocument(Recipe(crop = crop))
                val restored = checkNotNull(RecipeCodec.fromDocument(document).crop)
                assertEquals(aspect, restored.w * width / (restored.h * height), 0.001f)
                assertEquals(crop.x, restored.x, 0.0001f)
                assertEquals(crop.y, restored.y, 0.0001f)
            }
        }
    }

    @Test
    fun lumaMatchesWeightedDisplayEstimate() {
        assertEquals(255, liveLuma(0xFFFFFFFF.toInt()))
        assertEquals(0, liveLuma(0xFF000000.toInt()))
        assertEquals(53, liveLuma(0xFFFF0000.toInt()))
        assertEquals(182, liveLuma(0xFF00FF00.toInt()))
        assertEquals(18, liveLuma(0xFF0000FF.toInt()))
    }

    @Test
    fun falseColorBandsAndBoundaries() {
        assertEquals(FALSE_COLOR_DARK, falseColorForLuma(0))
        assertEquals(FALSE_COLOR_DARK, falseColorForLuma(25))
        assertEquals(FALSE_COLOR_SHADOW, falseColorForLuma(26))
        assertEquals(FALSE_COLOR_SHADOW, falseColorForLuma(127))
        assertEquals(FALSE_COLOR_MID, falseColorForLuma(128))
        assertEquals(FALSE_COLOR_MID, falseColorForLuma(203))
        assertEquals(FALSE_COLOR_HIGH, falseColorForLuma(204))
        assertEquals(FALSE_COLOR_HIGH, falseColorForLuma(249))
        assertEquals(FALSE_COLOR_CLIP, falseColorForLuma(250))
        assertEquals(FALSE_COLOR_CLIP, falseColorForLuma(255))
    }

    @Test
    fun falseColorCoversEveryPixel() {
        val pixels = intArrayOf(0xFF000000.toInt(), 0xFF808080.toInt(), 0xFFFFFFFF.toInt())
        val out = renderLiveMonitorPixels(pixels, 3, 1, LiveMonitorSettings(mode = LiveMonitorMode.FALSE_COLOR))!!
        assertEquals(3, out.size)
        assertTrue(out.all { (it ushr 24) == 0xFF })
        assertEquals(FALSE_COLOR_DARK, out[0])
        assertEquals(FALSE_COLOR_CLIP, out[2])
    }

    @Test
    fun zebraOnlyMarksHighlightsOnStripes() {
        val width = 8
        val height = 2
        val pixels = IntArray(width * height) { 0xFF000000.toInt() }
        pixels[0] = 0xFFFFFFFF.toInt()
        pixels[1] = 0xFFFFFFFF.toInt()
        pixels[4] = 0xFFFFFFFF.toInt()
        val out = renderLiveMonitorPixels(
            pixels,
            width,
            height,
            LiveMonitorSettings(mode = LiveMonitorMode.ZEBRA, zebraThreshold = 0.95f),
        )!!
        assertEquals(ZEBRA_STRIPE_COLOR, out[0])
        assertEquals(ZEBRA_STRIPE_COLOR, out[1])
        assertEquals(0, out[4])
        assertTrue(out.filterIndexed { index, _ -> index != 0 && index != 1 }.all { it == 0 })

        val strict = renderLiveMonitorPixels(
            pixels,
            width,
            height,
            LiveMonitorSettings(mode = LiveMonitorMode.ZEBRA, zebraThreshold = 1f),
        )!!
        assertEquals(ZEBRA_STRIPE_COLOR, strict[0])
    }

    @Test
    fun settingsSanitizeThresholdAndAspect() {
        val low = LiveMonitorSettings(
            mode = LiveMonitorMode.ZEBRA,
            zebraThreshold = 0.2f,
            aspectMask = 1.77f,
        ).sanitized()
        assertEquals(0.85f, low.zebraThreshold, 1e-5f)
        assertEquals(16f / 9f, low.aspectMask!!, 1e-5f)

        val high = LiveMonitorSettings(zebraThreshold = 5f, aspectMask = 0.7f).sanitized()
        assertEquals(1f, high.zebraThreshold, 1e-5f)
        assertEquals(3f / 4f, high.aspectMask!!, 1e-5f)

        val nan = LiveMonitorSettings(zebraThreshold = Float.NaN, aspectMask = Float.NaN).sanitized()
        assertEquals(0.95f, nan.zebraThreshold, 1e-5f)
        assertNull(nan.aspectMask)

        assertFalse(LiveMonitorSettings(zebraThreshold = 0.9f).active)
        assertTrue(LiveMonitorSettings(aspectMask = 1f).active)
        assertTrue(LiveMonitorSettings(mode = LiveMonitorMode.ZEBRA).active)
        assertFalse(renderLiveMonitorPixels(intArrayOf(0), 1, 1, LiveMonitorSettings()).let { it != null })
    }

    @Test
    fun aspectRectFitsInsideAreaAndCenters() {
        val area = MonitorRect(10f, 20f, 400f, 300f)
        val wide = monitorAspectRect(area, 16f / 9f)
        assertEquals(10f, wide.left, 1e-3f)
        assertEquals(57.5f, wide.top, 1e-3f)
        assertEquals(400f, wide.width, 1e-3f)
        assertEquals(225f, wide.height, 1e-3f)

        val square = monitorAspectRect(area, 1f)
        assertEquals(60f, square.left, 1e-3f)
        assertEquals(20f, square.top, 1e-3f)
        assertEquals(300f, square.width, 1e-3f)
        assertEquals(300f, square.height, 1e-3f)

        val tall = monitorAspectRect(area, 3f / 4f)
        assertEquals(97.5f, tall.left, 1e-3f)
        assertEquals(20f, tall.top, 1e-3f)
        assertEquals(225f, tall.width, 1e-3f)
        assertEquals(300f, tall.height, 1e-3f)

        assertEquals(area, monitorAspectRect(area, null))
        assertEquals(area, monitorAspectRect(area, 0f))
        val empty = MonitorRect(0f, 0f, 0f, 100f)
        assertEquals(empty, monitorAspectRect(empty, 1f))
    }
}
