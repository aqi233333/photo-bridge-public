package com.photobridge.core.model

data class PortraitSkinParameters(
    val smooth: Double = 0.0,
    val texture: Double = 0.5,
    val whiten: Double = 0.0,
    val rosy: Double = 0.0,
    val temperature: Double = 0.0,
    val unify: Double = 0.0,
    val matte: Double = 0.0,
    val clarity: Double = 0.0,
    val faceAmount: Double = 1.0,
    val neckAmount: Double = 1.0,
    val heal: Double = 0.0,
    val healTone: Double = 0.0,
    val forehead: Double = 0.0,
    val glabella: Double = 0.0,
    val nasolabial: Double = 0.0,
    val eyeWrinkle: Double = 0.0,
    val darkCircle: Double = 0.0,
    val teeth: Double = 0.0,
    val sclera: Double = 0.0,
    val eyeClarity: Double = 0.0,
) {
    init {
        require(
            listOf(
                smooth,
                texture,
                whiten,
                rosy,
                unify,
                matte,
                faceAmount,
                neckAmount,
                heal,
                healTone,
                forehead,
                glabella,
                nasolabial,
                eyeWrinkle,
                darkCircle,
                teeth,
                sclera,
                eyeClarity,
            ).all {
                it.isFinite() &&
                    it in 0.0..1.0
            },
        )
        require(listOf(temperature, clarity).all { it.isFinite() && it in -1.0..1.0 })
    }

    val active get() =
        (
            smooth != 0.0 ||
                whiten != 0.0 ||
                rosy != 0.0 ||
                temperature != 0.0 ||
                unify != 0.0 ||
                matte != 0.0 ||
                clarity != 0.0 ||
                heal != 0.0 ||
                healTone != 0.0 ||
                forehead != 0.0 ||
                glabella != 0.0 ||
                nasolabial != 0.0 ||
                eyeWrinkle != 0.0 ||
                darkCircle != 0.0 ||
                teeth != 0.0 ||
                sclera != 0.0 ||
                eyeClarity != 0.0
        ) &&
            (faceAmount != 0.0 || neckAmount != 0.0)

    fun toNative() = doubleArrayOf(smooth, texture, whiten, rosy, temperature, unify, matte, clarity, faceAmount, neckAmount)
}
