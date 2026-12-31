package com.photobridge.app.prototype.ui

import com.photobridge.app.prototype.domain.PreviewAssets
import com.photobridge.ptp.SceneSettings
import com.photobridge.ptp.SonyCreativeStyle
import com.photobridge.ptp.SonyWhiteBalance
import com.photobridge.ptp.creativeStyleLabel
import com.photobridge.ptp.whiteBalanceLabel
import java.util.Locale
import kotlin.math.roundToInt

internal data class SceneProfile(
    val id: String,
    val label: String,
    val desc: String,
    val src: String,
    val apertureValue: Double,
    val shutterValue: Double,
    val isoValue: Int,
    val whiteBalance: Long,
    val creativeStyle: Long,
) {
    val aperture: String get() = String.format(Locale.US, "F%.1f", apertureValue)
    val shutter: String
        get() = if (shutterValue >= 1.0) {
            val seconds = if (shutterValue % 1.0 == 0.0) shutterValue.roundToInt().toString()
            else String.format(Locale.US, "%.1f", shutterValue)
            "${seconds}s"
        } else {
            "1/${(1.0 / shutterValue).roundToInt()}s"
        }
    val iso: String get() = "ISO $isoValue"
    val wb: String get() = whiteBalanceLabel(whiteBalance)
    val style: String get() = creativeStyleLabel(creativeStyle)

    val settings: SceneSettings
        get() = SceneSettings(apertureValue, shutterValue, isoValue, whiteBalance, creativeStyle)
}

internal val SCENES = listOf(
    SceneProfile(
        "portrait", "人像", "大光圈让背景更柔和，人像风格突出自然肤色。适合光线充足的人物近照。", PreviewAssets.FOREST,
        2.8, 1.0 / 200, 100, SonyWhiteBalance.AUTO, SonyCreativeStyle.PORTRAIT,
    ),
    SceneProfile(
        "night_city", "夜景城市", "提高 ISO 并用钨丝灯白平衡呈现冷调夜景。适合拍街灯、建筑和霓虹，拍摄时尽量稳住相机。", PreviewAssets.LAKE,
        2.8, 1.0 / 30, 800, SonyWhiteBalance.TUNGSTEN, SonyCreativeStyle.NIGHT_SCENE,
    ),
    SceneProfile(
        "sunset", "落日", "用日光白平衡和落日风格保留暖色。适合逆光剪影和带晚霞的天空。", PreviewAssets.DUSK,
        4.0, 1.0 / 250, 100, SonyWhiteBalance.DAYLIGHT, SonyCreativeStyle.SUNSET,
    ),
    SceneProfile(
        "landscape", "风光", "用较小光圈扩大清晰范围。适合白天风景和建筑，让前景与远景的细节都更清楚。", PreviewAssets.LAKE,
        8.0, 1.0 / 125, 100, SonyWhiteBalance.DAYLIGHT, SonyCreativeStyle.LANDSCAPE,
    ),
    SceneProfile(
        "mono", "黑白纪实", "使用黑白创意风格突出明暗和线条。适合街头、建筑阴影和强调质感的画面。", PreviewAssets.FOREST,
        5.6, 1.0 / 250, 200, SonyWhiteBalance.AUTO, SonyCreativeStyle.BLACK_AND_WHITE,
    ),
)

private val BASE_PROFILE = SceneProfile(
    "base", "标准", "", PreviewAssets.FOREST,
    2.8, 1.0 / 200, 400, SonyWhiteBalance.AUTO, SonyCreativeStyle.STANDARD,
)

internal fun sceneById(sceneId: String?): SceneProfile? =
    SCENES.firstOrNull { it.id == sceneId }

internal fun profileOf(sceneId: String?): SceneProfile =
    sceneById(sceneId) ?: BASE_PROFILE
