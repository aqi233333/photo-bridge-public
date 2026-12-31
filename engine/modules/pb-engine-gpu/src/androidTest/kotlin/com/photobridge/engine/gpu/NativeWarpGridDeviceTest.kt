package com.photobridge.engine.gpu

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.photobridge.core.model.GeometryFrame
import com.photobridge.core.model.GeometryIdentity
import com.photobridge.core.model.GeometrySpace
import com.photobridge.engine.color.PortraitWarpGrid
import com.photobridge.engine.color.WarpControl
import com.photobridge.engine.gpu.stage.warp.NativeWarpGrid
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeWarpGridDeviceTest {
    private val base = GeometryFrame(GeometrySpace.BASE, 640, 480)
    private val edit = base.copy(space = GeometrySpace.EDIT)
    private val identity = GeometryIdentity("warp-grid-fixture", "a".repeat(64), PortraitWarpGrid.VERSION)

    @Test
    fun nativeGridMatchesCpuForEmptyOffImageAndOpposingControls() {
        val controls = listOf(
            emptyList(),
            listOf(WarpControl(16.0, 90.0, 14.0, -8.0), WarpControl(-32.0, 110.0, 0.0, 0.0)),
            listOf(WarpControl(15.0, 89.0, 200.0, -80.0), WarpControl(17.0, 91.0, -200.0, 80.0)),
        )
        for (anchors in controls) {
            val expected = PortraitWarpGrid.build(base, edit, identity, 2.0, 100.0, 100.0, 123.0, anchors)
            val actual = NativeWarpGrid.build(base, edit, identity, 2.0, 100.0, 100.0, 123.0, anchors) { true }
            assertEquals(expected.columns, actual.columns)
            assertEquals(expected.rows, actual.rows)
            assertArrayEquals(
                doubleArrayOf(expected.left, expected.top, expected.width, expected.height),
                doubleArrayOf(actual.left, actual.top, actual.width, actual.height),
                0.0,
            )
            assertArrayEquals(expected.copyDisplacements(), actual.copyDisplacements(), 1e-11)
        }
    }

    @Test
    fun cancellationDuringGridSamplingPropagates() {
        var checkpoints = 0
        try {
            NativeWarpGrid.build(base, edit, identity, 2.0, 100.0, 100.0, 123.0,
                listOf(WarpControl(16.0, 90.0, 14.0, -8.0))) { ++checkpoints < 4 }
            fail("Expected cancellation during native grid sampling")
        } catch (_: CancellationException) {
            assertEquals(4, checkpoints)
        }
    }
}
