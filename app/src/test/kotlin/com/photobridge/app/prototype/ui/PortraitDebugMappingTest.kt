package com.photobridge.app.prototype.ui

import com.photobridge.core.model.ViewportSpec
import org.junit.Assert.assertEquals
import org.junit.Test

class PortraitDebugMappingTest {
    private val eps = 1e-5f

    @Test
    fun identityMapsBaseCoordinatesUnchanged() {
        val mapped = baseToViewport(ViewportSpec(), 0.2f, 0.7f)
        assertEquals(0.2f, mapped.x, eps)
        assertEquals(0.7f, mapped.y, eps)
    }

    @Test
    fun cropMapsBaseRegionToFullViewportAndKeepsOutsideOffCanvas() {
        val viewport = ViewportSpec(left = 0.25, top = 0.1, right = 0.75, bottom = 0.9)
        val inside = baseToViewport(viewport, 0.5f, 0.5f)
        assertEquals(0.5f, inside.x, eps)
        assertEquals(0.5f, inside.y, eps)
        val topLeft = baseToViewport(viewport, 0.25f, 0.1f)
        assertEquals(0f, topLeft.x, eps)
        assertEquals(0f, topLeft.y, eps)
        val outside = baseToViewport(viewport, 0f, 0f)
        assertEquals(-0.5f, outside.x, eps)
        assertEquals(-0.125f, outside.y, eps)
    }

    @Test
    fun rotationAndFlipMatchViewportOrder() {
        val turns1 = baseToViewport(ViewportSpec(turns = 1), 0.2f, 0.3f)
        assertEquals(0.7f, turns1.x, eps)
        assertEquals(0.2f, turns1.y, eps)
        val turns2 = baseToViewport(ViewportSpec(turns = 2), 0.2f, 0.3f)
        assertEquals(0.8f, turns2.x, eps)
        assertEquals(0.7f, turns2.y, eps)
        val turns3 = baseToViewport(ViewportSpec(turns = 3), 0.2f, 0.3f)
        assertEquals(0.3f, turns3.x, eps)
        assertEquals(0.8f, turns3.y, eps)
        val flipped = baseToViewport(ViewportSpec(turns = 1, flipH = true, flipV = true), 0.2f, 0.3f)
        assertEquals(0.3f, flipped.x, eps)
        assertEquals(0.8f, flipped.y, eps)
    }

    @Test
    fun inverseRoundTripsAllTurnsFlipsAndCrop() {
        val viewport =
            ViewportSpec(
                turns = 0,
                left = 0.1,
                top = 0.2,
                right = 0.9,
                bottom = 0.85,
            )
        val samples = listOf(
            0f to 0f,
            0.25f to 0.75f,
            0.5f to 0.5f,
            1f to 1f,
        )
        for (turns in 0..3) {
            for (flipH in listOf(false, true)) {
                for (flipV in listOf(false, true)) {
                    val spec = viewport.copy(turns = turns, flipH = flipH, flipV = flipV)
                    for ((x, y) in samples) {
                        val base = viewportToBase(spec, x, y)
                        val mapped = baseToViewport(spec, base.x, base.y)
                        assertEquals("x turns=$turns flipH=$flipH flipV=$flipV", x, mapped.x, eps)
                        assertEquals("y turns=$turns flipH=$flipH flipV=$flipV", y, mapped.y, eps)
                    }
                }
            }
        }
    }

    @Test
    fun inverseMapsCroppedViewportCornersToBaseRegion() {
        val viewport = ViewportSpec(left = 0.25, top = 0.1, right = 0.75, bottom = 0.9)
        val topLeft = viewportToBase(viewport, 0f, 0f)
        assertEquals(0.25f, topLeft.x, eps)
        assertEquals(0.1f, topLeft.y, eps)
        val bottomRight = viewportToBase(viewport, 1f, 1f)
        assertEquals(0.75f, bottomRight.x, eps)
        assertEquals(0.9f, bottomRight.y, eps)
    }
}
