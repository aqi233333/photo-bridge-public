package com.photobridge.app.prototype.domain

enum class FrameControl(val label: String, val color: Boolean = false) {
    RADIUS("图片圆角"),
    LOGO_SIZE("Logo 大小"),
    FONT_SIZE("参数大小"),
    BACKGROUND_BLUR("背景模糊"),
    BORDER("边框大小"),
    FOOTER("底框大小"),
    SHADOW_BLUR("阴影大小"),
    SHADOW_DEPTH("阴影深度"),
    TEXT_COLOR("参数颜色", color = true),
    LOGO_COLOR("Logo 颜色", color = true),
    SHADOW_COLOR("阴影颜色", color = true),
}

private val footerControls = setOf(
    FrameControl.RADIUS, FrameControl.FONT_SIZE, FrameControl.BORDER, FrameControl.FOOTER,
    FrameControl.SHADOW_BLUR, FrameControl.SHADOW_DEPTH, FrameControl.TEXT_COLOR, FrameControl.SHADOW_COLOR,
)
private val blurControls = footerControls - setOf(FrameControl.TEXT_COLOR, FrameControl.FOOTER) +
    setOf(FrameControl.LOGO_SIZE, FrameControl.LOGO_COLOR, FrameControl.BACKGROUND_BLUR)

data class FrameSettings(
    val radius: Int = 0,
    val fontSize: Int = 0,
    val border: Int = 0,
    val footer: Int = 0,
    val shadowBlur: Int = 0,
    val shadowDepth: Int = 0,
    val textColor: Int = 0xff000000.toInt(),
    val shadowColor: Int = 0xff000000.toInt(),
    val logoSize: Int = 0,
    val backgroundBlur: Int = 0,
    val logoColor: Int = 0xffffffff.toInt(),
) {
    fun value(control: FrameControl): Int = when (control) {
        FrameControl.RADIUS -> radius
        FrameControl.LOGO_SIZE -> logoSize
        FrameControl.FONT_SIZE -> fontSize
        FrameControl.BACKGROUND_BLUR -> backgroundBlur
        FrameControl.BORDER -> border
        FrameControl.FOOTER -> footer
        FrameControl.SHADOW_BLUR -> shadowBlur
        FrameControl.SHADOW_DEPTH -> shadowDepth
        FrameControl.TEXT_COLOR -> textColor
        FrameControl.LOGO_COLOR -> logoColor
        FrameControl.SHADOW_COLOR -> shadowColor
    }

    fun with(control: FrameControl, value: Int): FrameSettings {
        val v = if (control.color) value or 0xff000000.toInt() else value.coerceIn(0, 100)
        return when (control) {
            FrameControl.RADIUS -> copy(radius = v)
            FrameControl.LOGO_SIZE -> copy(logoSize = v)
            FrameControl.FONT_SIZE -> copy(fontSize = v)
            FrameControl.BACKGROUND_BLUR -> copy(backgroundBlur = v)
            FrameControl.BORDER -> copy(border = v)
            FrameControl.FOOTER -> copy(footer = v)
            FrameControl.SHADOW_BLUR -> copy(shadowBlur = v)
            FrameControl.SHADOW_DEPTH -> copy(shadowDepth = v)
            FrameControl.TEXT_COLOR -> copy(textColor = v)
            FrameControl.LOGO_COLOR -> copy(logoColor = v)
            FrameControl.SHADOW_COLOR -> copy(shadowColor = v)
        }
    }
}

enum class FrameTemplate(val label: String, val controls: Set<FrameControl>, val defaults: FrameSettings) {
    WATERMARK_BLUR("水印模糊", blurControls + FrameControl.FOOTER,
        FrameSettings(fontSize = 6, border = 28, footer = 22, logoSize = 8, backgroundBlur = 7)),
    SIMPLE("简单参数", setOf(FrameControl.FONT_SIZE, FrameControl.TEXT_COLOR),
        FrameSettings(fontSize = 8, textColor = -1)),
    IN_PHOTO("简单双参数（图中参数）", setOf(FrameControl.FONT_SIZE, FrameControl.LOGO_SIZE, FrameControl.TEXT_COLOR, FrameControl.LOGO_COLOR),
        FrameSettings(fontSize = 7, textColor = 0xffc2c2c2.toInt(), logoSize = 14)),
    DOUBLE_FOOTER("底框双参数", footerControls + FrameControl.LOGO_SIZE,
        FrameSettings(radius = 2, fontSize = 8, footer = 45, logoSize = 12)),
    FOOTER("底框", footerControls,
        FrameSettings(radius = 2, fontSize = 12, border = 14, footer = 34)),
    WATERMARK("水印边框", footerControls + FrameControl.LOGO_SIZE,
        FrameSettings(radius = 2, fontSize = 11, border = 13, footer = 52, textColor = 0xffff0004.toInt(), logoSize = 15)),
    LOGO("Logo 边框", footerControls + FrameControl.LOGO_SIZE,
        FrameSettings(radius = 2, fontSize = 12, border = 30, footer = 75, logoSize = 17)),
    BLUR("背景模糊", blurControls,
        FrameSettings(radius = 30, fontSize = 10, border = 80, shadowBlur = 20, shadowDepth = 100, logoSize = 19, backgroundBlur = 7)),
    ;

    val blurred get() = this == WATERMARK_BLUR || this == BLUR
}
