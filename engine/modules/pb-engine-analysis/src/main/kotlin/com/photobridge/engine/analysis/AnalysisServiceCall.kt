package com.photobridge.engine.analysis

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.SystemClock
import com.photobridge.core.render.RenderLimit
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal class AnalysisServiceCall(
    context: Context,
    private val onStarted: ((Int) -> Unit)? = null,
) {
    private val app = context.applicationContext

    fun call(
        bytes: ByteArray,
        sourceHash: String,
        profile: String,
        operation: Int,
        isCurrent: () -> Boolean,
    ): Bundle {
        val id = UUID.randomUUID().toString()
        val done = CountDownLatch(1)
        val result = AtomicReference<Bundle?>()
        val protocol = Any()
        var closed = false
        var remote: Messenger? = null
        var binder: IBinder? = null

        fun failure(code: String) {
            if (result.compareAndSet(null, Bundle().apply { putString("error", code) })) done.countDown()
        }
        val death = IBinder.DeathRecipient { failure("ANALYSIS_PROCESS_DIED") }
        val reply =
            Messenger(
                object : Handler(Looper.getMainLooper()) {
                    override fun handleMessage(message: Message) {
                        if (synchronized(protocol) { closed }) return
                        val data = message.data
                        if (data.getString("id") != id) return
                        if (data.getString("process") != "${app.packageName}:analysis" ||
                            data.getInt("pid") == Process.myPid()
                        ) {
                            failure("ANALYSIS_PROCESS_INVALID")
                            return
                        }
                        if (message.what ==
                            AnalysisWire.STARTED
                        ) {
                            runCatching { onStarted?.invoke(data.getInt("pid")) }.onFailure { failure("ANALYSIS_OBSERVER_FAILED") }
                        } else if (message.what == AnalysisWire.RESULT && result.compareAndSet(null, data)) {
                            done.countDown()
                        }
                    }
                },
            )
        val connection =
            object : ServiceConnection {
                override fun onServiceConnected(
                    name: ComponentName,
                    service: IBinder,
                ) = synchronized(protocol) {
                    if (closed) return@synchronized
                    binder = service
                    runCatching {
                        service.linkToDeath(death, 0)
                        remote = Messenger(service)
                        remote!!.send(
                            Message.obtain(null, operation).apply {
                                replyTo = reply
                                data =
                                    Bundle().apply {
                                        putString("id", id)
                                        putString("source", sourceHash)
                                        putByteArray("image", bytes)
                                    }
                            },
                        )
                    }.onFailure { failure("ANALYSIS_PROCESS_DIED") }
                    Unit
                }

                override fun onServiceDisconnected(name: ComponentName) {
                    failure("ANALYSIS_PROCESS_DIED")
                }

                override fun onBindingDied(name: ComponentName) {
                    failure("ANALYSIS_PROCESS_DIED")
                }

                override fun onNullBinding(name: ComponentName) {
                    failure("ANALYSIS_BIND_FAILED")
                }
            }
        var bound = false
        var successful = false
        try {
            bound = app.bindService(Intent(app, PortraitAnalysisService::class.java), connection, Context.BIND_AUTO_CREATE)
            if (!bound) throw RenderLimit("ANALYSIS_BIND_FAILED", "Analysis service unavailable")
            val deadline = SystemClock.elapsedRealtime() + 30_000
            while (true) {
                if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
                if (done.await(50, TimeUnit.MILLISECONDS)) break
                if (SystemClock.elapsedRealtime() >=
                    deadline
                ) {
                    throw RenderLimit("ANALYSIS_TIMEOUT", "Analysis exceeded its bounded deadline")
                }
            }
            if (!isCurrent()) throw CancellationException()
            val data = checkNotNull(result.get())
            data.getString("error")?.let { throw RenderLimit(it, "Analysis did not complete") }
            require(data.getString("source") == sourceHash && data.getString("profile") == profile)
            successful = true
            return data
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw CancellationException()
        } finally {
            synchronized(protocol) {
                closed = true
                if (!successful) {
                    runCatching {
                        remote?.send(Message.obtain(null, AnalysisWire.CANCEL).apply { data = Bundle().apply { putString("id", id) } })
                    }
                }
            }
            try {
                if (!successful && binder != null && result.get()?.getString("error") != "ANALYSIS_BUSY") {
                    val end = SystemClock.elapsedRealtime() + 3000
                    while (binder?.isBinderAlive == true && SystemClock.elapsedRealtime() < end) SystemClock.sleep(10)
                    check(binder?.isBinderAlive != true) { "Analysis cancellation did not terminate the dedicated process" }
                }
            } finally {
                runCatching { binder?.unlinkToDeath(death, 0) }
                if (bound) runCatching { app.unbindService(connection) }
            }
        }
    }
}
