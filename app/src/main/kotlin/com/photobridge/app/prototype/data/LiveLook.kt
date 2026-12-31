package com.photobridge.app.prototype.data

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import com.photobridge.app.prototype.domain.AppState
import com.photobridge.app.prototype.domain.Page
import com.photobridge.app.prototype.domain.Recipe
import com.photobridge.app.prototype.domain.Selectors
import com.photobridge.core.model.PresetDocument
import com.photobridge.core.model.CubeLut
import com.photobridge.core.model.LutAsset
import com.photobridge.core.model.LutCodec
import com.photobridge.core.model.RecipeDocument
import kotlin.math.roundToInt

internal fun editorCaptureStyle(state: AppState): Recipe? {
    if (state.page != Page.EDITOR) return null
    return Selectors.currentPhoto(state)?.takeIf { it.projectId == state.projectId }?.recipe
}

internal fun applyEditorStyle(base: Recipe, style: RecipeDocument): Recipe =
    RecipeCodec.fromDocument(PresetDocument.copyStyle(style, RecipeCodec.toDocument(base)), base.watermark)

enum class LiveLookSource { BUILTIN_FILTER, USER_LUT }

data class LiveLook(
    val asset: LutAsset,
    val filterId: String? = null,
    val amount: Float = 0.75f,
    val source: LiveLookSource,
) {
    val label: String get() = asset.name.substringBeforeLast('.', asset.name).ifBlank { asset.name }
}

fun applyLiveLook(document: RecipeDocument, look: LiveLook): RecipeDocument {
    val amount = if (look.amount.isFinite()) look.amount.coerceIn(0f, 1f) else 0.75f
    val selected = when (look.source) {
        LiveLookSource.BUILTIN_FILTER -> {
            val filterId = requireNotNull(look.filterId?.takeIf { it.isNotBlank() }) { "内置滤镜缺少 filterId" }
            LutCodec.selectBuiltin(document, look.asset, filterId)
        }
        LiveLookSource.USER_LUT -> LutCodec.selectUserLut(document, look.asset)
    }
    val instanceId = when (look.source) {
        LiveLookSource.BUILTIN_FILTER -> LutCodec.BUILTIN_INSTANCE
        LiveLookSource.USER_LUT -> LutCodec.USER_INSTANCE
    }
    return LutCodec.amount(selected, instanceId, amount.toDouble())
}

fun applyLiveLook(recipe: Recipe, look: LiveLook): Recipe =
    RecipeCodec.fromDocument(
        applyLiveLook(RecipeCodec.toDocument(recipe), look),
        recipe.watermark,
    )

interface LiveLookRenderer {
    fun render(
        source: Bitmap,
        lut: CubeLut,
        amount: Float,
    ): Bitmap

    fun close()
}

class CpuLiveLookRenderer(private val maxSide: Int = 512) : LiveLookRenderer {
    private var scaled: Bitmap? = null
    private var scaledCanvas: Canvas? = null
    private var pixels = IntArray(0)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    @Synchronized
    override fun render(
        source: Bitmap,
        lut: CubeLut,
        amount: Float,
    ): Bitmap {
        val sourceWidth = source.width
        val sourceHeight = source.height
        require(sourceWidth > 0 && sourceHeight > 0)
        val target = maxSide.coerceAtLeast(64)
        val longest = maxOf(sourceWidth, sourceHeight)
        val ratio = if (longest > target) target.toFloat() / longest else 1f
        val width = maxOf(1, (sourceWidth * ratio).roundToInt())
        val height = maxOf(1, (sourceHeight * ratio).roundToInt())
        val sample = if (width == sourceWidth && height == sourceHeight) {
            source
        } else {
            val buffer = scaled?.takeIf { !it.isRecycled && it.width == width && it.height == height }
                ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                    scaled?.recycle()
                    scaled = it
                    scaledCanvas = Canvas(it)
                }
            scaledCanvas!!.drawBitmap(source, null, Rect(0, 0, width, height), paint)
            buffer
        }
        val count = width * height
        if (pixels.size != count) pixels = IntArray(count)
        sample.getPixels(pixels, 0, width, 0, 0, width, height)
        val output = CubeLutSampler.applyPixels(pixels, lut, amount)
        return Bitmap.createBitmap(output, width, height, Bitmap.Config.ARGB_8888)
    }

    @Synchronized
    override fun close() {
        scaled?.recycle()
        scaled = null
        scaledCanvas = null
        pixels = IntArray(0)
    }
}
