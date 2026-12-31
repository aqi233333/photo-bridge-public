package com.photobridge.app.prototype.data

import com.photobridge.app.prototype.domain.CropRect
import com.photobridge.app.prototype.domain.Recipe
import com.photobridge.app.prototype.domain.Watermark
import com.photobridge.app.prototype.domain.toViewport
import com.photobridge.core.model.ExportSpec
import com.photobridge.core.model.OutputSizePrecheck
import com.photobridge.core.model.PortraitCodec
import com.photobridge.core.model.PortraitShapeCodec
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.ToneCodec
import com.photobridge.core.model.ToneCurve
import com.photobridge.core.model.ToneParameters
import com.photobridge.core.model.ViewportCodec
import com.photobridge.core.model.ViewportSpec
import kotlin.math.abs

object RecipeCodec {

    const val PREVIEW_MAX_SIDE = 1600

    const val PORTRAIT_MAX_SIDE = 2560

    fun toDocument(
        recipe: Recipe,
        viewportOverride: ViewportSpec? = null,
    ): RecipeDocument {
        var template = RecipeDocument.empty()

        fun set(
            key: String,
            value: Double,
            default: Double,
            min: Double,
            max: Double,
        ) {
            val v = value.coerceIn(min, max)
            if (v != default) template = ToneCodec.update(template, key, v)
        }

        set("exposure", recipe.exposure.toDouble(), 0.0, -5.0, 5.0)
        set("temperature", recipe.temperature.toDouble(), 0.0, -100.0, 100.0)
        set("tint", recipe.tint.toDouble(), 0.0, -100.0, 100.0)
        set("blackPoint", recipe.blackPoint.toDouble(), 0.0, 0.0, 0.49)
        set("whitePoint", recipe.whitePoint.toDouble(), 1.0, 0.51, 1.0)
        set("gamma", recipe.gamma.toDouble(), 1.0, 0.5, 2.0)
        set("contrast", recipe.contrast.toDouble(), 0.0, -100.0, 100.0)
        set("saturation", (recipe.saturation / 100.0).toDouble(), 1.0, 0.0, 2.0)
        set("vibrance", recipe.vibrance.toDouble(), 0.0, 0.0, 100.0)
        set("sharpen", recipe.sharpen.toDouble(), 0.0, 0.0, 200.0)
        set("highlights", recipe.highlights.toDouble(), 0.0, -100.0, 100.0)
        set("shadows", recipe.shadows.toDouble(), 0.0, -100.0, 100.0)
        set("fade", recipe.fade.toDouble(), 0.0, 0.0, 0.5)
        set("dehaze", recipe.dehaze.toDouble(), 0.0, 0.0, 100.0)
        set("clarity", recipe.clarity.toDouble(), 0.0, 0.0, 100.0)
        set("vignette", recipe.vignette.toDouble(), 0.0, -100.0, 100.0)
        set("denoise", recipe.denoise.toDouble(), 0.0, 0.0, 100.0)
        set("lightLift", recipe.lightLift.toDouble(), 0.0, 0.0, 100.0)
        if (recipe.bw) template = ToneCodec.update(template, "monochrome", 1.0)

        if (recipe.hsl.size == 24 && recipe.hsl.any { abs(it) > 0.001f }) {
            template =
                ToneCodec.updateHsl(
                    template,
                    recipe.hsl.map { it.toDouble().coerceIn(-100.0, 100.0) },
                )
        }
        if (recipe.toneCurve != ToneCurve.IDENTITY) {
            template = ToneCodec.updateCurve(template, recipe.toneCurve)
        }
        for (channel in 0 until 3) {
            val points = recipe.channelCurve(channel)
            if (points != ToneCurve.IDENTITY) {
                template = ToneCodec.updateChannelCurve(template, channel, points)
            }
        }

        var document = ToneCodec.copyBasic(recipe.document ?: RecipeDocument.empty(), template)
        val viewport = viewportOverride ?: committedViewport(recipe)
        if (viewport != ViewportCodec.read(document)) document = ViewportCodec.update(document, viewport)
        return document
    }

    fun hasEnabledPortrait(document: RecipeDocument?): Boolean {
        if (document == null) return false
        return runCatching { PortraitCodec.enabled(document) }.getOrDefault(false) ||
            runCatching { PortraitShapeCodec.enabled(document) }.getOrDefault(false)
    }

    fun exportLongEdge(recipe: Recipe, sourceWidth: Int, sourceHeight: Int): Int {
        val document = toDocument(recipe)
        val estimate =
            runCatching {
                OutputSizePrecheck.estimate(document, sourceWidth, sourceHeight, ExportSpec.png(0))
            }.getOrNull()
        val width = if (estimate != null && estimate.usable) estimate.width else sourceWidth
        val height = if (estimate != null && estimate.usable) estimate.height else sourceHeight
        val layout = FrameLayout.calculate(width, height, recipe.watermark.template, recipe.watermark.settings)
        return maxOf(layout.width, layout.height)
    }

    fun committedViewport(recipe: Recipe): ViewportSpec = recipe.toViewport()

    fun fromDocument(
        document: RecipeDocument,
        watermark: Watermark = Watermark(),
    ): Recipe {
        val tone = ToneCodec.read(document)
        val native = tone.toNative()
        val hsl = List(24) { native[ToneParameters.NativeLayout.HSL_START + it].toFloat() }
        val viewport = ViewportCodec.read(document)
        val cropped =
            viewport.left > 0.0 || viewport.top > 0.0 ||
                viewport.right < 1.0 || viewport.bottom < 1.0
        return Recipe(
            exposure = tone.value("exposure").toFloat(),
            contrast = tone.value("contrast").toFloat(),
            saturation = (tone.value("saturation") * 100.0).toFloat(),
            temperature = tone.value("temperature").toFloat(),
            tint = tone.value("tint").toFloat(),
            blackPoint = tone.value("blackPoint").toFloat(),
            whitePoint = tone.value("whitePoint").toFloat(),
            gamma = tone.value("gamma").toFloat(),
            vibrance = tone.value("vibrance").toFloat(),
            sharpen = tone.value("sharpen").toFloat(),
            highlights = tone.value("highlights").toFloat(),
            shadows = tone.value("shadows").toFloat(),
            fade = tone.value("fade").toFloat(),
            dehaze = tone.value("dehaze").toFloat(),
            clarity = tone.value("clarity").toFloat(),
            vignette = tone.value("vignette").toFloat(),
            denoise = tone.value("denoise").toFloat(),
            lightLift = tone.value("lightLift").toFloat(),
            hsl = hsl,
            toneCurve = tone.curve,
            redCurve = tone.channelCurve(0),
            greenCurve = tone.channelCurve(1),
            blueCurve = tone.channelCurve(2),
            bw = tone.value("monochrome") >= 0.5,
            rotation = viewport.turns * 90,
            flipH = viewport.flipH,
            flipV = viewport.flipV,
            crop =
                if (cropped) {
                    CropRect(
                        x = viewport.left.toFloat(),
                        y = viewport.top.toFloat(),
                        w = (viewport.right - viewport.left).toFloat(),
                        h = (viewport.bottom - viewport.top).toFloat(),
                    )
                } else {
                    null
                },
            watermark = watermark,
            document = document,
        )
    }
}
