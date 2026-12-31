package com.photobridge.core.render

import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

object ImageWorkAdmission {
    private val lock = ReentrantLock(true)

    fun <T> run(
        isCurrent: () -> Boolean = { true },
        work: () -> T,
    ): T {
        fun current() {
            if (Thread.currentThread().isInterrupted || !isCurrent()) throw CancellationException("Image work cancelled")
        }
        current()
        try {
            while (!lock.tryLock(50, TimeUnit.MILLISECONDS)) current()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw CancellationException("Image work wait interrupted")
        }
        try {
            current()
            return work()
        } finally {
            lock.unlock()
        }
    }
}
