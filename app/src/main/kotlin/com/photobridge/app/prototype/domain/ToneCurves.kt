package com.photobridge.app.prototype.domain

import com.photobridge.core.model.ToneCurve
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

object ToneCurves {
    const val SAMPLES = 33

    fun active(recipe: Recipe): Boolean =
        recipe.toneCurve != ToneCurve.IDENTITY ||
            recipe.redCurve != ToneCurve.IDENTITY ||
            recipe.greenCurve != ToneCurve.IDENTITY ||
            recipe.blueCurve != ToneCurve.IDENTITY

    fun hslGamma(amount: Float): Double = (1.0 + amount * 0.008).coerceIn(0.35, 2.2)

    fun hslValue(amount: Float, x: Float): Float =
        x.coerceIn(0f, 1f).toDouble().pow(1.0 / hslGamma(amount)).toFloat()

    fun sampleHsl(amount: Float, count: Int = SAMPLES): FloatArray = FloatArray(count) { i ->
        hslValue(amount, i.toFloat() / (count - 1))
    }

    fun hslAmountAt(x: Float, y: Float): Float {
        val xx = x.coerceIn(0.08f, 0.92f).toDouble()
        val yy = y.coerceIn(0.01f, 0.99f).toDouble()
        val k = ln(xx) / ln(yy)
        if (k <= 0.35) return -100f
        val c = ((k - 1.0) / 0.008).coerceIn(-100.0, 100.0)
        return c.roundToInt().coerceIn(-100, 100).toFloat()
    }
}
