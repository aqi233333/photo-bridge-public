@file:JvmName("NativeStitch")

package com.photobridge.stitch.nativebridge


@Suppress("unused")
private val libraryLoaded: Boolean = run {
    System.loadLibrary("pbstitch")
    true
}

interface NativeCallbacks {
    fun onProgress(stage: String, fraction: Double)
    fun isCancelled(): Boolean
}

external fun nativeStitch(
    frames: Array<IntArray>,
    widths: IntArray,
    heights: IntArray,
    workingLongEdge: Int,
    maxFrames: Int,
    featherFraction: Double,
    featherMinPx: Double,
    fillArgb: Int,
    maxOutputPixels: Long,
    mode: Int,
    exposureBlend: Int,
    astroBlend: Int,
    alignInts: IntArray,
    alignDoubles: DoubleArray,
    useGpu: Boolean,
    requireGpu: Boolean,
    gpuMinOutputPixels: Long,
    callbacks: NativeCallbacks?,
): NativeResult

external fun nativePlan(
    frames: Array<IntArray>,
    widths: IntArray,
    heights: IntArray,
    workingLongEdge: Int,
    maxFrames: Int,
    featherFraction: Double,
    featherMinPx: Double,
    fillArgb: Int,
    maxOutputPixels: Long,
    mode: Int,
    exposureBlend: Int,
    astroBlend: Int,
    alignInts: IntArray,
    alignDoubles: DoubleArray,
    callbacks: NativeCallbacks?,
): NativeResult

external fun nativeComposite(
    frames: Array<IntArray>,
    widths: IntArray,
    heights: IntArray,
    transforms: DoubleArray,
    canvasWidth: Int,
    canvasHeight: Int,
    offsetX: Double,
    offsetY: Double,
    referenceIndex: Int,
    rejectedMask: Long,
    mode: Int,
    exposureBlend: Int,
    astroBlend: Int,
    featherFraction: Double,
    featherMinPx: Double,
    fillArgb: Int,
    callbacks: NativeCallbacks?,
): NativeResult

external fun nativeOpenAstro(
    path: String,
    mode: Int,
    exposureBlend: Int,
    astroBlend: Int,
    maxFrames: Int,
    workingLongEdge: Int,
    featherFraction: Double,
    featherMinPx: Double,
    fillArgb: Int,
    maxOutputPixels: Long,
    maxScratchBytes: Long,
    preferGpu: Boolean,
    requireGpu: Boolean,
    minGpuPixels: Long,
    alignInts: IntArray,
    alignDoubles: DoubleArray,
): Long

external fun nativeAddAstro(id: Long, width: Int, height: Int, pixels: IntArray): NativeResult

external fun nativeAddBitmap(id: Long, bitmap: Any, width: Int, height: Int, callbacks: NativeCallbacks?): NativeResult

external fun nativeFinishAstro(id: Long, pngPath: ByteArray?, callbacks: NativeCallbacks?): NativeResult

external fun nativeCloseAstro(id: Long)

external fun nativeAlign(
    referencePixels: IntArray,
    referenceWidth: Int,
    referenceHeight: Int,
    movingPixels: IntArray,
    movingWidth: Int,
    movingHeight: Int,
    alignInts: IntArray,
    alignDoubles: DoubleArray,
): NativeResult
