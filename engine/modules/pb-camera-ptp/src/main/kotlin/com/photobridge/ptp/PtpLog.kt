package com.photobridge.ptp

import android.util.Log

object PtpLog {
    private val mediaReference = Regex(
        """(?i)(?:content://|file:/|/(?:storage|sdcard|data|mnt|Pictures|DCIM)/|\.(?:jpe?g|heic|heif|png|webp|arw|cr[23]|nef|nrw|raf|dng|orf|rw2|tiff?|raw|hif|srw)\b)"""
    )

    fun safeMessage(message: String): String =
        if (mediaReference.containsMatchIn(message)) "[media details omitted]" else message

    @Volatile
    var sink: ((tag: String, message: String) -> Unit)? = null

    fun i(tag: String, message: String) {
        val safe = safeMessage(message)
        Log.i(tag, safe)
        sink?.invoke(tag, safe)
    }

    fun d(tag: String, message: String) {
        val safe = safeMessage(message)
        Log.d(tag, safe)
        sink?.invoke(tag, safe)
    }

    fun w(tag: String, message: String) {
        val safe = safeMessage(message)
        Log.w(tag, safe)
        sink?.invoke(tag, safe)
    }

    fun event(tag: String, message: String) = i(tag, message)
}
