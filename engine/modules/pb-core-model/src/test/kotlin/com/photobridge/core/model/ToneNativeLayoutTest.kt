package com.photobridge.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ToneNativeLayoutTest {
    @Test
    fun nativeLayoutIndicesMatchSpecOrder() {
        val named =
            mapOf(
                ToneParameters.NativeLayout.EXPOSURE to "exposure",
                ToneParameters.NativeLayout.TEMPERATURE to "temperature",
                ToneParameters.NativeLayout.TINT to "tint",
                ToneParameters.NativeLayout.BLACK_POINT to "blackPoint",
                ToneParameters.NativeLayout.WHITE_POINT to "whitePoint",
                ToneParameters.NativeLayout.GAMMA to "gamma",
                ToneParameters.NativeLayout.CONTRAST to "contrast",
                ToneParameters.NativeLayout.SATURATION to "saturation",
                ToneParameters.NativeLayout.VIBRANCE to "vibrance",
                ToneParameters.NativeLayout.SHARPEN to "sharpen",
                ToneParameters.NativeLayout.MONOCHROME to "monochrome",
                ToneParameters.NativeLayout.HIGHLIGHTS to "highlights",
                ToneParameters.NativeLayout.SHADOWS to "shadows",
                ToneParameters.NativeLayout.FADE to "fade",
                ToneParameters.NativeLayout.DEHAZE to "dehaze",
                ToneParameters.NativeLayout.CLARITY to "clarity",
                ToneParameters.NativeLayout.VIGNETTE to "vignette",
                ToneParameters.NativeLayout.DENOISE to "denoise",
                ToneParameters.NativeLayout.LIGHT_LIFT to "lightLift",
            )
        assertEquals(ToneParameters.NativeLayout.COUNT, named.size)
        named.forEach { (index, key) -> assertEquals(key, ToneCodec.specs[index].key) }
    }

    @Test
    fun nativeWireCarriesToneThenHslThenCurveLuts() {
        val native = ToneCodec.read(RecipeDocument.empty()).toNative()
        assertEquals(ToneParameters.NativeLayout.TOTAL, native.size)
        assertEquals(43 + 1024 * 4, native.size)
        assertEquals(ToneParameters.NativeLayout.CURVE_START, ToneParameters.NativeLayout.HSL_START + ToneParameters.NativeLayout.HSL_COUNT)
        assertEquals(ToneParameters.NativeLayout.CURVE_COUNT, 1024)
        val curve = native.copyOfRange(ToneParameters.NativeLayout.CURVE_START, ToneParameters.NativeLayout.CHANNEL_CURVE_START)
        curve.forEachIndexed { i, y -> assertEquals(i.toDouble() / 1023.0, y, 1e-9) }
        for (channel in 0 until ToneParameters.NativeLayout.CHANNEL_COUNT) {
            val start = ToneParameters.NativeLayout.CHANNEL_CURVE_START + channel * ToneParameters.NativeLayout.CHANNEL_CURVE_COUNT
            val lut = native.copyOfRange(start, start + ToneParameters.NativeLayout.CHANNEL_CURVE_COUNT)
            lut.forEachIndexed { i, y -> assertEquals(i.toDouble() / 1023.0, y, 1e-9) }
        }
    }

    @Test
    fun curveControlPointsRoundTripAndShape() {
        val points = listOf(ToneCurvePoint(0.0, 0.0), ToneCurvePoint(0.25, 0.4), ToneCurvePoint(0.75, 0.65), ToneCurvePoint(1.0, 1.0))
        val doc = ToneCodec.updateCurve(RecipeDocument.empty(), points)
        val read = ToneCodec.read(doc)
        assertEquals(points, read.curve)
        val native = read.toNative()
        assertEquals(0.0, native[ToneParameters.NativeLayout.CURVE_START], 1e-9)
        assertEquals(1.0, native[ToneParameters.NativeLayout.CHANNEL_CURVE_START - 1], 1e-9)
        val mid = native[ToneParameters.NativeLayout.CURVE_START + 256]
        assertEquals(0.4, mid, 0.02)
        val compiled = ToneCodec.compile(doc)
        assertEquals(points, compiled.curve)
    }

    @Test
    fun channelCurvesRoundTripAndOccupyIndependentLuts() {
        val red = listOf(ToneCurvePoint(0.0, 0.0), ToneCurvePoint(0.25, 0.15), ToneCurvePoint(0.75, 0.9), ToneCurvePoint(1.0, 1.0))
        val green = listOf(ToneCurvePoint(0.0, 0.05), ToneCurvePoint(0.5, 0.5), ToneCurvePoint(1.0, 0.95))
        val blue = listOf(ToneCurvePoint(0.0, 0.0), ToneCurvePoint(0.5, 0.6), ToneCurvePoint(1.0, 1.0))
        var doc = ToneCodec.updateChannelCurve(RecipeDocument.empty(), 0, red)
        doc = ToneCodec.updateChannelCurve(doc, 1, green)
        doc = ToneCodec.updateChannelCurve(doc, 2, blue)
        val read = ToneCodec.read(doc)
        assertEquals(red, read.channelCurve(0))
        assertEquals(green, read.channelCurve(1))
        assertEquals(blue, read.channelCurve(2))
        assertEquals(ToneCurve.IDENTITY, read.curve)
        val native = read.toNative()
        val redStart = ToneParameters.NativeLayout.CHANNEL_CURVE_START
        val greenStart = redStart + ToneParameters.NativeLayout.CHANNEL_CURVE_COUNT
        val blueStart = greenStart + ToneParameters.NativeLayout.CHANNEL_CURVE_COUNT
        assertEquals(0.15, native[redStart + 256], 0.015)
        assertEquals(0.05, native[greenStart], 1e-9)
        assertEquals(0.6, native[blueStart + 512], 0.015)
        val compiled = ToneCodec.compile(doc)
        assertEquals(red, compiled.channelCurve(0))
        assertEquals(green, compiled.channelCurve(1))
        assertEquals(blue, compiled.channelCurve(2))
        val copied = ToneCodec.copyBasic(RecipeDocument.empty(), doc)
        assertEquals(red, ToneCodec.read(copied).channelCurve(0))
        assertEquals(blue, ToneCodec.read(copied).channelCurve(2))
    }
}
