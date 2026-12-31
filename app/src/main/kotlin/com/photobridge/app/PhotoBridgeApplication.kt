package com.photobridge.app

import android.app.Application
import com.photobridge.app.diagnostics.Diagnostics
import com.photobridge.ptp.PtpLog

class PhotoBridgeApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Diagnostics.init(this)
        PtpLog.sink = { tag, message -> Diagnostics.event("ptp", "[$tag] $message") }
    }
}
