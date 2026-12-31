package com.photobridge.app.prototype.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

internal enum class ResourceAction(val label: String) {
    ARCHIVE("归档"), DELETE("删除"), RESTORE("恢复");

    val icon
        get() = when (this) {
            ARCHIVE -> PBIcons.archive
            DELETE -> PBIcons.trash
            RESTORE -> PBIcons.reset
        }

    val kind
        get() = if (this == DELETE) PbBtnKind.DANGER else PbBtnKind.SOFT
}

@Composable
internal fun ResourceActionButton(
    action: ResourceAction,
    enabled: Boolean,
    iconOnly: Boolean = false,
    onClick: () -> Unit,
) {
    PbButton(
        action.label,
        icon = action.icon,
        iconOnly = iconOnly,
        enabled = enabled,
        kind = action.kind,
        height = 32.dp,
        onClick = onClick,
    )
}

@Composable
internal fun ResourceConfirmationDialog(
    action: ResourceAction,
    name: String,
    detail: String,
    enabled: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    PbDialog(onDismiss = onDismiss, width = 360.dp) {
        Text("${action.label}「$name」？", style = T.sectionTitle)
        Spacer(Modifier.height(8.dp))
        Text(detail, style = T.caption)
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PbButton("取消", Modifier.weight(1f), onClick = onDismiss)
            PbButton(action.label, Modifier.weight(1f), icon = action.icon, kind = action.kind, enabled = enabled) {
                onConfirm()
                onDismiss()
            }
        }
    }
}

@Composable
internal fun LutArchiveConfirmation(store: Store, versionId: String?, onDismiss: () -> Unit) {
    val asset = store.luts.firstOrNull { it.versionId == versionId } ?: return
    ResourceConfirmationDialog(
        ResourceAction.DELETE,
        asset.name,
        "已有照片配方和预设仍可引用它。删除会从可选列表移除，并关闭正在使用的实时滤镜。可在已归档中恢复。",
        !store.lutBusy,
        onDismiss,
    ) { store.setUserLutArchived(asset.versionId, archived = true) }
}

@Composable
internal fun PoseDeleteConfirmation(store: Store, packId: String?, onDismiss: () -> Unit) {
    val pack = store.posePacks.firstOrNull { it.id == packId && !it.builtin } ?: return
    ResourceConfirmationDialog(
        ResourceAction.DELETE,
        pack.name,
        "将删除包内 ${pack.views.size} 个视角。如果当前选中了这个包，也会关闭姿势参考。",
        !store.poseImporting && !store.poseDeleting,
        onDismiss,
    ) { store.deletePosePack(pack.id) }
}

@Composable
internal fun PresetDeleteConfirmation(store: Store, presetId: String?, onDismiss: () -> Unit) {
    val preset = store.presets.firstOrNull { it.id == presetId } ?: return
    ResourceConfirmationDialog(
        ResourceAction.DELETE,
        preset.name,
        "删除后无法恢复。已经套用到照片的编辑效果会保留。",
        !store.presetBusy,
        onDismiss,
    ) { store.deletePreset(preset.id) }
}
