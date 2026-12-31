package com.photobridge.app.prototype.data

import com.photobridge.ptp.ExposureReadout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SafeShutterTest {
    private fun shutter(numerator: Long, denominator: Long): Long =
        (numerator shl 16) or denominator

    @Test
    fun minimumShutterUsesFocalCropAndStabilization() {
        val base = SafeShutterPolicy()
        assertEquals(1.0 / 50.0, SafeShutter.minimumShutterSeconds(50, base), 1e-9)
        assertEquals(1.0 / 200.0, SafeShutter.minimumShutterSeconds(200, base), 1e-9)

        val crop = SafeShutterPolicy(cropFactor = 1.5f)
        assertEquals(1.0 / 75.0, SafeShutter.minimumShutterSeconds(50, crop), 1e-9)

        val stabilized = SafeShutterPolicy(cropFactor = 1f, stabilizationStops = 2f)
        assertEquals(1.0 / 200.0, SafeShutter.minimumShutterSeconds(50, stabilized), 1e-9)
    }

    @Test
    fun evaluateUnknownWithoutFocalOrShutter() {
        val policy = SafeShutterPolicy()
        assertTrue(SafeShutter.evaluate(ExposureReadout(), policy) is SafeShutterState.Unknown)
        assertTrue(
            SafeShutter.evaluate(
                ExposureReadout(focalLengthMm = 50, shutter = null),
                policy,
            ) is SafeShutterState.Unknown,
        )
        assertTrue(
            SafeShutter.evaluate(
                ExposureReadout(focalLengthMm = 50, shutter = 0L),
                policy,
            ) is SafeShutterState.Unknown,
        )
    }

    @Test
    fun evaluateMarksSlowWhenFasterThanRecommended() {
        val slow = SafeShutter.evaluate(
            ExposureReadout(focalLengthMm = 50, shutter = shutter(1, 30)),
            SafeShutterPolicy(),
        ) as SafeShutterState.Slow
        assertEquals(1.0 / 30.0, slow.currentSeconds, 1e-9)
        assertEquals(1.0 / 50.0, slow.recommendedMaxSeconds, 1e-9)
        assertEquals(0.7369f, slow.stopsOver, 1e-3f)
    }

    @Test
    fun evaluateSafeAtOrFasterThanRecommended() {
        val policy = SafeShutterPolicy()
        assertTrue(
            SafeShutter.evaluate(
                ExposureReadout(focalLengthMm = 50, shutter = shutter(1, 50)),
                policy,
            ) is SafeShutterState.Safe,
        )
        assertTrue(
            SafeShutter.evaluate(
                ExposureReadout(focalLengthMm = 50, shutter = shutter(1, 60)),
                policy,
            ) is SafeShutterState.Safe,
        )
    }

    @Test
    fun toleranceAllowsSlightOverrun() {
        val policy = SafeShutterPolicy(toleranceStops = 1.0f)
        assertTrue(
            SafeShutter.evaluate(
                ExposureReadout(focalLengthMm = 50, shutter = shutter(1, 30)),
                policy,
            ) is SafeShutterState.Safe,
        )
        assertTrue(
            SafeShutter.evaluate(
                ExposureReadout(focalLengthMm = 50, shutter = shutter(1, 15)),
                policy,
            ) is SafeShutterState.Slow,
        )
    }

    @Test
    fun automaticFocalLengthIsUsedWithoutManualOverride() {
        val auto = ExposureReadout(focalLengthMm = 200, shutter = shutter(1, 20))
        assertEquals(200, SafeShutter.effectiveFocalLength(auto, SafeShutterPolicy()))
        val slow = SafeShutter.evaluate(auto, SafeShutterPolicy()) as SafeShutterState.Slow
        assertEquals(1.0 / 200.0, slow.recommendedMaxSeconds, 1e-9)
    }

    @Test
    fun manualFocalLengthOverridesAutomaticReadout() {
        val policy = SafeShutterPolicy(manualFocalLengthMm = 50)
        val auto = ExposureReadout(focalLengthMm = 200, shutter = shutter(1, 20))
        assertEquals(50, SafeShutter.effectiveFocalLength(auto, policy))
        val slow = SafeShutter.evaluate(auto, policy) as SafeShutterState.Slow
        assertEquals(1.0 / 50.0, slow.recommendedMaxSeconds, 1e-9)

        val noFocal = ExposureReadout(shutter = shutter(1, 20))
        assertEquals(50, SafeShutter.effectiveFocalLength(noFocal, policy))
        assertTrue(SafeShutter.evaluate(noFocal, policy) is SafeShutterState.Slow)
    }

    @Test
    fun policySanitizesOutOfRangeValues() {
        val clean = SafeShutterPolicy(
            cropFactor = 9f,
            stabilizationStops = -2f,
            toleranceStops = 8f,
            manualFocalLengthMm = 0,
        ).sanitized()
        assertEquals(2f, clean.cropFactor, 0f)
        assertEquals(0f, clean.stabilizationStops, 0f)
        assertEquals(3f, clean.toleranceStops, 0f)
        assertNull(clean.manualFocalLengthMm)
    }

    @Test
    fun warningTextFormatsSeconds() {
        val policy = SafeShutterPolicy()
        val slow = ExposureReadout(focalLengthMm = 50, shutter = shutter(1, 30))
        assertEquals("安全快门建议 ≤ 1/50s，当前 1/30s", SafeShutter.warningText(slow, policy))
        assertNull(
            SafeShutter.warningText(
                ExposureReadout(focalLengthMm = 50, shutter = shutter(1, 60)),
                policy,
            ),
        )
        assertEquals("1/50s", SafeShutter.formatSeconds(0.02))
        assertEquals("0.5s", SafeShutter.formatSeconds(0.5))
        assertEquals("2.0s", SafeShutter.formatSeconds(2.0))
        assertEquals("—", SafeShutter.formatSeconds(0.0))
        assertEquals("—", SafeShutter.formatSeconds(Double.NaN))
    }
}
