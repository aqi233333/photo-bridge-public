package com.photobridge.app.prototype.data

import kotlin.math.abs
import kotlin.math.roundToInt

const val POSE_ALPHA_MIN = 0.25f
const val POSE_ALPHA_MAX = 0.85f
const val POSE_ALPHA_DEFAULT = 0.6f
const val POSE_SCALE_MIN = 0.25f
const val POSE_SCALE_MAX = 4f
const val POSE_SCALE_DEFAULT = 1f

const val POSE_OFFSET_LIMIT = 0.5f

enum class PoseColor(val rgb: Int, val label: String) {
    AMBER(0xFFAA00, "琥珀黄"),
    WHITE(0xFFFFFF, "纯白"),
    GREEN(0x44DD88, "翠绿"),
    CYAN(0x44CCFF, "青蓝"),
}

enum class PoseAlphaLevel(val mainAlpha: Int, val outlineAlpha: Int, val detailAlpha: Int) {
    FULL(0xFF, 0xAA, 0x8C),
    A25(0x44, 0x33, 0x11),
    A40(0x66, 0x44, 0x33),
    A60(0x99, 0x66, 0x44),
    A85(0xDD, 0x99, 0x66),
    ;

    companion object {
        fun forAlpha(alpha: Float): PoseAlphaLevel {
            if (!alpha.isFinite()) return A60
            val clean = alpha.coerceIn(POSE_ALPHA_MIN, POSE_ALPHA_MAX)
            val candidates = listOf(A25 to 0.25f, A40 to 0.40f, A60 to 0.60f, A85 to 0.85f)
            return candidates.minByOrNull { kotlin.math.abs(it.second - clean) }?.first ?: A60
        }
    }
}

enum class PoseAngle(val code: Int, val label: String, val rank: Int) {
    NONE(0, "单视角", 6),
    FRONT(1, "正面", 0),
    DIAG(2, "斜侧", 1),
    SIDE(3, "侧面", 2),
    HIGH(4, "俯视", 3),
    LOW(5, "仰视", 4),
    BACK(6, "背面", 5),
    ;

    companion object {
        fun fromCode(code: Int): PoseAngle = entries.firstOrNull { it.code == code } ?: NONE
    }
}

sealed interface PoseArtwork {
    data class ImageFile(val absolutePath: String) : PoseArtwork
    data class ZpposeEntry(val bundlePath: String, val index: Int) : PoseArtwork
}

data class PoseView(
    val id: String,
    val label: String,
    val artwork: PoseArtwork,
)

data class PosePack(
    val id: String,
    val name: String,
    val views: List<PoseView>,
    val builtin: Boolean = false,
)

data class PoseOverlaySettings(
    val packId: String? = null,
    val viewId: String? = null,
    val alpha: Float = POSE_ALPHA_DEFAULT,
    val mirror: Boolean = false,
    val rotationDeg: Float = 0f,
    val color: PoseColor = PoseColor.AMBER,
    val scale: Float = POSE_SCALE_DEFAULT,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
) {
    val active: Boolean get() = !packId.isNullOrBlank() && !viewId.isNullOrBlank()

    val transformed: Boolean
        get() = abs(scale - POSE_SCALE_DEFAULT) > 0.001f ||
            abs(offsetX) > 0.001f ||
            abs(offsetY) > 0.001f

    fun sanitized(): PoseOverlaySettings {
        val pack = packId?.takeIf { it.isNotBlank() }
        val view = viewId?.takeIf { it.isNotBlank() }
        val keep = pack != null && view != null
        val cleanAlpha = if (alpha.isFinite()) alpha.coerceIn(POSE_ALPHA_MIN, POSE_ALPHA_MAX) else POSE_ALPHA_DEFAULT
        val cleanScale = if (scale.isFinite()) scale.coerceIn(POSE_SCALE_MIN, POSE_SCALE_MAX) else POSE_SCALE_DEFAULT
        val cleanOffsetX = if (offsetX.isFinite()) offsetX.coerceIn(-POSE_OFFSET_LIMIT, POSE_OFFSET_LIMIT) else 0f
        val cleanOffsetY = if (offsetY.isFinite()) offsetY.coerceIn(-POSE_OFFSET_LIMIT, POSE_OFFSET_LIMIT) else 0f

        val cleanRotation = if (rotationDeg.isFinite()) {
            val quarter = ((rotationDeg / 90f).roundToInt() % 4 + 4) % 4
            quarter * 90f
        } else {
            0f
        }
        return copy(
            packId = if (keep) pack else null,
            viewId = if (keep) view else null,
            alpha = cleanAlpha,
            rotationDeg = cleanRotation,
            scale = if (keep) cleanScale else POSE_SCALE_DEFAULT,
            offsetX = if (keep) cleanOffsetX else 0f,
            offsetY = if (keep) cleanOffsetY else 0f,
        )
    }

    fun withPose(packId: String?, viewId: String?): PoseOverlaySettings =
        if (packId == this.packId && viewId == this.viewId) this
        else copy(
            packId = packId,
            viewId = viewId,
            scale = POSE_SCALE_DEFAULT,
            offsetX = 0f,
            offsetY = 0f,
        )

    fun resetTransform(): PoseOverlaySettings =
        if (scale == POSE_SCALE_DEFAULT && offsetX == 0f && offsetY == 0f) this
        else copy(scale = POSE_SCALE_DEFAULT, offsetX = 0f, offsetY = 0f)

    fun transformedByGesture(
        viewWidth: Float,
        viewHeight: Float,
        centroidX: Float,
        centroidY: Float,
        panX: Float,
        panY: Float,
        zoom: Float,
    ): PoseOverlaySettings {
        if (!active || viewWidth <= 0f || viewHeight <= 0f) return this
        val safe = sanitized()
        val safeZoom = if (zoom.isFinite() && zoom > 0f) zoom else 1f
        val nextScale = (safe.scale * safeZoom).coerceIn(POSE_SCALE_MIN, POSE_SCALE_MAX)
        val factor = nextScale / safe.scale
        val centerX = viewWidth / 2f
        val centerY = viewHeight / 2f
        val oldTx = safe.offsetX * viewWidth
        val oldTy = safe.offsetY * viewHeight
        val nextTx = centroidX + panX - centerX + (centerX + oldTx - centroidX) * factor
        val nextTy = centroidY + panY - centerY + (centerY + oldTy - centroidY) * factor
        return safe.copy(
            scale = nextScale,
            offsetX = (nextTx / viewWidth).coerceIn(-POSE_OFFSET_LIMIT, POSE_OFFSET_LIMIT),
            offsetY = (nextTy / viewHeight).coerceIn(-POSE_OFFSET_LIMIT, POSE_OFFSET_LIMIT),
        )
    }
}

data class PoseNameInfo(
    val group: String,
    val angle: PoseAngle,
)

data class PoseImportView(
    val fileName: String,
    val label: String,
    val angle: PoseAngle,
    val sourceIndex: Int,
)

data class PoseImportPlan(
    val packName: String,
    val views: List<PoseImportView>,
)

private val POSE_IMAGE_EXTENSIONS = listOf(".jpeg", ".jpg", ".png")

private val POSE_ANGLE_SUFFIXES = listOf(
    "three_quarter" to PoseAngle.DIAG,
    "profile" to PoseAngle.SIDE,
    "bottom" to PoseAngle.LOW,
    "front" to PoseAngle.FRONT,
    "above" to PoseAngle.HIGH,
    "below" to PoseAngle.LOW,
    "diag" to PoseAngle.DIAG,
    "side" to PoseAngle.SIDE,
    "high" to PoseAngle.HIGH,
    "back" to PoseAngle.BACK,
    "rear" to PoseAngle.BACK,
    "low" to PoseAngle.LOW,
    "top" to PoseAngle.HIGH,
    "3q" to PoseAngle.DIAG,
)

fun poseDisplayName(rawName: String): String = rawName.trim()

fun stripPoseImageExtension(fileName: String): String {
    val lower = fileName.lowercase()
    val ext = POSE_IMAGE_EXTENSIONS.firstOrNull { lower.endsWith(it) && fileName.length > it.length }
    return if (ext != null) fileName.dropLast(ext.length) else fileName
}

fun parsePoseFileName(fileName: String): PoseNameInfo {
    val stem = stripPoseImageExtension(fileName).trim()
    val lower = stem.lowercase()
    for ((suffix, angle) in POSE_ANGLE_SUFFIXES) {
        if (lower.length > suffix.length && lower.endsWith(suffix)) {
            val separator = stem[lower.length - suffix.length - 1]
            if (separator == '_' || separator == '-') {
                val group = stem.substring(0, lower.length - suffix.length - 1).trim()
                return PoseNameInfo(group.ifEmpty { stem }, angle)
            }
        }
    }
    return PoseNameInfo(stem.ifEmpty { "pose" }, PoseAngle.NONE)
}

fun planPoseImport(fileNames: List<String>): PoseImportPlan {
    val parsed = fileNames.mapIndexed { index, name ->
        Triple(index, name, parsePoseFileName(name))
    }
    val firstGroup = parsed.firstOrNull()?.third?.group?.ifBlank { "导入的姿势" } ?: "导入的姿势"
    val sameGroup = parsed.isNotEmpty() && parsed.all { it.third.group.equals(firstGroup, ignoreCase = true) }
    val ordered = if (sameGroup && parsed.any { it.third.angle != PoseAngle.NONE }) {
        parsed.sortedWith(compareBy({ it.third.angle.rank }, { it.first }))
    } else {
        parsed
    }
    val used = HashMap<String, Int>()
    val views = ordered.map { (index, name, info) ->
        val base = if (info.angle != PoseAngle.NONE) info.angle.label else "视角 ${index + 1}"
        val count = (used[base] ?: 0) + 1
        used[base] = count
        val label = if (count == 1) base else "$base $count"
        PoseImportView(fileName = name, label = label, angle = info.angle, sourceIndex = index)
    }
    return PoseImportPlan(packName = firstGroup, views = views)
}
