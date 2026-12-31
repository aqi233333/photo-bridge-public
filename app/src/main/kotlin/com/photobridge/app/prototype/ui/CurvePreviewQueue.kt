package com.photobridge.app.prototype.ui

internal class CurvePreviewQueue {
    private var pending = false
    private var finalRequested = false
    private var nextAllowed = 0L

    fun changed() {
        pending = true
    }

    fun finish() {
        if (pending) finalRequested = true
    }

    fun reset() {
        pending = false
        finalRequested = false
        nextAllowed = 0L
    }

    fun poll(now: Long, rendering: Boolean): Long? {
        if (!pending || rendering) return null
        if (!finalRequested && now < nextAllowed) return nextAllowed - now
        pending = false
        finalRequested = false
        nextAllowed = now + 80L
        return 0L
    }
}
