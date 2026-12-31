package com.photobridge.core.model

class ColorMatchSegmentation(
    val profileId: String,
    val width: Int,
    val height: Int,
    classes: ByteArray,
) {
    private val categories = classes.copyOf()

    init {
        require(profileId.length in 1..300 && profileId.matches(Regex("[A-Za-z0-9._:;=-]+")))
        require(width in 1..512 && height in 1..512 && categories.size == width * height)
        require(categories.all { it.toInt() in 0..5 })
    }

    fun copyClasses() = categories.copyOf()
}
