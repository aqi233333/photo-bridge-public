package com.photobridge.app.prototype.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class AdjustmentPanelTest {
    @Test fun headerMovesWithContentUntilItReachesTop() {
        assertEquals(0, pinnedHeaderOffset(80, 100, 400, 30))
        assertEquals(0, pinnedHeaderOffset(100, 100, 400, 30))
    }

    @Test fun headerStaysPinnedInBothDirectionsAndReleasesOnPullDown() {
        val positions = listOf(100, 130, 300, 170, 100, 70).map { scroll ->
            100 - scroll + pinnedHeaderOffset(scroll, 100, 400, 30)
        }
        assertEquals(listOf(0, 0, 0, 0, 0, 30), positions)
    }

    @Test fun headerNeverCoversNextGroupOrMovesBeforeMeasurement() {
        assertEquals(370, pinnedHeaderOffset(530, 100, 400, 30))
        assertEquals(0, pinnedHeaderOffset(150, -1, 400, 30))
        assertEquals(0, pinnedHeaderOffset(150, 100, 20, 30))
    }
}
