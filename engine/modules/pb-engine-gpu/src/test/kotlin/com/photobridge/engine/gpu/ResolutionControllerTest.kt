package com.photobridge.engine.gpu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ResolutionControllerTest {
    @Test
    fun hostDefaultIs2560() {
        val controller = ResolutionController()
        assertEquals(2560, controller.maxSide())
        assertEquals(ResolutionSource.HOST_DEFAULT, controller.setting.source)
    }

    @Test
    fun originalZeroIsAllowed() {
        val controller = ResolutionController()
        controller.set(ResolutionSetting.ORIGINAL)
        assertEquals(0, controller.maxSide())
    }

    @Test
    fun presetAndExplicitSource() {
        val controller = ResolutionController()
        controller.setPreset(ResolutionPreset.P1920)
        assertEquals(1920, controller.maxSide())
        assertEquals(ResolutionSource.PRESET, controller.setting.source)
        controller.setMaxSide(3840)
        assertEquals(ResolutionSource.USER, controller.setting.source)
    }

    @Test
    fun illegalValuesThrowWithoutBeingCorrected() {
        val controller = ResolutionController()
        for (bad in listOf(-1, 32769, Int.MAX_VALUE)) {
            try {
                controller.setMaxSide(bad)
                fail("expected rejection of $bad")
            } catch (expected: IllegalArgumentException) {
                assertEquals("RESOLUTION_OUT_OF_RANGE", expected.message)
            }
        }
        assertEquals(2560, controller.maxSide())
    }

    @Test
    fun listenersFireSynchronouslyAndDetach() {
        val controller = ResolutionController()
        val seen = mutableListOf<ResolutionSetting>()
        val subscription = controller.addListener { seen.add(it) }
        controller.setMaxSide(1280)
        assertEquals(listOf(ResolutionSetting(1280, ResolutionSource.USER)), seen)
        subscription.close()
        controller.setMaxSide(1920)
        assertEquals(1, seen.size)
        assertTrue(seen[0].maxSide == 1280)
    }
}
