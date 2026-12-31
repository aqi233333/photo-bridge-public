package com.photobridge.engine.gpu

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.model.FaceMesh
import com.photobridge.engine.color.PortraitSkinMaskSource
import com.photobridge.engine.color.PortraitSkinRangeLimit
import com.photobridge.engine.gpu.stage.portrait.mask.NativeSkinMaskSource
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CancellationException
import kotlin.math.cos
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class NativeSkinMaskDeviceTest {
    @Test fun geometryMorphologyAndHolesMatchCpuExactly() = compare(193, 157, false, false)
    @Test fun transparentPixelsMatchPlatformStraightArgbSemantics() = compare(131, 99, true, false)
    @Test fun scaledBitmapAndWorkingSizeMatchCpuExactly() = compare(2057, 83, true, false)
    @Test fun offImageLandmarksMatchCpuExactly() = compare(117, 211, false, true)

    @Test fun emptyAndFullSegmentationMatchCpuExactly() {
        val bitmap = bitmap(97, 65, false)
        try {
            for (category in 0..5) {
                val segmentation = ColorMatchSegmentation("mask-test", 13, 11, ByteArray(13 * 11) { category.toByte() })
                val expected = PortraitSkinMaskSource.build(bitmap, face(false), segmentation, BUDGET) { true }
                val actual = NativeSkinMaskSource.build(bitmap, face(false), segmentation, BUDGET) { true }
                assertArrayEquals("category=$category", expected.weights, actual.weights, 0f)
            }
        } finally { bitmap.recycle() }
    }

    @Test fun budgetAndCancellationKeepExistingExceptionContracts() {
        val bitmap = bitmap(128, 96, false)
        try {
            try {
                NativeSkinMaskSource.build(bitmap, face(false), segmentation(), 1) { true }
                fail("Budget must fail before building")
            } catch (error: PortraitSkinRangeLimit) { assertEquals("PORTRAIT_SKIN_MASK_BUDGET", error.code) }
            var checks = 0
            try {
                NativeSkinMaskSource.build(bitmap, face(false), segmentation(), BUDGET) { ++checks < 30 }
                fail("Cancellation must cross the native kernel")
            } catch (_: CancellationException) { assertTrue(checks >= 30) }
            assertTrue(NativeSkinMaskSource.build(bitmap, face(false), segmentation(), BUDGET) { true }.weights.any { it > .5f })
        } finally { bitmap.recycle() }
    }

    private fun compare(width: Int, height: Int, alpha: Boolean, offImage: Boolean) {
        val bitmap = bitmap(width, height, alpha)
        try {
            val mesh = face(offImage)
            val segmentation = segmentation()
            val expected = PortraitSkinMaskSource.build(bitmap, mesh, segmentation, BUDGET) { true }
            val actual = NativeSkinMaskSource.build(bitmap, mesh, segmentation, BUDGET) { true }
            assertEquals(expected.width, actual.width)
            assertEquals(expected.height, actual.height)
            assertArrayEquals(expected.weights, actual.weights, 0f)
        } finally { bitmap.recycle() }
    }

    private fun bitmap(w: Int, h: Int, alpha: Boolean): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
        val pixels = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            val a = if (alpha) (x * 13 + y * 7) and 255 else 255
            (a shl 24) or (((x * 11 + y * 3) and 255) shl 16) or
                (((x * 7 + y * 5) and 255) shl 8) or ((x * 5 + y * 17) and 255)
        }
        setPixels(pixels, 0, w, 0, 0, w, h)
    }

    private fun face(offImage: Boolean): FaceMesh {
        val xyz = FloatArray(478 * 3)
        for (i in 0 until 478) { xyz[i * 3] = .5f; xyz[i * 3 + 1] = .45f }
        OVAL.forEachIndexed { k, index ->
            val angle = 2 * Math.PI * k / OVAL.size
            xyz[index * 3] = ((if (offImage) .08 else .5) + .26 * cos(angle)).toFloat()
            xyz[index * 3 + 1] = (.42 + .29 * sin(angle)).toFloat()
        }
        xyz[152 * 3] = if (offImage) .08f else .5f
        xyz[152 * 3 + 1] = .71f
        return FaceMesh(xyz)
    }

    private fun segmentation(): ColorMatchSegmentation {
        val w = 53; val h = 47
        val data = ByteArray(w * h) { i ->
            val x = (i % w + .5) / w; val y = (i / w + .5) / h
            when {
                x in .43.. .56 && y in .37.. .44 -> 0
                x in .32.. .68 && y in .10.. .30 -> 3
                x in .87.. .99 && y in .40.. .60 -> 3
                x in .27.. .73 && y in .22.. .71 -> 3
                x in .20.. .80 && y > .65 -> 2
                y < .12 -> 1
                else -> 0
            }.toByte()
        }
        return ColorMatchSegmentation("native-mask-fixture", w, h, data)
    }

    companion object {
        private const val BUDGET = 256L * 1024 * 1024
        private val OVAL = intArrayOf(10,338,297,332,284,251,389,356,454,323,361,288,397,365,379,378,400,377,
            152,148,176,149,150,136,172,58,132,93,234,127,162,21,54,103,67,109)
    }
}
