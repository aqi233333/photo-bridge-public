package com.photobridge.app.prototype.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
fun PbDialog(
    onDismiss: () -> Unit,
    width: Dp = 400.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val rotation = LocalLiveRotation.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val noRipple = remember { MutableInteractionSource() }
        if (rotation == 0) {
            Box(
                Modifier
                    .fillMaxSize()
                    .avoidDisplayCutout()
                    .background(Color.Black.copy(alpha = 0.62f))
                    .clickable(interactionSource = noRipple, indication = null) { onDismiss() },
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    Modifier
                        .width(width)
                        .clip(RoundedCornerShape(16.dp))
                        .background(PB.Panel)
                        .border(1.dp, PB.Line, RoundedCornerShape(16.dp))
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                        .padding(20.dp),
                    content = content,
                )
            }
        } else {
            BoxWithConstraints(
                Modifier
                    .fillMaxSize()
                    .avoidDisplayCutout()
                    .background(Color.Black.copy(alpha = 0.62f))
                    .clickable(interactionSource = noRipple, indication = null) { onDismiss() },
                contentAlignment = Alignment.Center,
            ) {
                val panelWidth = width.coerceAtMost((maxHeight - 24.dp).coerceAtLeast(240.dp))
                val panelMaxHeight = (maxWidth - 32.dp).coerceAtLeast(240.dp)
                Box(
                    Modifier
                        .requiredSize(width = maxHeight, height = maxWidth)
                        .graphicsLayer { rotationZ = rotation.toFloat() },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        Modifier
                            .width(panelWidth)
                            .heightIn(max = panelMaxHeight)
                            .clip(RoundedCornerShape(16.dp))
                            .background(PB.Panel)
                            .border(1.dp, PB.Line, RoundedCornerShape(16.dp))
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                            .verticalScroll(rememberScrollState())
                            .padding(20.dp),
                        content = content,
                    )
                }
            }
        }
    }
}

@Composable
fun PbTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = singleLine,
        keyboardOptions = keyboardOptions,
        textStyle = T.body.copy(color = PB.Text),
        cursorBrush = SolidColor(PB.Accent),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(9.dp))
            .background(PB.Panel2)
            .border(1.dp, PB.LineStrong, RoundedCornerShape(9.dp))
            .padding(horizontal = 10.dp, vertical = 10.dp),
    )
}

@Composable
fun ModalHost(store: Store) {
    val modal = store.modal ?: return
    val state = store.state

    when (modal) {
        is Modal.Draft -> {
            val photo = state.photos.firstOrNull { it.id == modal.photoId }
            PbDialog(onDismiss = { store.resolveDraft(restore = false, discard = false) }) {
                Text("恢复草稿？", style = T.sectionTitle.copy(fontSize = 18.sp, fontWeight = FontWeight.SemiBold))
                Spacer(Modifier.height(8.dp))
                Text(
                    "「${photo?.name ?: ""}」上次退出前有未保存的编辑。恢复会保留配方进度，丢弃则回到原片状态。",
                    style = T.caption,
                )
                Spacer(Modifier.height(18.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PbButton("恢复草稿", Modifier.fillMaxWidth(), kind = PbBtnKind.PRIMARY) {
                        store.resolveDraft(restore = true, discard = false)
                    }
                    PbButton("丢弃草稿", Modifier.fillMaxWidth(), kind = PbBtnKind.DANGER) {
                        store.resolveDraft(restore = false, discard = true)
                    }
                }
            }
        }

        Modal.Reanalyze -> PbDialog(onDismiss = { store.resolveReanalyze(false) }) {
            Text("重新分析人像？", style = T.sectionTitle.copy(fontSize = 18.sp, fontWeight = FontWeight.SemiBold))
            Spacer(Modifier.height(8.dp))
            Text(
                "重新分析会更新人脸与皮肤分割，当前美肤与塑形参数将重置为中性。原分析资产会保留，可在旧配方中继续引用。",
                style = T.caption,
            )
            Spacer(Modifier.height(18.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PbButton("重新分析", Modifier.fillMaxWidth(), kind = PbBtnKind.PRIMARY) {
                    store.resolveReanalyze(true)
                }
                PbButton("取消", Modifier.fillMaxWidth()) {
                    store.resolveReanalyze(false)
                }
            }
        }
    }
}

@Composable
fun ToastHost(toast: ToastMsg?) {
    if (toast == null) return
    val color = when (toast.tone) {
        ToastTone.OK -> PB.Success
        ToastTone.WARN -> PB.Warning
        ToastTone.INFO -> PB.Accent
    }
    Box(Modifier.fillMaxSize().padding(bottom = 26.dp), contentAlignment = Alignment.BottomCenter) {
        Row(
            Modifier
                .clip(CircleShape)
                .background(PB.Panel3)
                .border(1.dp, PB.LineStrong, CircleShape)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(7.dp).height(7.dp).clip(CircleShape).background(color))
            Spacer(Modifier.width(9.dp))
            Text(toast.text, style = TextStyle(fontSize = 12.5.sp, color = PB.Text))
        }
    }
}
