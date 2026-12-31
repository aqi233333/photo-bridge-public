package com.photobridge.app.prototype.domain

import com.photobridge.core.model.PortraitShapeParameters
import com.photobridge.core.model.PortraitSkinParameters

enum class SkinParam(
    val label: String,
    val min: Double,
    val max: Double,
    val default: Double = 0.0,
) {
    SMOOTH("磨皮", 0.0, 1.0),
    TEXTURE("纹理", 0.0, 1.0, 0.5),
    WHITEN("美白", 0.0, 1.0),
    ROSY("红润", 0.0, 1.0),
    TEMPERATURE("肤色冷暖", -1.0, 1.0),
    UNIFY("肤色统一", 0.0, 1.0),
    MATTE("哑光", 0.0, 1.0),
    CLARITY("皮肤清晰", -1.0, 1.0),
    FACE_AMOUNT("脸部强度", 0.0, 1.0, 1.0),
    NECK_AMOUNT("颈部强度", 0.0, 1.0, 1.0),
    HEAL("祛斑", 0.0, 1.0),
    HEAL_TONE("祛斑色调", 0.0, 1.0),
    FOREHEAD("额头纹", 0.0, 1.0),
    GLABELLA("川字纹", 0.0, 1.0),
    NASOLABIAL("法令纹", 0.0, 1.0),
    EYE_WRINKLE("鱼尾纹", 0.0, 1.0),
    DARK_CIRCLE("黑眼圈", 0.0, 1.0),
    TEETH("牙齿美白", 0.0, 1.0),
    SCLERA("眼白", 0.0, 1.0),
    EYE_CLARITY("眼神光", 0.0, 1.0),
}

enum class ShapeParam(
    val label: String,
    val min: Double,
    val max: Double,
) {
    SMALL_FACE("小脸", 0.0, 1.0),
    FACE_WIDTH("脸宽", 0.0, 1.0),
    TEMPLE("太阳穴", 0.0, 1.0),
    CHEEK("颧骨", 0.0, 1.0),
    JAW("下颌角", 0.0, 1.0),
    SHORT_FACE("短脸", 0.0, 1.0),
    V_FACE("V 脸", 0.0, 1.0),
    CHIN_LENGTH("下巴长度", -1.0, 1.0),
    CHIN_TUCK("下巴内收", 0.0, 1.0),
    CHIN_POINT("下巴尖", 0.0, 1.0),
    DOUBLE_CHIN("双下巴", 0.0, 1.0),
    JAWLINE("下颌线", 0.0, 1.0),
}

fun PortraitSkinParameters.valueOf(key: SkinParam): Double =
    when (key) {
        SkinParam.SMOOTH -> smooth
        SkinParam.TEXTURE -> texture
        SkinParam.WHITEN -> whiten
        SkinParam.ROSY -> rosy
        SkinParam.TEMPERATURE -> temperature
        SkinParam.UNIFY -> unify
        SkinParam.MATTE -> matte
        SkinParam.CLARITY -> clarity
        SkinParam.FACE_AMOUNT -> faceAmount
        SkinParam.NECK_AMOUNT -> neckAmount
        SkinParam.HEAL -> heal
        SkinParam.HEAL_TONE -> healTone
        SkinParam.FOREHEAD -> forehead
        SkinParam.GLABELLA -> glabella
        SkinParam.NASOLABIAL -> nasolabial
        SkinParam.EYE_WRINKLE -> eyeWrinkle
        SkinParam.DARK_CIRCLE -> darkCircle
        SkinParam.TEETH -> teeth
        SkinParam.SCLERA -> sclera
        SkinParam.EYE_CLARITY -> eyeClarity
    }

fun PortraitSkinParameters.withParam(
    key: SkinParam,
    value: Double,
): PortraitSkinParameters {
    val v = value.coerceIn(key.min, key.max)
    return when (key) {
        SkinParam.SMOOTH -> copy(smooth = v)
        SkinParam.TEXTURE -> copy(texture = v)
        SkinParam.WHITEN -> copy(whiten = v)
        SkinParam.ROSY -> copy(rosy = v)
        SkinParam.TEMPERATURE -> copy(temperature = v)
        SkinParam.UNIFY -> copy(unify = v)
        SkinParam.MATTE -> copy(matte = v)
        SkinParam.CLARITY -> copy(clarity = v)
        SkinParam.FACE_AMOUNT -> copy(faceAmount = v)
        SkinParam.NECK_AMOUNT -> copy(neckAmount = v)
        SkinParam.HEAL -> copy(heal = v)
        SkinParam.HEAL_TONE -> copy(healTone = v)
        SkinParam.FOREHEAD -> copy(forehead = v)
        SkinParam.GLABELLA -> copy(glabella = v)
        SkinParam.NASOLABIAL -> copy(nasolabial = v)
        SkinParam.EYE_WRINKLE -> copy(eyeWrinkle = v)
        SkinParam.DARK_CIRCLE -> copy(darkCircle = v)
        SkinParam.TEETH -> copy(teeth = v)
        SkinParam.SCLERA -> copy(sclera = v)
        SkinParam.EYE_CLARITY -> copy(eyeClarity = v)
    }
}

fun PortraitShapeParameters.valueOf(key: ShapeParam): Double =
    when (key) {
        ShapeParam.SMALL_FACE -> smallFace
        ShapeParam.FACE_WIDTH -> faceWidth
        ShapeParam.TEMPLE -> temple
        ShapeParam.CHEEK -> cheek
        ShapeParam.JAW -> jaw
        ShapeParam.SHORT_FACE -> shortFace
        ShapeParam.V_FACE -> vFace
        ShapeParam.CHIN_LENGTH -> chinLength
        ShapeParam.CHIN_TUCK -> chinTuck
        ShapeParam.CHIN_POINT -> chinPoint
        ShapeParam.DOUBLE_CHIN -> doubleChin
        ShapeParam.JAWLINE -> jawline
    }

fun PortraitShapeParameters.withParam(
    key: ShapeParam,
    value: Double,
): PortraitShapeParameters {
    val v = value.coerceIn(key.min, key.max)
    return when (key) {
        ShapeParam.SMALL_FACE -> copy(smallFace = v)
        ShapeParam.FACE_WIDTH -> copy(faceWidth = v)
        ShapeParam.TEMPLE -> copy(temple = v)
        ShapeParam.CHEEK -> copy(cheek = v)
        ShapeParam.JAW -> copy(jaw = v)
        ShapeParam.SHORT_FACE -> copy(shortFace = v)
        ShapeParam.V_FACE -> copy(vFace = v)
        ShapeParam.CHIN_LENGTH -> copy(chinLength = v)
        ShapeParam.CHIN_TUCK -> copy(chinTuck = v)
        ShapeParam.CHIN_POINT -> copy(chinPoint = v)
        ShapeParam.DOUBLE_CHIN -> copy(doubleChin = v)
        ShapeParam.JAWLINE -> copy(jawline = v)
    }
}
