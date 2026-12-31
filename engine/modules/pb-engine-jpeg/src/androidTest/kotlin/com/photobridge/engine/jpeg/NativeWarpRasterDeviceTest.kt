package com.photobridge.engine.jpeg

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.photobridge.core.model.DisplacementGrid
import com.photobridge.core.model.GeometryFrame
import com.photobridge.core.model.GeometryIdentity
import com.photobridge.core.model.GeometrySpace
import com.photobridge.core.model.OrderedWarpField
import com.photobridge.core.model.PersonWarp
import com.photobridge.core.model.RasterWarpField
import com.photobridge.core.render.RenderLimit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CancellationException
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class NativeWarpRasterDeviceTest {
    private val base = GeometryFrame(GeometrySpace.BASE, 112, 90)
    private val edit = base.copy(space = GeometrySpace.EDIT)
    private val leaf = GeometryIdentity("warp-fixture", "0".repeat(64), DisplacementGrid.VERSION)

    private fun grid(left: Double, top: Double, dx: Double, dy: Double) = DisplacementGrid(
        base, edit, leaf, left, top, 72.0, 64.0, 3, 3,
        DoubleArray(18).also { it[8] = dx; it[9] = dy },
    )

    private fun ordered() = OrderedWarpField(
        base, edit, leaf.copy(algorithm = OrderedWarpField.VERSION),
        listOf(
            PersonWarp("00000000-0000-0000-0000-000000000001", grid(8.0, 12.0, 6.0, -4.0)),
            PersonWarp("00000000-0000-0000-0000-000000000002", grid(31.0, 19.0, -5.5, 3.5)),
        ),
    )

    private fun fixture(w: Int, h: Int) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
        val pixels = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val a = (x * 37 + y * 41) and 255
            (a shl 24) or (((x * 9) and 255) shl 16) or (((y * 13) and 255) shl 8) or ((x * y) and 255)
        }
        setPixels(pixels, 0, w, 0, 0, w, h)
    }

    @Test
    fun nativeSamplerMatchesLegacyAtPreviewAndFullSize() {
        val ordered = ordered()
        for ((w, h) in listOf(77 to 57, base.width to base.height)) {
            val bitmap = fixture(w, h)
            try {
                for (warp in listOf(ordered.people[0].grid, ordered)) {
                    val expected = legacy(bitmap, warp)
                    val actual = PortraitWarpSampler.render(bitmap, base, warp, warp.identity, Long.MAX_VALUE)
                    try {
                        assertTrue("Raster parity for " + warp.identity.algorithm + ", $w x $h", expected.sameAs(actual))
                    } finally {
                        actual.recycle()
                        expected.recycle()
                    }
                }
            } finally {
                bitmap.recycle()
            }
        }
    }

    @Test
    fun nativeSamplerPreservesCancellationAndBudgetRefusal() {
        val warp = ordered()
        val source = fixture(77, 57)
        try {
            var polls = 0
            try {
                PortraitWarpSampler.render(source, base, warp, warp.identity, Long.MAX_VALUE) { ++polls < 15 }.recycle()
                fail("Expected cancellation during native sampling")
            } catch (_: CancellationException) {
                assertEquals(15, polls)
            }
            val needed = PortraitWarpSampler.workingBytes(source.width, source.height, warp)
            try {
                PortraitWarpSampler.render(source, base, warp, warp.identity, needed - 1).recycle()
                fail("Expected insufficient budget")
            } catch (error: RenderLimit) {
                assertEquals("MEMORY_BUDGET_EXCEEDED", error.code)
            }
            PortraitWarpSampler.render(source, base, warp, warp.identity, needed).recycle()
        } finally {
            source.recycle()
        }
    }

    private fun legacy(source: Bitmap, warp: RasterWarpField): Bitmap {
        val w = source.width
        val h = source.height
        val input = IntArray(w * h)
        val out = IntArray(input.size)
        val row = DoubleArray(w * 2)
        source.getPixels(input, 0, w, 0, 0, w, h)
        val sx = base.width.toDouble() / w
        val sy = base.height.toDouble() / h
        for (y in 0 until h) {
            warp.inverseRow(0.5 * sx, (y + 0.5) * sy, sx, w, row) { true }
            for (x in 0 until w) {
                val px = (row[2 * x] / sx - 0.5).coerceIn(0.0, w - 1.0)
                val py = (row[2 * x + 1] / sy - 0.5).coerceIn(0.0, h - 1.0)
                val xx = px.toInt()
                val yy = py.toInt()
                val right = minOf(w - 1, xx + 1)
                val bottom = minOf(h - 1, yy + 1)
                val p = intArrayOf(input[yy * w + xx], input[yy * w + right], input[bottom * w + xx], input[bottom * w + right])
                val fx = px - xx
                val fy = py - yy
                val a = p.map { (it ushr 24).toDouble() }
                fun mix(v: List<Double>) =
                    (v[0] * (1 - fx) + v[1] * fx) * (1 - fy) + (v[2] * (1 - fx) + v[3] * fx) * fy
                val alpha = mix(a)
                var color = alpha.roundToInt() shl 24
                if (color != 0) {
                    for (shift in listOf(16, 8, 0)) {
                        val channel = (mix(p.mapIndexed { i, pixel -> ((pixel ushr shift) and 255) * a[i] }) / alpha)
                            .roundToInt().coerceIn(0, 255)
                        color = color or (channel shl shift)
                    }
                }
                out[y * w + x] = color
            }
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.setPixels(out, 0, w, 0, 0, w, h) }
    }
}
