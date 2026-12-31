package com.photobridge.app.prototype.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.photobridge.app.prototype.data.FrameLayout
import com.photobridge.app.prototype.data.FrameMetadata
import com.photobridge.app.prototype.domain.Action
import com.photobridge.app.prototype.domain.FrameControl
import com.photobridge.app.prototype.domain.FrameSettings
import com.photobridge.app.prototype.domain.FrameTemplate
import com.photobridge.app.prototype.domain.Photo
import com.photobridge.app.prototype.domain.Recipe
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun FramePresentation(photo: Photo, bitmap: Bitmap, store: Store, modifier: Modifier) {
    val composer = store.frameComposer ?: return
    val watermark = photo.recipe.watermark
    val template = watermark.template
    val settings = watermark.settings
    val layout = FrameLayout.calculate(bitmap.width, bitmap.height, template, settings)
    val source = store.availableFrameSource(photo)
    val metadata by key(photo.id, template != null) {
        produceState(FrameMetadata(), source?.absolutePath, photo.createdAt, photo.sizeBytes) {
            value = if (source != null && template != null) withContext(Dispatchers.IO) { composer.metadata(source) }
                else FrameMetadata()
        }
    }
    val amount = if (template?.blurred == true) settings?.backgroundBlur ?: 0 else 0
    val background by key(photo.id, template?.blurred) {
        produceState<Bitmap?>(null, bitmap, layout, amount) {
            value = if (amount > 0) withContext(Dispatchers.Default) { composer.background(bitmap, layout, amount) } else null
        }
    }
    Canvas(modifier) {
        drawIntoCanvas { canvas ->
            composer.draw(canvas.nativeCanvas, size.width, size.height, bitmap, watermark, metadata, background.takeIf { amount > 0 })
        }
    }
}

private val frameChoices = (listOf(ChipItem("none", "无"), ChipItem("text", "文字水印")) +
    FrameTemplate.entries.map { ChipItem(it.name, it.label.substringBefore('（')) }).chunked(4)

@Composable
internal fun FrameTool(photo: Photo, store: Store) {
    val watermark = photo.recipe.watermark
    val template = watermark.template
    val selected = template?.name ?: if (watermark.enabled) "text" else "none"
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Text("画框模板", style = T.sectionTitle)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (row in frameChoices) {
                PbChips(row, selected, shape = CircleShape) { choice ->
                    val next = when (choice.id) {
                        "none" -> watermark.copy(template = null, enabled = false)
                        "text" -> watermark.copy(template = null, enabled = true)
                        else -> watermark.copy(template = FrameTemplate.valueOf(choice.id), enabled = false)
                    }
                    store.dispatch(Action.SetWatermark(next))
                }
            }
        }
        if (template == null) {
            if (watermark.enabled) {
                Text("水印文字", style = T.micro)
                PbTextField(watermark.text, { store.dispatch(Action.SetWatermark(watermark.copy(text = it.take(45)))) })
            }
        } else {
            val settings = watermark.settings ?: template.defaults
            Text("相机信息取自原片 EXIF", style = T.micro)
            key(photo.id, template) {
                for (control in FrameControl.entries.filter { it in template.controls }) {
                    if (control.color) {
                        FrameColorPicker(control.label, settings.value(control)) { color ->
                            updateFrame(store, photo, template, settings.with(control, color), commit = true)
                        }
                    } else {
                        FrameSlider(store, photo, template, settings, control)
                    }
                }
            }
            PbButton("恢复模板默认", Modifier.fillMaxWidth(), enabled = settings != template.defaults) {
                store.dispatch(Action.SetWatermark(watermark.copy(adjustments = watermark.adjustments - template)))
            }
        }
    }
}

@Composable
private fun FrameSlider(store: Store, photo: Photo, template: FrameTemplate, settings: FrameSettings, control: FrameControl) {
    var base by remember { mutableStateOf<Recipe?>(null) }
    PbParamSlider(
        label = control.label,
        value = settings.value(control).toFloat(),
        min = 0f,
        max = 100f,
        defaultValue = template.defaults.value(control).toFloat(),
        onValueChange = { value ->
            if (base == null) base = photo.recipe
            updateFrame(store, photo, template, settings.with(control, value.roundToInt()), commit = false)
        },
        onValueChangeFinished = {
            base?.let {
                if (photo.id == store.state.photoId) store.dispatch(Action.CommitAdjust(it))
            }
            base = null
        },
    )
}

private fun updateFrame(store: Store, photo: Photo, template: FrameTemplate, settings: FrameSettings, commit: Boolean) {
    if (photo.id != store.state.photoId) return
    val watermark = photo.recipe.watermark
    if (settings != watermark.settings) {
        store.dispatch(Action.SetWatermark(watermark.copy(adjustments = watermark.adjustments + (template to settings)), commit))
    }
}

@Composable
private fun FrameColorPicker(label: String, argb: Int, onChange: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val hex = String.format(Locale.US, "%06X", argb and 0xffffff)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(label, style = T.micro, modifier = Modifier.weight(1f))
        Box(Modifier.size(20.dp).clip(RoundedCornerShape(4.dp)).background(Color(argb)).border(1.dp, PB.Line, RoundedCornerShape(4.dp)))
        PbButton("#$hex", height = 30.dp) { open = true }
    }
    if (open) {
        var input by remember { mutableStateOf(hex) }
        val parsed = input.takeIf { it.length == 6 }?.toIntOrNull(16)?.or(0xff000000.toInt())
        PbDialog(onDismiss = { open = false }, width = 340.dp) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(label, style = T.sectionTitle)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (color in listOf(0xffffff, 0x000000, 0xc2c2c2, 0xf0d391, 0xff0004, 0x8b0100)) {
                        val description = String.format(Locale.US, "%06X", color)
                        Box(
                            Modifier.size(29.dp).clip(RoundedCornerShape(6.dp))
                                .background(Color(color or 0xff000000.toInt()))
                                .border(1.dp, PB.Line, RoundedCornerShape(6.dp))
                                .semantics { contentDescription = "#$description" }
                                .clickable(role = Role.Button) { input = description },
                        )
                    }
                }
                Text("输入 6 位 RGB 色值", style = T.micro)
                PbTextField(input, { entered -> input = entered.removePrefix("#").filter { it.digitToIntOrNull(16) != null }.take(6) })
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PbButton("取消") { open = false }
                    PbButton("应用", kind = PbBtnKind.PRIMARY, enabled = parsed != null) {
                        parsed?.let(onChange)
                        open = false
                    }
                }
            }
        }
    }
}
