package com.photobridge.ptp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class SonyFocusBracketTest {
    @Test
    fun threeFrameOffsetsRespectDirection() {
        assertEquals(listOf(-1, 1), focusBracketOffsets(steps = 1, frames = 3, nearFirst = true))
        assertEquals(listOf(1, -1), focusBracketOffsets(steps = 1, frames = 3, nearFirst = false))
        assertEquals(listOf(-2, 2), focusBracketOffsets(steps = 2, frames = 3, nearFirst = true))
    }

    @Test
    fun fiveAndFourFrameOffsetsUseSteppedSequence() {
        assertEquals(listOf(-4, -2, 2, 4), focusBracketOffsets(steps = 2, frames = 5, nearFirst = true))
        assertEquals(listOf(4, 2, -2, -4), focusBracketOffsets(steps = 2, frames = 5, nearFirst = false))
        assertEquals(listOf(-3, 3, 6), focusBracketOffsets(steps = 3, frames = 4, nearFirst = true))
        assertEquals(listOf(6, 3, -3), focusBracketOffsets(steps = 3, frames = 4, nearFirst = false))
    }

    @Test
    fun fifteenFrameOffsetsCoverSymmetricSweep() {
        val nearFirst = focusBracketOffsets(steps = 1, frames = 15, nearFirst = true)
        assertEquals(14, nearFirst.size)
        assertEquals((-7..-1).toList() + (1..7).toList(), nearFirst)
        assertEquals(nearFirst.reversed(), focusBracketOffsets(steps = 1, frames = 15, nearFirst = false))
    }

    @Test
    fun offsetsRejectOutOfRangeArguments() {
        assertThrows(IllegalArgumentException::class.java) { focusBracketOffsets(0, 3, true) }
        assertThrows(IllegalArgumentException::class.java) { focusBracketOffsets(8, 3, true) }
        assertThrows(IllegalArgumentException::class.java) { focusBracketOffsets(1, 2, true) }
        assertThrows(IllegalArgumentException::class.java) { focusBracketOffsets(1, 16, true) }
    }

    @Test
    fun targetsApplyOffsetsAroundCenterAndRespectBounds() {
        assertEquals(
            listOf(46, 48, 52, 54),
            focusBracketTargets(center = 50, steps = 2, frames = 5, nearFirst = true),
        )
        assertEquals(
            listOf(54, 52, 48, 46),
            focusBracketTargets(center = 50, steps = 2, frames = 5, nearFirst = false),
        )
        assertEquals(
            listOf(43, 44, 45, 46, 47, 48, 49, 51, 52, 53, 54, 55, 56, 57),
            focusBracketTargets(center = 50, steps = 1, frames = 15, nearFirst = true),
        )
        assertEquals(listOf(90, 100), focusBracketTargets(center = 95, steps = 5, frames = 3, nearFirst = true))
        assertNull(focusBracketTargets(center = 0, steps = 1, frames = 3, nearFirst = true))
        assertNull(focusBracketTargets(center = 100, steps = 1, frames = 3, nearFirst = false))
        assertNull(focusBracketTargets(center = 95, steps = 6, frames = 3, nearFirst = true))
        assertThrows(IllegalArgumentException::class.java) {
            focusBracketTargets(center = 101, steps = 1, frames = 3, nearFirst = true)
        }
    }
}
