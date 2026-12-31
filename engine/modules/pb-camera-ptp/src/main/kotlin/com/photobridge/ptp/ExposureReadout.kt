package com.photobridge.ptp

import java.util.Locale

fun isFlexibleSpotFocusArea(value: Long?): Boolean =
    value != null && (value in 0x101L..0x104L || value in 0x204L..0x207L)

data class ExposureReadout(
    val iso: Long? = null,
    val aperture: Long? = null,
    val shutter: Long? = null,
    val focusArea: Long? = null,
    val whiteBalance: Long? = null,
    val creativeStyle: Long? = null,
    val focalLengthMm: Int? = null,
) {
    val spotFocus: Boolean
        get() = isFlexibleSpotFocusArea(focusArea)

    val whiteBalanceText: String get() = whiteBalanceLabel(whiteBalance)
    val creativeStyleText: String get() = creativeStyleLabel(creativeStyle)

    val isoText: String get() = when {
        iso == null || iso == 0L -> "—"
        (iso and 0xFFFFFF) == 0xFFFFFFL -> "AUTO"
        else -> (iso and 0xFFFFFF).toString()
    }
    val apertureText: String get() = aperture?.takeIf { it > 0 }?.let {
        "f/" + String.format(Locale.US, "%.1f", it / 100.0).removeSuffix(".0")
    } ?: "—"
    val shutterSeconds: Double? get() {
        val value = shutter ?: return null
        if (value == 0L) return null
        val n = (value ushr 16) and 65535
        val d = value and 65535
        if (n <= 0L || d <= 0L) return null
        return n.toDouble() / d
    }
    val shutterText: String get() {
        val value = shutter ?: return "—"
        if (value == 0L) return "BULB"
        val n = (value ushr 16) and 65535
        val d = value and 65535
        if (n == 0L || d == 0L) return "—"
        if (n == 1L && d > 1L) return "1/$d s"
        if (d % n == 0L && d > n) return "1/${d / n} s"
        return String.format(Locale.US, "%.3f", n.toDouble() / d).trimEnd('0').trimEnd('.') + " s"
    }
    val focalLengthText: String get() = focalLengthMm?.takeIf { it > 0 }?.let { "${it}mm" } ?: "—"
}
