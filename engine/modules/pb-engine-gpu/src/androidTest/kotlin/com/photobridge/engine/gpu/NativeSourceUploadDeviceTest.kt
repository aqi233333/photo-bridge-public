package com.photobridge.engine.gpu

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.photobridge.engine.gpu.context.GpuThread
import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.readback.Readback
import com.photobridge.engine.gpu.reference.LegacySourceUpload
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TexturePool
import com.photobridge.engine.gpu.session.GpuSession
import com.photobridge.engine.gpu.source.SourceUpload
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CancellationException

@RunWith(AndroidJUnit4::class)
class NativeSourceUploadDeviceTest {
    @Test fun opaquePremultipliedAndStraightUploadsMatchLegacyExactly() = onGpu { session ->
        for (mode in 0..2) {
            val bitmap = fixture()
            if (mode == 0) bitmap.setHasAlpha(false)
            if (mode == 2) bitmap.setPremultiplied(false)
            val immutable = bitmap.copy(Bitmap.Config.ARGB_8888, false)
            try {
                val expected = LegacySourceUpload.upload(session, immutable)
                val actual = SourceUpload.upload(session, immutable)
                val a = Readback.toImmutableBitmap(session, expected) { true }
                val b = Readback.toImmutableBitmap(session, actual) { true }
                try { assertArrayEquals("alpha mode=$mode", pixels(a), pixels(b)) }
                finally { a.recycle(); b.recycle(); session.release(expected); session.release(actual) }
            } finally { immutable.recycle(); bitmap.recycle() }
        }
    }

    @Test fun failedStagingAllocationReturnsDestinationLease() {
        onGpu(19L * 13 * 4) { session ->
            val bitmap = fixture()
            try {
                try { SourceUpload.upload(session, bitmap); fail("Staging must exceed this pool") }
                catch (error: GpuFailure) { assertEquals(GpuFailure.Code.RESOURCE_BUDGET, error.code) }
                session.pool.trimTo(0)
                assertEquals(0L, session.pool.bytes)
            } finally { bitmap.recycle() }
        }
    }

    @Test fun interruptedUploadsReleaseEveryAcceptedLease() = onGpu { session ->
        val bitmap = fixture()
        try {
            for (stop in 1..5) {
                var checks = 0
                try {
                    NativeGpu.executeSourceUpload(session.pool.nativeHandle(), session.programs.nativeHandle(), bitmap,
                        "cancel-source", SourceUpload.UNPREMULTIPLY_ALGORITHM) { ++checks < stop }
                    fail("Missing source cancellation $stop")
                } catch (_: CancellationException) { }
                session.pool.trimTo(0)
                assertEquals(0L, session.pool.bytes)
            }
        } finally { bitmap.recycle() }
    }

    private fun fixture() = Bitmap.createBitmap(19, 13, Bitmap.Config.ARGB_8888).apply {
        setPixels(IntArray(19 * 13) { i -> ((i * 23 % 256) shl 24) or (((i * 17) and 255) shl 16) or
            (((i * 7) and 255) shl 8) or ((i * 3) and 255) }, 0, 19, 0, 0, 19, 13)
    }
    private fun pixels(bitmap: Bitmap) = IntArray(bitmap.width * bitmap.height).also {
        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
    }
    private fun onGpu(budget: Long = 64L * 1024 * 1024, block: (GpuSession) -> Unit) {
        GpuThread.open().use { gpu -> gpu.submit { context ->
            val session = GpuSession(context, TexturePool(budget), ProgramCache.assets(InstrumentationRegistry.getInstrumentation().context.assets))
            try { block(session) } finally { session.pool.clear() }
        } }
    }
}
