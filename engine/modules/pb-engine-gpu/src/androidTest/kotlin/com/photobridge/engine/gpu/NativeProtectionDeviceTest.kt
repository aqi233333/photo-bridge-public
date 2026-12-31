package com.photobridge.engine.gpu

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.photobridge.engine.gpu.context.GpuThread
import com.photobridge.engine.gpu.readback.Readback
import com.photobridge.engine.gpu.reference.LegacyProtectMapStage
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TexturePool
import com.photobridge.engine.gpu.session.GpuSession
import com.photobridge.engine.gpu.stage.portrait.protect.ProtectMapStage
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CancellationException

@RunWith(AndroidJUnit4::class)
class NativeProtectionDeviceTest {
    @Test fun projectedAndClippedMapsMatchLegacyExactly() = onGpu { session ->
        val xyz = FloatArray(478 * 3) { i -> when (i % 3) {
            0 -> .5f + ((i / 3 * 7) % 37 - 18) * .012f
            1 -> .5f + ((i / 3 * 11) % 43 - 21) * .01f
            else -> 0f
        } }
        for (request in listOf(intArrayOf(20,14,97,65,137,91), intArrayOf(65,45,41,37,137,91),
            intArrayOf(350,500,200,200,900,1200), intArrayOf(-20,-10,157,101,137,91))) {
            exact(session, xyz, request)
        }
    }

    @Test fun absentLandmarksKeepZeroProtection() = onGpu { session ->
        for (points in listOf(0, 467, 468)) exact(session, FloatArray(points * 3) { .5f }, intArrayOf(0,0,64,64,137,91))
    }

    @Test fun cancellationAtEveryPassBoundaryReturnsAllLeases() = onGpu { session ->
        for (stop in 1..9) {
            var count = 0
            try {
                ProtectMapStage.build(session, session.programs, ProtectMapStage.PROGRAM_VERSION, 0,0,64,64,137,91,FloatArray(478 * 3) { .5f }) {
                    ++count < stop
                }
                fail("Missing protection cancellation $stop")
            } catch (_: CancellationException) { }
            session.pool.trimTo(0)
            assertEquals(0L, session.pool.bytes)
        }
    }

    private fun exact(session: GpuSession, xyz: FloatArray, q: IntArray) {
        val legacy = LegacyProtectMapStage.build(session, session.programs, ProtectMapStage.PROGRAM_VERSION,
            q[0],q[1],q[2],q[3],q[4],q[5],xyz) { true }
        val native = ProtectMapStage.build(session, session.programs, ProtectMapStage.PROGRAM_VERSION,
            q[0],q[1],q[2],q[3],q[4],q[5],xyz) { true }
        try { assertArrayEquals(Readback.floats(session, legacy) { true }, Readback.floats(session, native) { true }, 0f) }
        finally { session.release(legacy); session.release(native) }
    }

    private fun onGpu(block: (GpuSession) -> Unit) {
        GpuThread.open().use { gpu -> gpu.submit { context ->
            val session = GpuSession(context, TexturePool(64L * 1024 * 1024), ProgramCache.assets(InstrumentationRegistry.getInstrumentation().context.assets))
            try { block(session) } finally { session.pool.clear() }
        } }
    }
}
