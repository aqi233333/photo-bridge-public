package com.photobridge.ptp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SonyCaptureSeriesTest {
    private val cameraShutters = listOf(0L, 0x0001000f, 0x0001001e, 0x0001003c, 0x0001007d, 0xffffffff)

    @Test fun bracketUsesSupportedSonyShuttersInExposureOrder() {
        assertEquals(listOf(0x0001003cL, 0x0001001eL, 0x0001000fL),
            bracketShutters(cameraShutters, 1.0 / 30, 3, 1.0))
    }

    @Test fun missingOrRepeatedExposureFailsBeforeShooting() {
        assertThrows(IllegalArgumentException::class.java) { closestShutter(cameraShutters, 1.0) }
        assertThrows(IllegalArgumentException::class.java) {
            bracketShutters(cameraShutters, 1.0 / 30, 3, 0.1)
        }
    }

    @Test fun sonyShutterUsesTwoWordsAndExcludesBulbAndSentinels() {
        assertEquals(30.0, shutterSeconds(0x012c000a)!!, 0.0)
        assertEquals(1.0 / 50, shutterSeconds(0x00010032)!!, 0.0)
        assertNull(shutterSeconds(0))
        assertNull(shutterSeconds(0xffffffff))
        assertNull(shutterSeconds(0x00010000))
    }

    @Test fun focusBracketUsesTwoTargetsAroundTheSameAfPosition() {
        assertEquals(listOf(63, 77), focusBracketTargets(70, 7))
        assertEquals(listOf(0, 14), focusBracketTargets(7, 7))
        assertEquals(listOf(86, 100), focusBracketTargets(93, 7))
        assertNull(focusBracketTargets(0, 1))
        assertNull(focusBracketTargets(100, 1))
        assertThrows(IllegalArgumentException::class.java) { focusBracketTargets(70, 8) }
    }

    @Test fun focusDriveUsesSmallestObservedEffectivePulseNearTarget() {
        assertEquals(4, focusDriveStep(1))
        assertEquals(-4, focusDriveStep(-2))
        assertEquals(5, focusDriveStep(5))
        assertEquals(-6, focusDriveStep(-13))
        assertEquals(7, focusDriveStep(21))
    }

    @Test fun focusReadbackIgnoresCachedAndUnsettledSamples() = runBlocking {
        val positions = listOf(69, 69, 69, 69, 70, 71, null, 71, 71, 71).iterator()
        assertEquals(71, awaitFocusPosition(69) { positions.next() })
        assertNull(awaitFocusPosition(89) { 89 })
    }

    @Test fun focusReachedAcceptsCoarseOvershootOnlyOnIntendedSide() {
        assertFalse(focusReached(64, 61, 68))
        assertTrue(focusReached(63, 61, 68))
        assertTrue(focusReached(59, 61, 68))
        assertFalse(focusReached(70, 61, 68))
        assertFalse(focusReached(68, 67, 68))
        assertTrue(focusReached(64, 67, 68))
        assertTrue(focusReached(70, 68, null))
        assertFalse(focusReached(71, 68, null))
    }
}
