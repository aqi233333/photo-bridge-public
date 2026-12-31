package com.photobridge.ptp

import java.util.Locale
import kotlin.math.abs

object SonyWhiteBalance {
    const val AUTO = 0x0002L
    const val DAYLIGHT = 0x0004L
    const val TUNGSTEN = 0x0006L
    const val FLASH = 0x0007L
    const val FLUORESCENT_WARM_WHITE = 0x8001L
    const val FLUORESCENT_COOL_WHITE = 0x8002L
    const val FLUORESCENT_DAY_WHITE = 0x8003L
    const val FLUORESCENT_DAYLIGHT = 0x8004L
    const val CLOUDY = 0x8010L
    const val SHADE = 0x8011L
    const val COLOR_TEMPERATURE = 0x8012L
    const val CUSTOM_1 = 0x8020L
    const val CUSTOM_2 = 0x8021L
    const val CUSTOM_3 = 0x8022L
    const val UNDERWATER_AUTO = 0x8030L
}

object SonyCreativeStyle {
    const val STANDARD = 1L
    const val VIVID = 2L
    const val NEUTRAL = 3L
    const val CLEAR = 4L
    const val DEEP = 5L
    const val LIGHT = 6L
    const val PORTRAIT = 7L
    const val LANDSCAPE = 8L
    const val SUNSET = 9L
    const val NIGHT_SCENE = 10L
    const val AUTUMN_LEAVES = 11L
    const val BLACK_AND_WHITE = 12L
    const val SEPIA = 13L
    const val STYLE_BOX_1 = 14L
}

fun whiteBalanceLabel(value: Long?): String = when (value) {
    SonyWhiteBalance.AUTO -> "自动"
    SonyWhiteBalance.DAYLIGHT -> "日光"
    SonyWhiteBalance.TUNGSTEN -> "白炽灯"
    SonyWhiteBalance.FLASH -> "闪光灯"
    SonyWhiteBalance.FLUORESCENT_WARM_WHITE -> "荧光灯·暖白"
    SonyWhiteBalance.FLUORESCENT_COOL_WHITE -> "荧光灯·冷白"
    SonyWhiteBalance.FLUORESCENT_DAY_WHITE -> "荧光灯·日光白"
    SonyWhiteBalance.FLUORESCENT_DAYLIGHT -> "荧光灯·日光"
    SonyWhiteBalance.CLOUDY -> "阴天"
    SonyWhiteBalance.SHADE -> "阴影"
    SonyWhiteBalance.COLOR_TEMPERATURE -> "色温 / 滤色片"
    SonyWhiteBalance.CUSTOM_1 -> "自定义 1"
    SonyWhiteBalance.CUSTOM_2 -> "自定义 2"
    SonyWhiteBalance.CUSTOM_3 -> "自定义 3"
    SonyWhiteBalance.UNDERWATER_AUTO -> "水下自动"
    else -> "—"
}

fun creativeStyleLabel(value: Long?): String {
    val v = value ?: return "—"
    return when (v) {
        SonyCreativeStyle.STANDARD -> "标准"
        SonyCreativeStyle.VIVID -> "鲜艳"
        SonyCreativeStyle.NEUTRAL -> "中性"
        SonyCreativeStyle.CLEAR -> "清澈"
        SonyCreativeStyle.DEEP -> "深色"
        SonyCreativeStyle.LIGHT -> "浅色"
        SonyCreativeStyle.PORTRAIT -> "人像"
        SonyCreativeStyle.LANDSCAPE -> "风景"
        SonyCreativeStyle.SUNSET -> "落日"
        SonyCreativeStyle.NIGHT_SCENE -> "夜景"
        SonyCreativeStyle.AUTUMN_LEAVES -> "秋叶"
        SonyCreativeStyle.BLACK_AND_WHITE -> "黑白"
        SonyCreativeStyle.SEPIA -> "棕褐色"
        in SonyCreativeStyle.STYLE_BOX_1..SonyCreativeStyle.STYLE_BOX_1 + 5 ->
            "风格盒 ${v - SonyCreativeStyle.STYLE_BOX_1 + 1}"
        else -> "—"
    }
}

data class SceneSettings(
    val aperture: Double,
    val shutterSeconds: Double,
    val iso: Int,
    val whiteBalance: Long,
    val creativeStyle: Long,
)

data class SceneApplyResult(
    val ok: Boolean,
    val message: String,
    val readout: ExposureReadout = ExposureReadout(),
    val complete: Boolean = ok,
)

internal data class SceneBaseline(
    val aperture: Long? = null,
    val shutter: Long? = null,
    val iso: Long? = null,
    val whiteBalance: Long? = null,
    val creativeStyle: Long? = null,
)

internal fun sceneSettingMatches(camera: SonyCamera, code: Int, value: Long): Boolean {
    if (camera.currentProp(code) != value) return false
    return when (code) {
        0xD229 -> {
            val actual = camera.currentProp(0xD20D)?.let(::shutterSeconds)
            val target = shutterSeconds(value)
            actual != null && target != null && abs(actual - target) < 1e-6
        }
        0xD226 -> value == 0x00FF_FFFFL || camera.currentProp(0xD21E) == value
        else -> true
    }
}

internal fun sceneReadoutSummary(readout: ExposureReadout): String = listOf(
    readout.apertureText,
    readout.shutterText,
    readout.isoText,
    readout.whiteBalanceText,
    readout.creativeStyleText,
).joinToString(" · ")

internal fun formatApertureValue(value: Long): String =
    "f/" + String.format(Locale.US, "%.1f", value / 100.0).removeSuffix(".0")
