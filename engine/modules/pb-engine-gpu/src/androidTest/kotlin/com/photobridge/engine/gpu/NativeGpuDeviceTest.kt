package com.photobridge.engine.gpu

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.photobridge.engine.gpu.context.GpuThread
import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.readback.Readback
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TextureFormat
import com.photobridge.engine.gpu.resource.TexturePool
import com.photobridge.engine.gpu.session.GpuSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CancellationException

@RunWith(AndroidJUnit4::class)
class NativeGpuDeviceTest {
    @Test
    fun renderLoopStopsBeforeDispatchOnCancellationAndPreservesStageFailure() {
        var dispatched = 0
        try {
            NativeGpu.runRenderSteps(intArrayOf(), 1, false, false, false, { dispatched == 0 }) { _, _, _ ->
                dispatched++
            }
            fail("Expected cancellation")
        } catch (_: CancellationException) {
            assertEquals(1, dispatched)
        }

        val failure = IllegalStateException("stage adapter failed")
        try {
            NativeGpu.runRenderSteps(intArrayOf(), 1, false, false, false, { true }) { _, _, _ ->
                dispatched++
                throw failure
            }
            fail("Expected stage failure")
        } catch (actual: IllegalStateException) {
            org.junit.Assert.assertSame(failure, actual)
            assertEquals(2, dispatched)
        }
    }

    @Test
    fun cancelledReadbackPropagatesAndContextRemainsUsable() {
        GpuThread.open().use { thread ->
            thread.submit { context ->
                val session = GpuSession(context, TexturePool(1024 * 1024), ProgramCache.assets(assets()))
                val target = session.acquire(2, 2, TextureFormat.RGBA8, "cancel-readback")
                try {
                    try {
                        Readback.toImmutableBitmap(session, target) { false }
                        fail("Native readback must propagate cancellation")
                    } catch (_: CancellationException) {
                    }
                    assertTrue(context.capabilities.glesVersion >= 30)
                    val result = Readback.toImmutableBitmap(session, target) { true }
                    assertEquals(2, result.width)
                    assertTrue(!result.isMutable)
                    result.recycle()
                } finally {
                    session.release(target)
                    session.pool.clear()
                }
            }
        }
    }

    @Test
    fun malformedDrawPacketIsRejectedBeforeGlAccessAndDoesNotPoisonContext() {
        GpuThread.open().use { thread ->
            thread.submit {
                try {
                    NativeGpu.draw(
                        0, 0, 1, 1,
                        emptyArray(), intArrayOf(), intArrayOf(),
                        arrayOf("uValue"), intArrayOf(5), intArrayOf(1), intArrayOf(), floatArrayOf(1f),
                    )
                    fail("Truncated vec4 must be rejected")
                } catch (failure: GpuFailure) {
                    assertEquals(GpuFailure.Code.GL_ERROR, failure.code)
                    assertTrue(failure.message.orEmpty().contains("payload"))
                }
                assertEquals(0, NativeGpu.takeError())
                assertTrue(NativeGpu.capabilities()[0].toInt() >= 30)
            }
        }
    }

    private fun assets() = InstrumentationRegistry.getInstrumentation().context.assets
}
