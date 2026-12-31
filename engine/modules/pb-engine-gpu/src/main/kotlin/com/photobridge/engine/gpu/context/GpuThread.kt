package com.photobridge.engine.gpu.context

import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.GpuFailure
import java.io.Closeable
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask

internal class GpuThread private constructor(
    private val bindContext: (GpuContext) -> Unit,
) : Closeable {
    private val worker = NativeGpu.createWorker()

    @Volatile private var closed = false

    private var context: GpuContext? = null
    private var generation = 0

    fun <T> submit(block: (GpuContext) -> T): T {
        check(!closed) { "GpuThread is closed" }
        if (isCurrentThread()) return runTask(block)
        val future = FutureTask(Callable { runTask(block) })
        check(NativeGpu.postFuture(worker, future)) { "Native GPU worker is closed" }
        return try {
            future.get()
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } catch (e: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            throw CancellationException()
        }
    }

    private fun <T> runTask(block: (GpuContext) -> T): T {
        val taskContext = try {
            ensureContext().also { drainErrors() }
        } catch (failure: GpuFailure) {
            if (failure.code == GpuFailure.Code.CONTEXT_LOST) loseContext()
            throw failure
        }
        try {
            return block(taskContext)
        } catch (failure: GpuFailure) {
            if (failure.code == GpuFailure.Code.CONTEXT_LOST) loseContext()
            throw failure
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            if (lastError() == GL_CONTEXT_LOST) {
                loseContext()
                throw GpuFailure(GpuFailure.Code.CONTEXT_LOST, "GL context lost", t)
            }
            throw t
        }
    }

    private fun ensureContext(): GpuContext {
        val existing = context
        if (existing != null) {
            bindContext(existing)
            return existing
        }
        val created = GpuContext.create(generation)
        context = created
        return created
    }

    private fun drainErrors() {
        if (NativeGpu.takeError() == GL_CONTEXT_LOST) {
            throw GpuFailure(GpuFailure.Code.CONTEXT_LOST, "GL context lost before the task started")
        }
    }

    private fun lastError(): Int = NativeGpu.takeError()

    private fun loseContext() {
        val lost = context ?: return
        context = null
        generation += 1
        lost.close()
    }

    internal fun simulateContextLoss() {
        submit { loseContext() }
    }

    internal fun isCurrentThread(): Boolean = NativeGpu.workerIsCurrent(worker)

    override fun close() {
        closed = true
        NativeGpu.closeWorker(worker, 5_000)
    }

    companion object {
        private const val GL_CONTEXT_LOST = 0x0507

        fun open(bindContext: (GpuContext) -> Unit = GpuContext::makeCurrent): GpuThread =
            GpuThread(bindContext).also { thread ->
                try {
                    thread.submit { it.generation }
                } catch (t: Throwable) {
                    thread.close()
                    throw t
                }
            }
    }
}
