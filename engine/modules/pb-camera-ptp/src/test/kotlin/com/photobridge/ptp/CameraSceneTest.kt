package com.photobridge.ptp

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraSceneTest {
    @Test fun sonyWhiteBalanceLabelsCoverTheA7r4Choices() {
        assertEquals("自动", whiteBalanceLabel(SonyWhiteBalance.AUTO))
        assertEquals("日光", whiteBalanceLabel(SonyWhiteBalance.DAYLIGHT))
        assertEquals("白炽灯", whiteBalanceLabel(SonyWhiteBalance.TUNGSTEN))
        assertEquals("阴天", whiteBalanceLabel(SonyWhiteBalance.CLOUDY))
        assertEquals("阴影", whiteBalanceLabel(SonyWhiteBalance.SHADE))
        assertEquals("自定义 2", whiteBalanceLabel(SonyWhiteBalance.CUSTOM_2))
        assertEquals("—", whiteBalanceLabel(0x9999L))
        assertEquals("—", whiteBalanceLabel(null))
    }

    @Test fun creativeStyleLabelsFollowSonyMenuOrder() {
        assertEquals("标准", creativeStyleLabel(SonyCreativeStyle.STANDARD))
        assertEquals("人像", creativeStyleLabel(SonyCreativeStyle.PORTRAIT))
        assertEquals("风景", creativeStyleLabel(SonyCreativeStyle.LANDSCAPE))
        assertEquals("落日", creativeStyleLabel(SonyCreativeStyle.SUNSET))
        assertEquals("夜景", creativeStyleLabel(SonyCreativeStyle.NIGHT_SCENE))
        assertEquals("黑白", creativeStyleLabel(SonyCreativeStyle.BLACK_AND_WHITE))
        assertEquals("风格盒 1", creativeStyleLabel(SonyCreativeStyle.STYLE_BOX_1))
        assertEquals("风格盒 6", creativeStyleLabel(19L))
        assertEquals("—", creativeStyleLabel(20L))
    }

    @Test fun exposureReadoutIncludesWhiteBalanceAndCreativeStyle() {
        val readout = ExposureReadout(
            iso = 800,
            aperture = 280,
            shutter = 0x0001001e,
            whiteBalance = SonyWhiteBalance.TUNGSTEN,
            creativeStyle = SonyCreativeStyle.NIGHT_SCENE,
        )
        assertEquals("白炽灯", readout.whiteBalanceText)
        assertEquals("夜景", readout.creativeStyleText)
        assertEquals("f/2.8", readout.apertureText)
        assertEquals("1/30 s", readout.shutterText)
    }

    @Test fun sceneReadoutSummaryJoinsAllFiveValues() {        val readout = ExposureReadout(
            iso = 100,
            aperture = 280,
            shutter = 0x000100c8,
            whiteBalance = SonyWhiteBalance.AUTO,
            creativeStyle = SonyCreativeStyle.PORTRAIT,
        )
        assertEquals("f/2.8 · 1/200 s · 100 · 自动 · 人像", sceneReadoutSummary(readout))
        assertEquals("f/2.8", formatApertureValue(280))
        assertEquals("f/8", formatApertureValue(800))
    }
}
