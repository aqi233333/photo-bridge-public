package com.photobridge.stitch.nativebridge

class NativeResult {
    @JvmField
    var code: String? = null

    @JvmField
    var message: String? = null

    @JvmField
    var argb: IntArray? = null

    @JvmField
    var width: Int = 0

    @JvmField
    var height: Int = 0

    @JvmField
    var frames: Array<IntArray>? = null

    @JvmField
    var frameWidths: IntArray? = null

    @JvmField
    var frameHeights: IntArray? = null

    @JvmField
    var transforms: DoubleArray? = null

    @JvmField
    var pairs: DoubleArray? = null

    @JvmField
    var canvasWidth: Int = 0

    @JvmField
    var canvasHeight: Int = 0

    @JvmField
    var referenceIndex: Int = -1

    @JvmField
    var rejectedMask: Long = 0L

    @JvmField
    var offsetX: Double = 0.0

    @JvmField
    var offsetY: Double = 0.0

    @JvmField
    var workingWidth: Int = 0

    @JvmField
    var workingHeight: Int = 0

    @JvmField
    var totalMs: Double = 0.0

    @JvmField
    var backend: String = "cpu"

    @JvmField
    var fallbackReason: String? = null
}
