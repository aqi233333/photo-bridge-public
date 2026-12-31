package com.photobridge.app.diagnostics

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.photobridge.ptp.PtpEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

class MaintenanceReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in ACTIONS) return
        val pending = goAsync()
        val app = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            try {
                when (intent.action) {
                    ACTION_DISCONNECT ->
                        PtpEngine.get(app, PtpEngine.Config(File(app.filesDir, "camera"))).disconnect()
                    ACTION_LOG_BUNDLE -> Diagnostics.bundle("adb-request")
                }
                pending.setResultCode(Activity.RESULT_OK)
            } catch (e: Exception) {
                Diagnostics.event("maintenance", e.stackTraceToString())
                pending.setResultCode(Activity.RESULT_CANCELED)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_DISCONNECT = "com.photobridge.app.DISCONNECT"
        const val ACTION_LOG_BUNDLE = "com.photobridge.app.LOG_BUNDLE"
        private val ACTIONS = setOf(ACTION_DISCONNECT, ACTION_LOG_BUNDLE)
    }
}
