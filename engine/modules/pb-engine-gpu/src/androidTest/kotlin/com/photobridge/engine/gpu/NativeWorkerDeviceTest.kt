package com.photobridge.engine.gpu

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.photobridge.engine.gpu.context.GpuThread
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class NativeWorkerDeviceTest {
    @Test fun nativeOwnerAndNestedSubmission() {
        val caller = Thread.currentThread()
        GpuThread.open().use { gpu ->
            assertFalse(gpu.isCurrentThread())
            gpu.submit { outer ->
                assertTrue(gpu.isCurrentThread())
                assertNotSame(caller, Thread.currentThread())
                assertEquals("photobridge-gpu-ndk", Thread.currentThread().name)
                gpu.submit { inner -> assertSame(outer, inner) }
            }
        }
    }

    @Test fun exceptionPreservesIdentityAndNextTaskRuns() {
        GpuThread.open().use { gpu ->
            val expected = IllegalArgumentException("sentinel")
            try { gpu.submit<Unit> { throw expected }; fail("Missing task failure") }
            catch (actual: IllegalArgumentException) { assertSame(expected, actual) }
            assertEquals(42, gpu.submit { 42 })
        }
    }

    @Test fun callerInterruptionCancelsTaskWithoutPoisoningNextTask() {
        GpuThread.open().use { gpu ->
            val entered = CountDownLatch(1)
            val finished = CountDownLatch(1)
            val cancelled = AtomicBoolean()
            val failure = AtomicReference<Throwable>()
            val caller = Thread {
                try {
                    gpu.submit {
                        entered.countDown()
                        try { CountDownLatch(1).await(5, TimeUnit.SECONDS) }
                        catch (_: InterruptedException) { Thread.currentThread().interrupt() }
                        finally { finished.countDown() }
                    }
                } catch (_: CancellationException) { cancelled.set(Thread.currentThread().isInterrupted) }
                catch (error: Throwable) { failure.set(error) }
            }
            caller.start()
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                caller.interrupt()
                caller.join(5_000)
                assertFalse(caller.isAlive)
                assertNull(failure.get())
                assertTrue(cancelled.get())
                assertTrue(finished.await(5, TimeUnit.SECONDS))
                assertFalse(gpu.submit { Thread.currentThread().isInterrupted })
            } finally { caller.interrupt(); caller.join(5_000) }
        }
    }

    @Test fun ownerCanRequestCloseAndCallerCanWaitForTeardown() {
        val gpu = GpuThread.open()
        assertEquals(7, gpu.submit { gpu.close(); 7 })
        gpu.close()
        try { gpu.submit { 0 }; fail("Closed lane accepted a task") }
        catch (_: IllegalStateException) { }
        GpuThread.open().use { next -> assertTrue(next.submit { it.capabilities.glesVersion >= 30 }) }
    }
}
