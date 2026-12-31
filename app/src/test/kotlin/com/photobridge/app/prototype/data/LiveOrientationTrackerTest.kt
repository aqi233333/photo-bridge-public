package com.photobridge.app.prototype.data

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class LiveOrientationTrackerTest {
    private fun settle(tracker: LiveOrientationTracker, x: Float, y: Float, z: Float, displayRotation: Int = 1): Int {
        var result = 0
        repeat(30) { result = tracker.update(x, y, z, displayRotation) }
        return result
    }

    @Test
    fun tabletLandscapeBaselineIsNoRotation() {
        val tracker = LiveOrientationTracker()
        assertEquals(0, settle(tracker, -9.8f, 0f, 0f, displayRotation = 1))
    }

    @Test
    fun physicalPortraitMapsToSignedQuarterTurns() {
        val portrait = LiveOrientationTracker()
        assertEquals(-90, settle(portrait, 0f, 9.8f, 0f, displayRotation = 1))

        val reverse = LiveOrientationTracker()
        assertEquals(90, settle(reverse, 0f, -9.8f, 0f, displayRotation = 1))
    }

    @Test
    fun displayRotationIsAppliedBeforeClassifying() {
        val landscape = LiveOrientationTracker()
        assertEquals(0, settle(landscape, 9.8f, 0f, 0f, displayRotation = 3))

        val naturalPortrait = LiveOrientationTracker()
        assertEquals(90, settle(naturalPortrait, 0f, 9.8f, 0f, displayRotation = 3))

        val upsideDownPortrait = LiveOrientationTracker()
        assertEquals(-90, settle(upsideDownPortrait, 0f, -9.8f, 0f, displayRotation = 3))
    }

    @Test
    fun hysteresisPreventsFlickerAroundDiagonal() {
        val tracker = LiveOrientationTracker()
        assertEquals(0, settle(tracker, -9.8f, 0f, 0f, displayRotation = 1))
        assertEquals(0, settle(tracker, -8.0f, 5.6f, 0f, displayRotation = 1))
        assertEquals(-90, settle(tracker, -6.0f, 7.7f, 0f, displayRotation = 1))
        assertEquals(-90, settle(tracker, -7.5f, 6.3f, 0f, displayRotation = 1))
        assertEquals(0, settle(tracker, -9.2f, 3.4f, 0f, displayRotation = 1))
    }

    @Test
    fun flatOrFreefallSamplesKeepLastOrientation() {
        val tracker = LiveOrientationTracker()
        assertEquals(-90, settle(tracker, 0f, 9.8f, 0f, displayRotation = 1))
        assertEquals(-90, tracker.update(3.5f, 0.7f, 9.1f, 1))
        assertEquals(-90, tracker.update(0f, 0f, 0f, 1))
    }

    @Test
    fun tiltedBackPortraitStillDetected() {
        val angle = Math.toRadians(25.0)
        val tracker = LiveOrientationTracker()
        val y = (9.8 * cos(angle)).toFloat()
        val z = (9.8 * sin(angle)).toFloat()
        assertEquals(-90, settle(tracker, 0f, y, z, displayRotation = 1))
    }
}
