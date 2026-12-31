package com.photobridge.stitch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs

class AffineTransformTest {

    @Test
    fun identityMapsPointToItself() {
        val t = AffineTransform.identity()
        assertEquals(3.25, t.mapX(3.25, -7.5), 0.0)
        assertEquals(-7.5, t.mapY(3.25, -7.5), 0.0)
    }

    @Test
    fun thenAppliesThisBeforeNext() {
        val t = AffineTransform.translation(5.0, -3.0)
        val r = AffineTransform.rotation(PI / 2)
        val composed = t.then(r)
        val x = 1.0
        val y = 2.0
        val expectedX = r.mapX(t.mapX(x, y), t.mapY(x, y))
        val expectedY = r.mapY(t.mapX(x, y), t.mapY(x, y))
        assertEquals(expectedX, composed.mapX(x, y), 1e-9)
        assertEquals(expectedY, composed.mapY(x, y), 1e-9)
        assertEquals(1.0, composed.mapX(x, y), 1e-9)
        assertEquals(6.0, composed.mapY(x, y), 1e-9)
    }

    @Test
    fun rotation90SwapsAxesWithUnitDeterminant() {
        val r = AffineTransform.rotation(PI / 2)
        assertEquals(0.0, r.mapX(1.0, 0.0), 1e-12)
        assertEquals(1.0, r.mapY(1.0, 0.0), 1e-12)
        assertEquals(-1.0, r.mapX(0.0, 1.0), 1e-12)
        assertEquals(0.0, r.mapY(0.0, 1.0), 1e-12)
        assertEquals(1.0, r.determinant(), 1e-12)
    }

    @Test
    fun scaleAndTranslationRoundTripThroughInverse() {
        val t = AffineTransform.scale(1.7, 0.6)
            .then(AffineTransform.rotation(0.35))
            .then(AffineTransform.translation(-40.0, 25.0))
        val inv = t.inverse()
        for (point in listOf(0.0 to 0.0, 123.5 to -77.0, -12.0 to 640.0)) {
            val x = point.first
            val y = point.second
            val rx = inv.mapX(t.mapX(x, y), t.mapY(x, y))
            val ry = inv.mapY(t.mapX(x, y), t.mapY(x, y))
            assertEquals(x, rx, 1e-9)
            assertEquals(y, ry, 1e-9)
        }
        val viaThen = t.then(inv)
        assertEquals(1.0, viaThen.a, 1e-9)
        assertEquals(1.0, viaThen.d, 1e-9)
        assertTrue(abs(viaThen.tx) < 1e-9 && abs(viaThen.ty) < 1e-9)
    }

    @Test
    fun singularTransformCannotBeInverted() {
        val flat = AffineTransform(a = 1.0, b = 2.0, c = 2.0, d = 4.0)
        assertThrows(IllegalArgumentException::class.java) { flat.inverse() }
    }
}

class ModelValidationTest {

    @Test
    fun frameRequiresMatchingPixelCount() {
        assertThrows(IllegalArgumentException::class.java) {
            StitchFrame(2, 2, IntArray(3))
        }
        assertThrows(IllegalArgumentException::class.java) {
            StitchFrame(0, 2, IntArray(0))
        }
    }

    @Test
    fun alignConfigRejectsOutOfRangeValues() {
        assertThrows(IllegalArgumentException::class.java) { AlignConfig(maxFeatures = 15) }
        assertThrows(IllegalArgumentException::class.java) { AlignConfig(descriptorBytes = 7) }
        assertThrows(IllegalArgumentException::class.java) { AlignConfig(matchRatio = 1.0f) }
        assertThrows(IllegalArgumentException::class.java) { AlignConfig(ransacIterations = 8) }
        assertThrows(IllegalArgumentException::class.java) { AlignConfig(minInliers = 3) }
        assertThrows(IllegalArgumentException::class.java) { AlignConfig(minNcc = -0.1) }
    }

    @Test
    fun stitchConfigRejectsOutOfRangeValues() {
        assertThrows(IllegalArgumentException::class.java) { StitchConfig(workingLongEdge = 32) }
        assertThrows(IllegalArgumentException::class.java) { StitchConfig(maxFrames = 1) }
        assertThrows(IllegalArgumentException::class.java) { StitchConfig(maxFrames = 33) }
        assertThrows(IllegalArgumentException::class.java) { StitchConfig(featherFraction = -0.1) }
        assertThrows(IllegalArgumentException::class.java) { StitchConfig(featherMinPx = -1.0) }
        assertThrows(IllegalArgumentException::class.java) { StitchConfig(maxOutputPixels = 0) }
        assertThrows(IllegalArgumentException::class.java) { StitchConfig(gpuMinOutputPixels = -1) }
    }

    @Test
    fun defaultConfigIsValid() {
        StitchConfig()
        StitchConfig(useGpu = false)
        AlignConfig()
    }
}
