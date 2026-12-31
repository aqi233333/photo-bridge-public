package com.photobridge.engine.color

import android.graphics.Bitmap
import android.os.Looper
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.model.FaceMesh
import com.photobridge.core.model.PipelineLimits
import java.util.concurrent.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object PortraitAutoHeal {
    const val ALGORITHM = PortraitBlemishRepair.ALGORITHM
    private val oval =
        intArrayOf(
            10,
            338,
            297,
            332,
            284,
            251,
            389,
            356,
            454,
            323,
            361,
            288,
            397,
            365,
            379,
            378,
            400,
            377,
            152,
            148,
            176,
            149,
            150,
            136,
            172,
            58,
            132,
            93,
            234,
            127,
            162,
            21,
            54,
            103,
            67,
            109,
        )

    fun workingBytes(
        width: Int,
        height: Int,
    ): Long {
        require(width in 32..PipelineLimits.MAX_DIMENSION && height in 32..PipelineLimits.MAX_DIMENSION)
        val scale = minOf(1.0, 2048.0 / maxOf(width, height))
        val mw = maxOf(32, (width * scale).roundToInt())
        val mh = maxOf(32, (height * scale).roundToInt())
        return width.toLong() * height * 112 + mw.toLong() * mh * 44 + 3L * 1024 * 1024
    }

    fun applyToPrivate(
        bitmap: Bitmap,
        face: FaceMesh,
        segmentation: ColorMatchSegmentation,
        strength: Double,
        toneStrength: Double = 0.0,
        corrected: Boolean = false,
        faceAmount: Double = 1.0,
        neckAmount: Double = 1.0,
        maxWorkingBytes: Long,
        alphaFactor: FloatArray? = null,
        isCurrent: () -> Boolean,
    ) {
        check(Looper.myLooper() != Looper.getMainLooper())
        require(bitmap.isMutable && !bitmap.isRecycled && bitmap.config == Bitmap.Config.ARGB_8888 && bitmap.colorSpace?.isSrgb == true)
        require(strength.isFinite() && strength in 0.0..1.0)
        require(faceAmount.isFinite() && faceAmount in 0.0..1.0 && neckAmount.isFinite() && neckAmount in 0.0..1.0)
        require(toneStrength.isFinite() && toneStrength in 0.0..1.0)
        if (strength <= 0.0 && (!corrected || toneStrength <= 0.0)) return

        fun current() {
            if (!isCurrent() || Thread.currentThread().isInterrupted) throw CancellationException()
        }
        current()
        if (maxWorkingBytes <= 0 || workingBytes(bitmap.width, bitmap.height) > maxWorkingBytes) {
            throw PortraitSkinLimit("MEMORY_BUDGET_EXCEEDED", "Auto-blemish scratch exceeds the request budget")
        }
        try {
            val mask = PortraitSkinMask(isCurrent).build(bitmap, face, segmentation)
            current()
            val protect = NativePortraitSkin.skinProtection(face.copyCoordinates(), bitmap.width, bitmap.height)
            require(protect.size == bitmap.width * bitmap.height) { "Auto-blemish protection size mismatch" }
            val w = bitmap.width
            val h = bitmap.height
            val skin = FloatArray(w * h)
            for (y in 0 until h) {
                current()
                val my = min(mask.height - 1, y * mask.height / h)
                require(alphaFactor == null || alphaFactor.size == mask.width * mask.height) { "Local protect factor size mismatch" }
                for (x in 0 until w) {
                    val mx = min(mask.width - 1, x * mask.width / w)
                    val base = mask.weights[my * mask.width + mx]
                    skin[y * w + x] =
                        if (alphaFactor == null) base else base * alphaFactor[my * mask.width + mx]
                }
            }
            val pixels = IntArray(w * h)
            bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
            val xyz = face.copyCoordinates()
            var minX = Double.MAX_VALUE
            var maxX = -Double.MAX_VALUE
            for (n in oval) {
                val x = xyz[n * 3].toDouble() * w
                minX = min(minX, x)
                maxX = max(maxX, x)
            }
            val faceWidth = max(8.0, maxX - minX)
            val repaired =
                PortraitBlemishRepair.repair(
                    pixels,
                    w,
                    h,
                    skin,
                    protect,
                    strength,
                    faceWidth,
                    toneStrength,
                    corrected,
                    isCurrent,
                )
            if (corrected && (faceAmount != 1.0 || neckAmount != 1.0)) {
                val chin = xyz[152 * 3 + 1] * h - .5
                val chin0 = chin - faceWidth * .04
                val chin1 = chin + faceWidth * .12
                for (y in 0 until h) {
                    current()
                    val t = ((y - chin0) / (chin1 - chin0)).coerceIn(0.0, 1.0)
                    val neck = t * t * (3 - 2 * t)
                    val amount = faceAmount * (1 - neck) + neckAmount * neck
                    for (x in 0 until w) {
                        val i = y * w + x
                        val old = pixels[i]
                        val changed = repaired[i]

                        fun mix(shift: Int) =
                            (
                                (((old ushr shift) and 255) + (((changed ushr shift) and 255) - ((old ushr shift) and 255)) * amount)
                                    .roundToInt()
                            ).coerceIn(
                                0,
                                255,
                            )
                        repaired[i] = (old and (0xff shl 24)) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
                    }
                }
            }
            current()
            bitmap.setPixels(repaired, 0, w, 0, 0, w, h)
        } catch (e: OutOfMemoryError) {
            throw PortraitSkinLimit("MEMORY_BUDGET_EXCEEDED", "Auto-blemish allocation failed", e)
        }
    }
}
