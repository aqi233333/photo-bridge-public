package com.photobridge.app.prototype.data

import com.photobridge.stitch.ExposureBlend
import com.photobridge.stitch.StitchMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DoubleExposureTest {
    private fun pixel(r: Int, g: Int, b: Int, a: Int = 255): Int =
        (a shl 24) or (r shl 16) or (g shl 8) or b

    private fun blendOne(base: Int, overlay: Int, blend: ExposureBlend, opacity: Float = 1f): Int {
        val basePixels = intArrayOf(base)
        val overlayPixels = intArrayOf(overlay)
        applyDoubleExposureBlend(basePixels, overlayPixels, 1, blend, opacity)
        return basePixels[0]
    }

    @Test
    fun doubleExposurePromptsFollowReceivedImageWithoutNextButton() {
        val first = doubleExposureAwaitPrompt(0, hasGhost = false)
        assertTrue(first.contains("请拍第 1 张"))
        val secondWithGhost = doubleExposureAwaitPrompt(1, hasGhost = true)
        assertTrue(secondWithGhost.contains("第 2 张"))
        assertTrue(secondWithGhost.contains("水印"))
        val secondWithoutGhost = doubleExposureAwaitPrompt(1, hasGhost = false)
        assertTrue(secondWithoutGhost.contains("第 2 张"))
        assertFalse(secondWithoutGhost.contains("水印"))
        assertTrue(listOf(first, secondWithGhost, secondWithoutGhost).none { it.contains("拍摄下一张") })
        assertThrows(IllegalStateException::class.java) { doubleExposureAwaitPrompt(2, false) }
    }

    @Test
    fun blendFormulaAveragesBothPixelsAndForcesOpaqueAlpha() {
        val result = blendOne(pixel(100, 255, 0, a = 0), pixel(200, 0, 0, a = 0), ExposureBlend.AVERAGE)
        assertEquals(pixel(150, 128, 0), result)
    }

    @Test
    fun blendFormulaLightenPicksBrighterChannel() {
        val result = blendOne(pixel(10, 200, 30), pixel(50, 100, 30), ExposureBlend.LIGHTEN)
        assertEquals(pixel(50, 200, 30), result)
    }

    @Test
    fun blendFormulaScreenMatchesReferenceMath() {
        assertEquals(pixel(222, 128, 255), blendOne(pixel(200, 0, 255), pixel(100, 128, 0), ExposureBlend.SCREEN))
        assertEquals(pixel(0, 0, 0), blendOne(pixel(0, 0, 0), pixel(0, 0, 0), ExposureBlend.SCREEN))
    }

    @Test
    fun blendFormulaWeightedUsesFirstImageAsMain() {
        assertEquals(
            pixel(135, 165, 68),
            blendOne(pixel(100, 200, 30), pixel(200, 100, 138), ExposureBlend.WEIGHTED_65_35),
        )
    }

    @Test
    fun blendFormulaMultiplyMatchesReferenceMath() {
        assertEquals(pixel(78, 0, 255), blendOne(pixel(200, 0, 255), pixel(100, 255, 255), ExposureBlend.MULTIPLY))
    }

    @Test
    fun blendOpacityInterpolatesOverlayContribution() {
        assertEquals(pixel(125, 64, 100), blendOne(pixel(100, 0, 100), pixel(200, 255, 100), ExposureBlend.AVERAGE, 0.5f))
        assertEquals(pixel(100, 0, 100), blendOne(pixel(100, 0, 100), pixel(200, 255, 100), ExposureBlend.AVERAGE, 0f))
        assertEquals(pixel(150, 128, 100), blendOne(pixel(100, 0, 100), pixel(200, 255, 100), ExposureBlend.AVERAGE, 2f))
        assertEquals(pixel(150, 128, 100), blendOne(pixel(100, 0, 100), pixel(200, 255, 100), ExposureBlend.AVERAGE, Float.NaN))
    }

    @Test
    fun blendProcessesOnlyRequestedCount() {
        val base = intArrayOf(pixel(0, 0, 0), pixel(1, 2, 3))
        val overlay = intArrayOf(pixel(255, 255, 255), pixel(255, 255, 255))
        applyDoubleExposureBlend(base, overlay, 1, ExposureBlend.LIGHTEN)
        assertEquals(pixel(255, 255, 255), base[0])
        assertEquals(pixel(1, 2, 3), base[1])
    }

    @Test
    fun centerCoverCropCropsAndCentersToDestinationAspect() {
        assertEquals(SourceCrop(500, 0, 3000, 3000), centerCoverCrop(4000, 3000, 1000, 1000))
        assertEquals(SourceCrop(0, 1250, 3000, 1500), centerCoverCrop(3000, 4000, 1000, 500))
        assertEquals(SourceCrop(1250, 0, 1500, 3000), centerCoverCrop(4000, 3000, 500, 1000))
        assertEquals(SourceCrop(0, 0, 4000, 3000), centerCoverCrop(4000, 3000, 800, 600))
        assertThrows(IllegalArgumentException::class.java) { centerCoverCrop(0, 3000, 100, 100) }
    }

    @Test
    fun ghostRotationMatchesPortraitOrLandscapeLiveView() {
        assertTrue(preferRotatedExposureGhost(3000f / 4000f, 4000f / 3000f))
        assertTrue(preferRotatedExposureGhost(1.5f, 2f / 3f))
        assertFalse(preferRotatedExposureGhost(4000f / 3000f, 4000f / 3000f))
        assertFalse(preferRotatedExposureGhost(1f, 1f))
        assertFalse(preferRotatedExposureGhost(Float.NaN, 1f))
        assertFalse(preferRotatedExposureGhost(0f, 1f))
    }

    @Test
    fun modeDefinesExposureBracketAndDoubleExposureSeparately() {
        assertEquals("曝光包围", MultiframeMode.EXPOSURE.label)
        assertEquals("双重曝光", MultiframeMode.DOUBLE_EXPOSURE.label)
        assertEquals(StitchMode.MULTI_EXPOSURE, MultiframeMode.EXPOSURE.native)
        assertNull(MultiframeMode.DOUBLE_EXPOSURE.native)
        assertFalse(MultiframeMode.DOUBLE_EXPOSURE.isAstronomy)
        assertEquals(2, MultiframeMode.DOUBLE_EXPOSURE.minFrames)
        assertEquals(2, MultiframeMode.DOUBLE_EXPOSURE.maxFrames)
        assertTrue(MultiframeMode.DOUBLE_EXPOSURE.captureFields.isEmpty())
        assertTrue(MultiframeMode.entries.none { it.label == "多重曝光" })
    }

    @Test
    fun blendChoicesAreRestrictedPerMode() {
        assertEquals(listOf(ExposureBlend.AVERAGE, ExposureBlend.LIGHTEN), MultiframeMode.EXPOSURE.blendChoices)
        assertEquals(ExposureBlend.entries.toList(), MultiframeMode.DOUBLE_EXPOSURE.blendChoices)
        assertTrue(MultiframeMode.FOCUS.blendChoices.isEmpty())
        assertEquals(ExposureBlend.AVERAGE, MultiframeMode.EXPOSURE.defaultBlend())
        assertEquals(ExposureBlend.SCREEN, MultiframeMode.DOUBLE_EXPOSURE.defaultBlend())
    }

    @Test
    fun normalizeOptionsFallsBackForInvalidOrLegacyBlend() {
        val legacyExposure = MultiframeOptions(exposureBlend = ExposureBlend.MULTIPLY)
        assertEquals(ExposureBlend.AVERAGE, MultiframeMode.EXPOSURE.normalizeOptions(legacyExposure).exposureBlend)
        assertEquals(ExposureBlend.SCREEN, MultiframeMode.DOUBLE_EXPOSURE.normalizeOptions(null).exposureBlend)
        assertEquals(
            ExposureBlend.WEIGHTED_65_35,
            MultiframeMode.DOUBLE_EXPOSURE.normalizeOptions(MultiframeOptions(exposureBlend = ExposureBlend.WEIGHTED_65_35)).exposureBlend,
        )
        assertEquals(
            ExposureBlend.AVERAGE,
            MultiframeMode.DOUBLE_EXPOSURE.normalizeOptions(MultiframeOptions(workingLongEdge = 2048, exposureBlend = ExposureBlend.AVERAGE)).exposureBlend,
        )
        assertEquals(
            ExposureBlend.AVERAGE,
            MultiframeMode.EXPOSURE.normalizeOptions(null).exposureBlend,
        )
    }

    @Test
    fun liveAutoComposeModesAreLimitedToPanoramaExposureFocus() {
        assertEquals(
            setOf(MultiframeMode.PANORAMA, MultiframeMode.EXPOSURE, MultiframeMode.FOCUS),
            MultiframeMode.entries.filter { it.autoComposeInLive }.toSet(),
        )
        assertFalse(MultiframeMode.DOUBLE_EXPOSURE.autoComposeInLive)
        assertFalse(MultiframeMode.PIXEL_SHIFT.autoComposeInLive)
        assertFalse(MultiframeMode.LUNAR.autoComposeInLive)
        assertFalse(MultiframeMode.STARS.autoComposeInLive)
    }

    @Test
    fun exposureConfigUsesNativeModeAndDoubleExposureHasNoOfflineConfig() {
        val config = MultiframeOptions(exposureBlend = ExposureBlend.LIGHTEN).config(MultiframeMode.EXPOSURE, 1_000_000)
        assertEquals(StitchMode.MULTI_EXPOSURE, config.mode)
        assertEquals(ExposureBlend.LIGHTEN, config.exposureBlend)
        assertTrue(config.requireGpu)
        assertThrows(IllegalArgumentException::class.java) {
            MultiframeOptions().config(MultiframeMode.DOUBLE_EXPOSURE, 1_000_000)
        }
    }
}
