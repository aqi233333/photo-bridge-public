package com.photobridge.app.prototype.data

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.LruCache
import androidx.exifinterface.media.ExifInterface
import com.photobridge.app.prototype.domain.FrameSettings
import com.photobridge.app.prototype.domain.FrameTemplate
import com.photobridge.app.prototype.domain.Watermark
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

internal data class FrameMetadata(
    val make: String = "",
    val model: String = "",
    val lens: String = "",
    val date: String = "",
    val focal: String = "",
    val aperture: String = "",
    val shutter: String = "",
    val iso: String = "",
) {
    val brand get() = make.ifBlank { model }
    val camera get() = if (model.startsWith(make, ignoreCase = true)) model else join(make, model, separator = "  ")

    companion object {
        fun join(vararg fields: String, separator: String = "   "): String =
            fields.filter(String::isNotBlank).joinToString(separator)

        fun read(file: File): FrameMetadata = runCatching {
            val exif = ExifInterface(file)
            fun text(key: String) = exif.getAttribute(key).orEmpty().trim().take(256)
            fun number(key: String) = exif.getAttributeDouble(key, 0.0).takeIf { it.isFinite() } ?: 0.0
            fun decimal(value: Double) =
                String.format(Locale.US, "%.4g", value).let { formatted ->
                    if ('.' in formatted && 'e' !in formatted) formatted.trimEnd('0').trimEnd('.') else formatted
                }
            val focal = number(ExifInterface.TAG_FOCAL_LENGTH)
            val aperture = number(ExifInterface.TAG_F_NUMBER).takeIf { it > 0 }
                ?: number(ExifInterface.TAG_APERTURE_VALUE).takeIf { it > 0 }?.let { Math.pow(2.0, it / 2) } ?: 0.0
            val exposure = number(ExifInterface.TAG_EXPOSURE_TIME).takeIf { it > 0 }
                ?: number(ExifInterface.TAG_SHUTTER_SPEED_VALUE).takeIf { it != 0.0 }?.let { Math.pow(2.0, -it) } ?: 0.0
            val iso = number(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY).takeIf { it > 0 }
                ?: number(ExifInterface.TAG_ISO_SPEED)
            val date = text(ExifInterface.TAG_DATETIME_ORIGINAL).ifBlank { text(ExifInterface.TAG_DATETIME) }
                .replaceFirst(Regex("^(\\d{4}):(\\d{2}):(\\d{2})"), "$1-$2-$3")
            FrameMetadata(
                make = text(ExifInterface.TAG_MAKE).replace(" CORPORATION", "", ignoreCase = true),
                model = text(ExifInterface.TAG_MODEL),
                lens = text(ExifInterface.TAG_LENS_MODEL),
                date = date,
                focal = if (focal > 0) "${decimal(focal)}mm" else "",
                aperture = if (aperture > 0) "f/${decimal(aperture)}" else "",
                shutter = when {
                    exposure >= 1.0 -> "${decimal(exposure)}s"
                    exposure > 0.0 -> "1/${(1.0 / exposure).roundToInt()}"
                    else -> ""
                },
                iso = if (iso > 0) "ISO${iso.roundToInt()}" else "",
            )
        }.getOrDefault(FrameMetadata())
    }
}

internal class PhotoFrameComposer {
    private val sansBold = Typeface.create("sans-serif", Typeface.BOLD)
    private val sans = Typeface.create("sans-serif", Typeface.NORMAL)
    private val serif = Typeface.SERIF
    private val metadataCache = LruCache<Triple<String, Long, Long>, FrameMetadata>(24)

    fun metadata(file: File): FrameMetadata {
        val key = Triple(file.absolutePath, file.lastModified(), file.length())
        return metadataCache.get(key) ?: FrameMetadata.read(file).also { metadataCache.put(key, it) }
    }

    fun background(photo: Bitmap, layout: FrameLayout, amount: Int): Bitmap? {
        if (amount <= 0) return null
        val scale = minOf(1f, 640f / maxOf(layout.width, layout.height))
        val width = (layout.width * scale).roundToInt().coerceAtLeast(1)
        val height = (layout.height * scale).roundToInt().coerceAtLeast(1)
        val reduced = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(reduced).apply {
            drawColor(Color.WHITE)
            drawBitmap(photo, null, Rect(0, 0, width, height), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        val rows = IntArray(width * height)
        val scratch = IntArray(rows.size)
        reduced.getPixels(rows, 0, width, 0, 0, width, height)
        val radius = (amount * layout.unit * scale).roundToInt().coerceIn(1, 640)
        repeat(3) {
            boxBlur(rows, scratch, width, height, radius, vertical = false)
            boxBlur(scratch, rows, width, height, radius, vertical = true)
        }
        reduced.setPixels(rows, 0, width, 0, 0, width, height)
        return reduced
    }

    fun draw(
        canvas: Canvas,
        width: Float,
        height: Float,
        photo: Bitmap,
        watermark: Watermark,
        metadata: FrameMetadata,
        background: Bitmap?,
    ) {
        val template = watermark.template
        val settings = watermark.settings
        val layout = FrameLayout.calculate(photo.width, photo.height, template, settings)
        val save = canvas.save()
        try {
            canvas.scale(width / layout.width, height / layout.height)
            canvas.clipRect(0, 0, layout.width, layout.height)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            val area = RectF(layout.left, layout.top, layout.left + layout.photoWidth, layout.top + layout.photoHeight)
            val u = layout.unit
            if (template == null || settings == null) {
                canvas.drawBitmap(photo, null, area, paint)
                if (watermark.enabled) {
                    text(canvas, watermark.text, Typeface.SANS_SERIF, 8f * u, 0xebffffff.toInt(),
                        area.right - 12 * u, area.bottom - 10 * u, Paint.Align.RIGHT, area.width() - 24 * u)
                }
                return
            }
            paint.color = Color.WHITE
            canvas.drawRect(0f, 0f, layout.width.toFloat(), layout.height.toFloat(), paint)
            if (template.blurred) {
                canvas.drawBitmap(background ?: photo, null, RectF(0f, 0f, layout.width.toFloat(), layout.height.toFloat()), paint)
            }
            val card = RectF(area)
            val radius = (settings.radius * u).coerceAtMost(minOf(card.width(), card.height()) / 2)
            shadow(canvas, card, radius, settings, u)
            val shader = BitmapShader(photo, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            shader.setLocalMatrix(Matrix().apply { setTranslate(area.left, area.top) })
            paint.color = Color.WHITE
            paint.shader = shader
            val crop = canvas.save()
            canvas.clipRect(area)
            canvas.drawRoundRect(card, radius, radius, paint)
            canvas.restoreToCount(crop)
            labels(canvas, photo.height.toFloat(), layout, template, settings, metadata)
        } finally {
            canvas.restoreToCount(save)
        }
    }

    private fun labels(canvas: Canvas, h: Float, layout: FrameLayout, template: FrameTemplate, s: FrameSettings, m: FrameMetadata) {
        val u = layout.unit
        val area = RectF(layout.left, layout.top, layout.left + layout.photoWidth, layout.top + layout.photoHeight)
        val width = area.width()
        val total = layout.height - h
        val fs = s.fontSize * u
        val ls = s.logoSize * u
        val center = layout.width / 2f
        val left = area.left + u
        val right = area.right - u
        val grey = 0xff666666.toInt()
        val softWhite = 0x8cffffff.toInt()
        val exposure = FrameMetadata.join(m.focal, m.aperture, m.shutter, m.iso)
        fun centered(value: String, font: Typeface, size: Float, color: Int, baseline: Float) {
            text(canvas, value, font, size, color, center, baseline, Paint.Align.CENTER, width - 4 * u)
        }
        when (template) {
            FrameTemplate.SIMPLE -> centered(
                FrameMetadata.join(m.model, m.focal, m.aperture, m.shutter, m.iso, separator = "     "),
                serif, fs, s.textColor, h - fs - 10 * u,
            )
            FrameTemplate.IN_PHOTO -> {
                centered(m.brand, sansBold, ls, s.logoColor, h - ls - 20 * u)
                centered(exposure, serif, fs, s.textColor, h - fs - 10 * u)
            }
            FrameTemplate.DOUBLE_FOOTER -> {
                centered(m.brand, sansBold, ls, s.textColor, h + total / 2 - ls / 2)
                centered(exposure, serif, fs, s.textColor, h + total / 1.5f + fs / 2)
            }
            FrameTemplate.FOOTER -> centered(m.brand, sansBold, fs, s.textColor, h + total / 2 + fs / 2)
            FrameTemplate.LOGO -> {
                centered(m.brand, sansBold, ls, s.textColor, h + total / 2.5f - if (total > 0) ls / total else 0f)
                centered(m.camera, serif, fs, s.textColor, h + total / 2 + fs / 2)
                centered(m.lens, serif, fs - 5 * u, grey, h + total / 1.5f + (fs - 5 * u) / 2)
            }
            FrameTemplate.WATERMARK -> {
                text(canvas, m.brand, Typeface.DEFAULT_BOLD, ls, s.textColor, right,
                    h + total / 2.3f - if (total > 0) ls / total else 0f, Paint.Align.RIGHT, width * 0.48f)
                text(canvas, m.camera, sansBold, fs, Color.BLACK, left,
                    h + total / 2 + fs / 2, Paint.Align.LEFT, width * 0.52f)
                val secondary = fs - 5 * u
                val y = h + total / 1.5f + secondary / 2
                val drawn = text(canvas, exposure, serif, secondary, grey, right, y, Paint.Align.RIGHT, width * 0.48f - 10 * u)
                if (drawn > 0) {
                    val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xffe7c501.toInt() }
                    canvas.drawCircle(right - drawn - 7.5f * u, y - 3.5f * u, 2.5f * u, dot)
                }
            }
            FrameTemplate.WATERMARK_BLUR -> {
                val tight = FrameMetadata.join(m.focal, m.aperture, m.shutter, m.iso, separator = " ")
                val bold = Typeface.create(sans, Typeface.BOLD)
                val italic = Typeface.create(sans, Typeface.ITALIC)
                val y = h + total / 1.7f
                val lower = h + total / 1.2f
                val measured = text(canvas, tight, bold, fs, s.logoColor, right, y, Paint.Align.RIGHT, width * 0.48f)
                val detailX = right - measured
                text(canvas, m.model.ifBlank { m.brand }, bold, fs, s.logoColor, left, y, Paint.Align.LEFT, width * 0.48f)
                text(canvas, m.lens, bold, fs, softWhite, left, lower, Paint.Align.LEFT, width * 0.48f)
                text(canvas, m.date, bold, fs, softWhite, right, lower, Paint.Align.RIGHT, width * 0.48f)
                val brandX = if (measured > 0) detailX - 20 * u else right
                text(canvas, m.brand, italic, ls, s.logoColor, brandX, h + total / 1.35f, Paint.Align.RIGHT, width * 0.43f)
                if (measured > 0) {
                    val ink = Paint().apply { color = s.logoColor }
                    canvas.drawRect(detailX - 10 * u, h + total / 2.2f, detailX - 9.5f * u,
                        h + total / 2.2f + (total / 1.2f - total / 2.3f), ink)
                }
            }
            FrameTemplate.BLUR -> {
                centered(m.model.ifBlank { m.brand }, sansBold, ls, s.logoColor, h + total / 1.8f)
                centered(exposure, sansBold, fs, s.logoColor, h + total / 1.3f)
            }
        }
    }

    private fun text(
        canvas: Canvas, value: String, font: Typeface, size: Float, color: Int,
        x: Float, y: Float, align: Paint.Align, available: Float,
    ): Float {
        if (value.isBlank() || size <= 0 || available <= 0) return 0f
        val ink = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = font
            textSize = size
            this.color = color
            textAlign = align
        }
        val line = TextUtils.ellipsize(value, ink, available, TextUtils.TruncateAt.END).toString()
        canvas.drawText(line, x, y, ink)
        return ink.measureText(line)
    }

    private fun shadow(canvas: Canvas, card: RectF, radius: Float, s: FrameSettings, u: Float) {
        if (s.shadowDepth == 0) return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val shape = RectF(card)
        val size = s.shadowBlur * u
        val limit = minOf(card.width(), card.height()) * 0.49f
        val layers = if (size > 0) 24 else 1
        val strength = s.shadowDepth / 100f
        var previous = 0f
        for (index in 1..layers) {
            val t = index.toFloat() / layers
            val spread = ((1.5f - 3f * t) * size).coerceAtLeast(-limit)
            val opacity = strength * t * t * (3 - 2 * t)
            if (previous >= 1f) break
            paint.color = s.shadowColor
            paint.alpha = (255 * (opacity - previous) / (1 - previous)).roundToInt().coerceIn(0, 255)
            previous += (1 - previous) * paint.alpha / 255f
            shape.set(card)
            shape.inset(-spread, -spread)
            val corner = (radius + spread).coerceIn(0f, minOf(shape.width(), shape.height()) / 2f)
            canvas.drawRoundRect(shape, corner, corner, paint)
        }
    }

    private fun boxBlur(source: IntArray, target: IntArray, width: Int, height: Int, radius: Int, vertical: Boolean) {
        val lines = if (vertical) width else height
        val length = if (vertical) height else width
        val stride = if (vertical) width else 1
        val divisor = radius * 2 + 1
        for (line in 0 until lines) {
            val base = if (vertical) line else line * width
            var red = 0
            var green = 0
            var blue = 0
            fun sample(position: Int) = source[base + position.coerceIn(0, length - 1) * stride]
            fun accumulate(pixel: Int, sign: Int) {
                red += (pixel ushr 16 and 255) * sign
                green += (pixel ushr 8 and 255) * sign
                blue += (pixel and 255) * sign
            }
            for (i in -radius..radius) accumulate(sample(i), 1)
            for (i in 0 until length) {
                target[base + i * stride] = Color.rgb(red / divisor, green / divisor, blue / divisor)
                accumulate(sample(i - radius), -1)
                accumulate(sample(i + radius + 1), 1)
            }
        }
    }
}
