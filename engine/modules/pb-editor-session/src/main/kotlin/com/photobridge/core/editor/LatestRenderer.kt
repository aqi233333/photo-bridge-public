package com.photobridge.core.editor

import java.io.Closeable
import java.util.concurrent.CancellationException
import java.util.concurrent.Executor

class LatestRenderer<R, F>(
    private val executor: Executor,
    private val dispatch: (() -> Unit) -> Unit,
    private val render: (R, () -> Boolean) -> F,
    private val publish: (R, F) -> Unit,
    private val failed: (R, Exception) -> Unit,
    private val discard: (F) -> Unit = {},
) : Closeable {
    private data class Pending<R>(
        val epoch: Long,
        val request: R,
    )

    private val lock = Any()
    private var epoch = 0L
    private var running = false
    private var closed = false
    private var pending: Pending<R>? = null

    fun submit(request: R) {
        var start = false
        synchronized(lock) {
            check(!closed)
            pending = Pending(++epoch, request)
            if (!running) {
                running = true
                start = true
            }
        }
        if (start) executor.execute { drain() }
    }

    fun invalidate() {
        synchronized(lock) {
            epoch++
            pending = null
        }
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            epoch++
            pending = null
        }
    }

    private fun current(id: Long) = synchronized(lock) { !closed && epoch == id }

    private fun drain() {
        try {
            while (true) {
                val work =
                    synchronized(lock) {
                        pending.also {
                            pending = null
                            if (it == null) running = false
                        }
                    } ?: return
                try {
                    val frame = render(work.request) { current(work.epoch) }
                    dispatch {
                        val deliver = synchronized(lock) { current(work.epoch) }
                        if (deliver) publish(work.request, frame) else discard(frame)
                    }
                } catch (_: CancellationException) {
                } catch (e: Exception) {
                    dispatch {
                        val deliver = synchronized(lock) { current(work.epoch) }
                        if (deliver) failed(work.request, e)
                    }
                }
            }
        } finally {
            val restart =
                synchronized(lock) {
                    if (!running) {
                        false
                    } else {
                        running = false
                        !closed && pending != null
                    }
                }
            if (restart) executor.execute { drain() }
        }
    }
}
