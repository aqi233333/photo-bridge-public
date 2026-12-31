package com.photobridge.engine.color

import android.graphics.Bitmap
import android.graphics.ColorSpace
import com.photobridge.core.model.CubeLut
import com.photobridge.core.model.PipelineLimits
import com.photobridge.core.model.ToneParameters
import com.photobridge.core.model.ViewportSpec

class NativeColorFailure(
    val code: String,
    val returnCode: Int,
    message: String,
    val failedMethod: String,
) : Exception(message)

interface CpuRenderAdapters {
    fun current(): Boolean
    fun applyBase(bitmap: Bitmap)
    fun warp(bitmap: Bitmap): Bitmap
    fun lut(index: Int): FloatArray
}

object NativeColor {
    const val ALGORITHM_VERSION = "photobridge-global-srgb8-v3"

    init {
        System.loadLibrary("photobridge_color")
    }

    private fun requireNative(
        method: String,
        result: Int,
        invalidCode: String,
        invalidMessage: String,
    ) {
        when (result) {
            0 -> Unit
            -2 -> throw NativeColorFailure(invalidCode, result, "$method: $invalidMessage", method)
            -4 -> throw NativeColorFailure("MEMORY_BUDGET_EXCEEDED", result, "$method: native scratch allocation failed", method)
            -5 -> throw NativeColorFailure("NATIVE_BACKEND_UNAVAILABLE", result, "$method: bitmap pixels could not be accessed", method)
            -6 -> throw NativeColorFailure("NATIVE_BACKEND_FAILED", result, "$method: native processing failed", method)
            else -> error("$method violated the JNI contract (result=$result)")
        }
    }

    private class PipelineCallbacks(private val adapters: CpuRenderAdapters) : CpuRenderAdapters by adapters {
        override fun applyBase(bitmap: Bitmap) {
            adapters.applyBase(bitmap)
            require(bitmap.isMutable && !bitmap.isRecycled && bitmap.config == Bitmap.Config.ARGB_8888)
            require(bitmap.colorSpace == ColorSpace.get(ColorSpace.Named.SRGB)) { "Only StandardSrgb8 is supported" }
            require(bitmap.width.toLong() * bitmap.height <= PipelineLimits.MAX_PIXELS)
        }

        fun fail(stage: Int, result: Int) {
            when (stage) {
                0 -> requireNative("Native global processing", result, "RECIPE_UNSUPPORTED", "tone parameters were rejected")
                1 -> requireNative("Native LUT", result, "ASSET_MISSING_OR_INVALID", "3D LUT samples were rejected")
                2 -> requireNative("Native USM", result, "RECIPE_UNSUPPORTED", "sharpen amount was rejected")
                else -> error("Unknown native CPU render stage $stage")
            }
        }
    }

    fun runPipeline(
        bitmap: Bitmap,
        parameters: ToneParameters,
        warp: Boolean,
        tables: List<CubeLut>,
        amounts: DoubleArray,
        baseWidth: Int,
        baseHeight: Int,
        width: Int,
        height: Int,
        viewport: ViewportSpec,
        adapters: CpuRenderAdapters,
    ): Bitmap = checkNotNull(
        nativeRunPipeline(bitmap, parameters.toNative(), warp, tables.map { it.size }.toIntArray(), amounts,
            intArrayOf(baseWidth, baseHeight, width, height, viewport.turns,
                if (viewport.flipH) 1 else 0, if (viewport.flipV) 1 else 0),
            doubleArrayOf(viewport.left, viewport.top, viewport.right, viewport.bottom), viewport.aspect != null,
            PipelineCallbacks(adapters)),
    ) { "CPU pipeline returned no bitmap or error" }

    @JvmStatic private external fun nativeRunPipeline(
        bitmap: Bitmap,
        tone: DoubleArray,
        warp: Boolean,
        lutSizes: IntArray,
        lutAmounts: DoubleArray,
        viewportGeometry: IntArray,
        viewportBounds: DoubleArray,
        viewportHasAspect: Boolean,
        adapters: PipelineCallbacks,
    ): Bitmap?

    fun apply(
        bitmap: Bitmap,
        parameters: ToneParameters,
        deferSharpen: Boolean = false,
        isCurrent: () -> Boolean = {
            true
        },
    ) {
        require(bitmap.isMutable && !bitmap.isRecycled && bitmap.config == Bitmap.Config.ARGB_8888)
        require(bitmap.colorSpace == ColorSpace.get(ColorSpace.Named.SRGB)) { "Only StandardSrgb8 is supported" }
        require(bitmap.width.toLong() * bitmap.height <= PipelineLimits.MAX_PIXELS)
        val values = parameters.toNative().apply { if (deferSharpen) this[ToneParameters.NativeLayout.SHARPEN] = 0.0 }
        if (!isCurrent()) throw java.util.concurrent.CancellationException()
        val result = nativeApply(bitmap, values, FloatArray(0))
        requireNative("Native global processing", result, "RECIPE_UNSUPPORTED", "tone parameters were rejected")
    }

    @JvmStatic private external fun nativeApply(
        bitmap: Bitmap,
        parameters: DoubleArray,
        masks: FloatArray,
    ): Int

    fun applyLut(
        bitmap: Bitmap,
        lut: CubeLut,
        amount: Double,
    ) {
        require(bitmap.isMutable && !bitmap.isRecycled && bitmap.config == Bitmap.Config.ARGB_8888)
        require(bitmap.colorSpace == ColorSpace.get(ColorSpace.Named.SRGB))
        require(amount.isFinite() && amount in 0.0..1.0)
        val result = nativeLut(bitmap, lut.size, lut.copySamples(), amount)
        requireNative("Native LUT", result, "ASSET_MISSING_OR_INVALID", "3D LUT samples were rejected")
    }

    @JvmStatic private external fun nativeLut(
        bitmap: Bitmap,
        size: Int,
        samples: FloatArray,
        amount: Double,
    ): Int

    fun finishSharpen(
        bitmap: Bitmap,
        amount: Double,
    ) {
        require(bitmap.isMutable && !bitmap.isRecycled && bitmap.config == Bitmap.Config.ARGB_8888 && bitmap.colorSpace?.isSrgb == true)
        require(amount.isFinite() && amount in 0.0..200.0)
        if (amount <= 0.01) return
        val result = nativeSharpen(bitmap, amount)
        requireNative("Native USM", result, "RECIPE_UNSUPPORTED", "sharpen amount was rejected")
    }

    @JvmStatic private external fun nativeSharpen(
        bitmap: Bitmap,
        amount: Double,
    ): Int
}
