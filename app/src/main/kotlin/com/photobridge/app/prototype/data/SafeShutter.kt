package com.photobridge.app.prototype.data

import com.photobridge.ptp.ExposureReadout
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

data class SafeShutterPolicy(
    val cropFactor: Float = 1f,
    val stabilizationStops: Float = 0f,
    val toleranceStops: Float = 0f,
    val manualFocalLengthMm: Int? = null,
) {
    fun sanitized(): SafeShutterPolicy = SafeShutterPolicy(
        cropFactor = cropFactor.takeIf { it.isFinite() }?.coerceIn(0.5f, 2f) ?: 1f,
        stabilizationStops = stabilizationStops.takeIf { it.isFinite() }?.coerceIn(0f, 8f) ?: 0f,
        toleranceStops = toleranceStops.takeIf { it.isFinite() }?.coerceIn(0f, 3f) ?: 0f,
        manualFocalLengthMm = manualFocalLengthMm?.takeIf { it in 1..2000 },
    )
}

sealed interface SafeShutterState {
    data object Unknown : SafeShutterState
    data object Safe : SafeShutterState
    data class Slow(
        val currentSeconds: Double,
        val recommendedMaxSeconds: Double,
        val stopsOver: Float,
    ) : SafeShutterState
}

object SafeShutter {
    fun minimumShutterSeconds(focalLengthMm: Int, policy: SafeShutterPolicy): Double {
        val clean = policy.sanitized()
        val focal = focalLengthMm.coerceAtLeast(1).toDouble()
        val crop = clean.cropFactor.toDouble()
        val stops = clean.stabilizationStops.toDouble()
        return 1.0 / (focal * crop * 2.0.pow(stops))
    }

    fun effectiveFocalLength(readout: ExposureReadout, policy: SafeShutterPolicy): Int? =
        policy.sanitized().manualFocalLengthMm ?: readout.focalLengthMm?.takeIf { it > 0 }

    fun evaluate(readout: ExposureReadout, policy: SafeShutterPolicy): SafeShutterState {
        val clean = policy.sanitized()
        val focal = effectiveFocalLength(readout, clean) ?: return SafeShutterState.Unknown
        val current = readout.shutterSeconds?.takeIf { it.isFinite() && it > 0.0 } ?: return SafeShutterState.Unknown
        val recommended = minimumShutterSeconds(focal, clean)
        val stopsOver = log2(current / recommended)
        return if (stopsOver > clean.toleranceStops + 1e-4) {
            SafeShutterState.Slow(current, recommended, stopsOver.toFloat())
        } else {
            SafeShutterState.Safe
        }
    }

    fun formatSeconds(seconds: Double): String {
        if (!seconds.isFinite() || seconds <= 0.0) return "—"
        return if (seconds >= 0.5) {
            String.format(java.util.Locale.US, "%.1fs", seconds)
        } else {
            "1/${(1.0 / seconds).roundToInt().coerceAtLeast(1)}s"
        }
    }

    fun warningText(readout: ExposureReadout, policy: SafeShutterPolicy): String? {
        val slow = evaluate(readout, policy) as? SafeShutterState.Slow ?: return null
        return "安全快门建议 ≤ ${formatSeconds(slow.recommendedMaxSeconds)}，当前 ${formatSeconds(slow.currentSeconds)}"
    }
}
