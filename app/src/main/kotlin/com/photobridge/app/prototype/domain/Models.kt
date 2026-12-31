package com.photobridge.app.prototype.domain

import com.photobridge.app.prototype.data.LiveMonitorSettings
import com.photobridge.app.prototype.data.PoseOverlaySettings
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.ToneCurve
import com.photobridge.core.model.ToneCurvePoint
import com.photobridge.core.model.ViewportSpec


enum class Page { PROJECTS, EDITOR, LIVE, MTP, SETTINGS }
enum class Tool { PRESET, ADJUST, PORTRAIT, STYLE, FRAME, CROP, EXPERIMENT }
enum class SaveStatus { SAVING, SAVED, FAILED }

enum class AdjustKey(val min: Float, val max: Float, val default: Float) {
    EXPOSURE(-5f, 5f, 0f),
    CONTRAST(-100f, 100f, 0f),
    SATURATION(0f, 200f, 100f),
    TEMPERATURE(-100f, 100f, 0f),
    TINT(-100f, 100f, 0f),
    BLACK_POINT(0f, 0.49f, 0f),
    WHITE_POINT(0.51f, 1f, 1f),
    GAMMA(0.5f, 2f, 1f),
    VIBRANCE(0f, 100f, 0f),
    SHARPEN(0f, 200f, 0f),
    HIGHLIGHTS(-100f, 100f, 0f),
    SHADOWS(-100f, 100f, 0f),
    FADE(0f, 0.5f, 0f),
    DEHAZE(0f, 100f, 0f),
    CLARITY(0f, 100f, 0f),
    VIGNETTE(-100f, 100f, 0f),
    DENOISE(0f, 100f, 0f),
    LIGHT_LIFT(0f, 100f, 0f),
}

data class CropRect(
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
)

data class Watermark(
    val enabled: Boolean = false,
    val text: String = "PHOTO BRIDGE · FIELD NOTES",
    val template: FrameTemplate? = null,
    val adjustments: Map<FrameTemplate, FrameSettings> = emptyMap(),
) {
    val active get() = template != null || (enabled && text.isNotBlank())
    val settings get() = template?.let { adjustments[it] ?: it.defaults }
}

data class Recipe(
    val exposure: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 100f,
    val temperature: Float = 0f,
    val tint: Float = 0f,
    val blackPoint: Float = 0f,
    val whitePoint: Float = 1f,
    val gamma: Float = 1f,
    val vibrance: Float = 0f,
    val sharpen: Float = 0f,
    val highlights: Float = 0f,
    val shadows: Float = 0f,
    val fade: Float = 0f,
    val dehaze: Float = 0f,
    val clarity: Float = 0f,
    val vignette: Float = 0f,
    val denoise: Float = 0f,
    val lightLift: Float = 0f,
    val hsl: List<Float> = List(24) { 0f },
    val toneCurve: List<ToneCurvePoint> = ToneCurve.IDENTITY,
    val redCurve: List<ToneCurvePoint> = ToneCurve.IDENTITY,
    val greenCurve: List<ToneCurvePoint> = ToneCurve.IDENTITY,
    val blueCurve: List<ToneCurvePoint> = ToneCurve.IDENTITY,
    val bw: Boolean = false,
    val rotation: Int = 0,
    val flipH: Boolean = false,
    val flipV: Boolean = false,
    val crop: CropRect? = null,
    val watermark: Watermark = Watermark(),
    val document: RecipeDocument? = null,
) {
    fun with(key: AdjustKey, value: Float): Recipe = when (key) {
        AdjustKey.EXPOSURE -> copy(exposure = value)
        AdjustKey.CONTRAST -> copy(contrast = value)
        AdjustKey.SATURATION -> copy(saturation = value)
        AdjustKey.TEMPERATURE -> copy(temperature = value)
        AdjustKey.TINT -> copy(tint = value)
        AdjustKey.BLACK_POINT -> copy(blackPoint = value)
        AdjustKey.WHITE_POINT -> copy(whitePoint = value)
        AdjustKey.GAMMA -> copy(gamma = value)
        AdjustKey.VIBRANCE -> copy(vibrance = value)
        AdjustKey.SHARPEN -> copy(sharpen = value)
        AdjustKey.HIGHLIGHTS -> copy(highlights = value)
        AdjustKey.SHADOWS -> copy(shadows = value)
        AdjustKey.FADE -> copy(fade = value)
        AdjustKey.DEHAZE -> copy(dehaze = value)
        AdjustKey.CLARITY -> copy(clarity = value)
        AdjustKey.VIGNETTE -> copy(vignette = value)
        AdjustKey.DENOISE -> copy(denoise = value)
        AdjustKey.LIGHT_LIFT -> copy(lightLift = value)
    }

    fun valueOf(key: AdjustKey): Float = when (key) {
        AdjustKey.EXPOSURE -> exposure
        AdjustKey.CONTRAST -> contrast
        AdjustKey.SATURATION -> saturation
        AdjustKey.TEMPERATURE -> temperature
        AdjustKey.TINT -> tint
        AdjustKey.BLACK_POINT -> blackPoint
        AdjustKey.WHITE_POINT -> whitePoint
        AdjustKey.GAMMA -> gamma
        AdjustKey.VIBRANCE -> vibrance
        AdjustKey.SHARPEN -> sharpen
        AdjustKey.HIGHLIGHTS -> highlights
        AdjustKey.SHADOWS -> shadows
        AdjustKey.FADE -> fade
        AdjustKey.DEHAZE -> dehaze
        AdjustKey.CLARITY -> clarity
        AdjustKey.VIGNETTE -> vignette
        AdjustKey.DENOISE -> denoise
        AdjustKey.LIGHT_LIFT -> lightLift
    }

    fun channelCurve(channel: Int): List<ToneCurvePoint> = when (channel) {
        0 -> redCurve
        1 -> greenCurve
        else -> blueCurve
    }

    fun withChannelCurve(channel: Int, points: List<ToneCurvePoint>): Recipe = when (channel) {
        0 -> copy(redCurve = points)
        1 -> copy(greenCurve = points)
        else -> copy(blueCurve = points)
    }

    fun resetTone(): Recipe = Recipe(
        rotation = rotation,
        flipH = flipH,
        flipV = flipV,
        crop = crop,
        watermark = watermark,
        document = document,
    )
}

data class Photo(
    val id: String,
    val projectId: String,
    val name: String,
    val src: String,
    val width: Int = 6000,
    val height: Int = 4000,
    val safe: Boolean = true,
    val createdAt: Long,
    val sizeBytes: Long = 0L,
    val recipe: Recipe = Recipe(),
    val past: List<Recipe> = emptyList(),
    val future: List<Recipe> = emptyList(),
    val save: SaveStatus = SaveStatus.SAVED,
    val draft: Boolean = false,
    val linked: Boolean = false,
)

data class ProjectCover(val name: String, val src: String)

data class Project(
    val id: String,
    val name: String,
    val createdAt: Long,
    val cover: ProjectCover? = null,
)

data class CameraState(
    val connected: Boolean = false,
    val model: String = "Sony α7 IV",
)

data class CropDraft(
    val active: Boolean = false,
    val rect: CropRect? = null,
    val ratio: String = "none",
) {
    val canRotateFrame: Boolean
        get() = active && rect != null && ratio != "none" && ratio != "free" && ratio != "1:1"
}

data class UiState(
    val tool: Tool = Tool.ADJUST,
    val compare: Boolean = false,
    val crop: CropDraft = CropDraft(),
    val exportOpen: Boolean = false,
    val exportSize: String = "2560",
    val exportCustom: String = "",
    val exportFormat: String = "jpeg",
    val exportMeta: String = "camera",
    val exportLocation: String = "album",
    val exportBg: String = "white",
    val exportQuality: Int = 97,
    val previewResOpen: Boolean = false,
    val previewRes: String = "2560",
    val previewCustom: String = "",
    val zoom: Int = 100,
    val thumbnailsOpen: Boolean = true,
    val panelOpen: Boolean = true,
    val histogramOpen: Boolean = true,
    val histogramDocked: Boolean = true,
    val portraitTab: String = "skin",
    val portraitFace: Int = 0,
    val presetStrength: Int = 100,
    val livePanel: String? = null,
    val sceneId: String? = null,
    val fnType: String? = null,
    val fnStep: Int = 2,
    val fnShots: Int = 5,
    val fnBracket: Int = 2,
    val fnHdrShots: Int = 3,
    val poseOverlay: PoseOverlaySettings = PoseOverlaySettings(),
    val guideId: String = "thirds",
    val liveMonitor: LiveMonitorSettings = LiveMonitorSettings(),
) {
    val previewCustomEdge: Int?
        get() = previewCustom.trim().toIntOrNull()?.takeIf { it in 1..8192 }

    val exportEdge: Int?
        get() = when (exportSize) {
            "full" -> 0
            "custom" -> exportCustom.toIntOrNull()?.takeIf { it in 1..32768 }
            else -> exportSize.toIntOrNull()?.takeIf { it in 1..32768 }
        }
}

data class AppState(
    val page: Page = Page.PROJECTS,
    val projectId: String? = null,
    val photoId: String? = null,
    val projects: List<Project> = emptyList(),
    val photos: List<Photo> = emptyList(),
    val camera: CameraState = CameraState(),
    val ui: UiState = UiState(),
)

sealed interface Action {
    data class ReplaceLibrary(val projects: List<Project>, val photos: List<Photo>) : Action
    data class SetPhotoDimensions(val photoId: String, val width: Int, val height: Int) : Action

    data class OpenProject(val projectId: String) : Action
    data object OpenSettings : Action
    data object CloseSettings : Action
    data object BackToProjects : Action

    data class OpenPhoto(val photoId: String) : Action
    data class SelectPhoto(val projectId: String, val photoId: String) : Action
    data object ToggleThumbnails : Action
    data object TogglePanel : Action
    data object ToggleHistogram : Action
    data object ToggleHistogramDock : Action
    data class SetTool(val tool: Tool) : Action
    data class SetPortraitTab(val tab: String) : Action
    data class SetPortraitFace(val index: Int) : Action
    data class SetPresetStrength(val value: Int) : Action

    data class SetRecipe(val photoId: String, val next: Recipe) : Action

    data class ApplyRecipe(val photoId: String, val next: Recipe, val base: Recipe) : Action

    data class SetAdjust(val key: AdjustKey, val value: Float) : Action
    data class SetHsl(val channel: Int, val component: Int, val value: Float) : Action
    data class SetToneCurve(val points: List<ToneCurvePoint>) : Action
    data class SetChannelCurve(val channel: Int, val points: List<ToneCurvePoint>) : Action
    data class SetBw(val enabled: Boolean) : Action
    data class CommitAdjust(val base: Recipe) : Action
    data object ResetAdjust : Action
    data object ResetAll : Action
    data object Undo : Action
    data object Redo : Action

    data class CropSet(val rect: CropRect) : Action
    data class CropRatio(val ratio: String) : Action
    data object CropRotateFrame : Action
    data class CropRotate(val delta: Int) : Action
    data class CropFlip(val horizontal: Boolean) : Action
    data object CropApply : Action
    data object CropCancel : Action

    data class ResolveDraft(val photoId: String, val restore: Boolean) : Action

    data class SetWatermark(val watermark: Watermark, val commit: Boolean = true) : Action
    data class CommitRecipe(val base: Recipe) : Action

    data class SetCompare(val on: Boolean) : Action
    data class SetZoom(val zoom: Int) : Action
    data class SetSave(val photoId: String, val status: SaveStatus) : Action

    data class ToggleExportSheet(val open: Boolean) : Action
    data class SetExportCustom(val edge: String) : Action
    data class SetExportSize(val size: String) : Action
    data class SetExportFormat(val format: String) : Action
    data class SetExportMeta(val policy: String) : Action
    data class SetExportLocation(val location: String) : Action
    data class SetExportBg(val bg: String) : Action
    data class SetExportQuality(val quality: Int) : Action

    data class TogglePreviewSheet(val open: Boolean) : Action
    data class SetPreviewRes(val res: String) : Action
    data class SetPreviewCustom(val edge: String) : Action

    data class SetLivePanel(val panel: String?) : Action
    data class SetScene(val sceneId: String?) : Action
    data class SetFnType(val fnType: String?) : Action
    data class SetFnParam(val key: String, val value: Int) : Action
    data class SetPoseOverlay(val settings: PoseOverlaySettings) : Action
    data class SetGuide(val guideId: String) : Action
    data class SetLiveMonitor(val settings: LiveMonitorSettings) : Action

    data class SetCamera(val connected: Boolean, val model: String) : Action

    data object GoLive : Action
    data object BackFromLive : Action

    data class OpenMtpGallery(val projectId: String) : Action
    data object BackFromMtp : Action
}

object Selectors {
    fun currentProject(state: AppState): Project? =
        state.projects.firstOrNull { it.id == state.projectId }

    fun currentPhoto(state: AppState): Photo? =
        state.photos.firstOrNull { it.id == state.photoId }

    fun photosOf(state: AppState, projectId: String): List<Photo> =
        state.photos.filter { it.projectId == projectId }.sortedByDescending { it.createdAt }
}

object Reducer {

    private val GUIDE_IDS = setOf("none", "thirds", "grid", "diagonal", "center")
    private val SCENE_IDS = setOf("portrait", "night_city", "sunset", "landscape", "mono")
    private val FN_IDS = setOf("hdr", "focus")

    fun reduce(state: AppState, action: Action): AppState {
        return when (action) {
            is Action.ReplaceLibrary -> {
                val projectId = state.projectId?.takeIf { id -> action.projects.any { it.id == id } }
                val projectPhotos = action.photos.filter { it.projectId == projectId }
                val photoId = state.photoId?.takeIf { id -> projectPhotos.any { it.id == id } }
                    ?: projectPhotos.maxByOrNull { it.createdAt }?.id
                state.copy(
                    projects = action.projects,
                    photos = action.photos,
                    projectId = projectId,
                    photoId = photoId,
                    page = if (projectId == null && state.page != Page.SETTINGS) Page.PROJECTS else state.page,
                    ui = if (projectId == null) state.ui.copy(crop = CropDraft(), compare = false) else state.ui,
                )
            }

            is Action.SetPhotoDimensions -> state.withPhoto(action.photoId) {
                it.copy(width = action.width, height = action.height)
            }

            is Action.OpenProject -> {
                if (state.projects.none { it.id == action.projectId }) state
                else {
                    val latest = state.photos
                        .filter { it.projectId == action.projectId }
                        .maxByOrNull { it.createdAt }
                    state.copy(
                        page = if (state.camera.connected) Page.LIVE else Page.EDITOR,
                        projectId = action.projectId,
                        photoId = latest?.id,
                        ui = state.ui.resetForEditor().copy(livePanel = null),
                    )
                }
            }

            Action.OpenSettings -> if (state.page == Page.PROJECTS) state.copy(page = Page.SETTINGS) else state

            Action.CloseSettings -> if (state.page == Page.SETTINGS) state.copy(page = Page.PROJECTS) else state

            Action.BackToProjects -> state.copy(
                page = Page.PROJECTS,
                projectId = null,
                photoId = null,
                ui = state.ui.copy(crop = CropDraft(), compare = false, exportOpen = false),
            )


            is Action.OpenPhoto -> {
                val photo = state.photos.firstOrNull { it.id == action.photoId }
                if (photo == null) state
                else state.copy(
                    page = Page.EDITOR,
                    projectId = photo.projectId,
                    photoId = photo.id,
                    ui = state.ui.resetForEditor(),
                )
            }

            is Action.SelectPhoto ->
                if (state.projectId == action.projectId) state.copy(photoId = action.photoId)
                else state

            Action.ToggleThumbnails ->
                state.copy(ui = state.ui.leaveCrop().copy(thumbnailsOpen = !state.ui.thumbnailsOpen))

            Action.TogglePanel ->
                state.copy(ui = state.ui.leaveCrop().copy(panelOpen = !state.ui.panelOpen))

            Action.ToggleHistogram ->
                state.copy(ui = state.ui.leaveCrop().copy(histogramOpen = !state.ui.histogramOpen))

            Action.ToggleHistogramDock ->
                state.copy(ui = state.ui.leaveCrop().copy(histogramDocked = !state.ui.histogramDocked))

            is Action.SetTool -> setTool(state, action.tool)

            is Action.SetPortraitTab -> state.copy(
                ui = state.ui.copy(portraitTab = if (action.tab == "shape") "shape" else "skin"),
            )

            is Action.SetPortraitFace -> state.copy(ui = state.ui.copy(portraitFace = action.index.coerceIn(0, 7)))

            is Action.SetPresetStrength ->
                state.copy(ui = state.ui.copy(presetStrength = action.value.coerceIn(0, 100)))

            is Action.SetRecipe -> {
                val photo = state.photos.firstOrNull { it.id == action.photoId } ?: return state
                if (photo.recipe == action.next) state
                else state.withPhoto(photo.id) {
                    it.copy(recipe = action.next, save = SaveStatus.SAVING)
                }
            }

            is Action.ApplyRecipe -> {
                val photo = state.photos.firstOrNull { it.id == action.photoId } ?: return state
                if (photo.recipe == action.next) state
                else state.withPhoto(photo.id) {
                    it.copy(
                        recipe = action.next,
                        past = if (action.base == action.next) it.past else it.past + action.base,
                        future = emptyList(),
                        save = SaveStatus.SAVING,
                    )
                }
            }

            is Action.SetAdjust -> {
                val photo = state.photo() ?: return state
                val value = action.value.coerceIn(action.key.min, action.key.max)
                val recipe = photo.recipe.with(action.key, value)
                state.withPhoto(photo.id) { it.copy(recipe = recipe, save = SaveStatus.SAVING) }
            }

            is Action.SetHsl -> {
                val photo = state.photo() ?: return state
                val index = action.channel * 3 + action.component
                if (index !in 0 until 24) return state
                val hsl = photo.recipe.hsl.toMutableList()
                hsl[index] = action.value.coerceIn(-100f, 100f)
                state.withPhoto(photo.id) {
                    it.copy(recipe = it.recipe.copy(hsl = hsl.toList()), save = SaveStatus.SAVING)
                }
            }

            is Action.SetBw -> {
                val photo = state.photo() ?: return state
                if (photo.recipe.bw == action.enabled) state
                else state.withPhoto(photo.id) { it.commitRecipe(it.recipe.copy(bw = action.enabled)) }
            }

            is Action.SetToneCurve -> {
                val photo = state.photo() ?: return state
                val points = action.points
                if (photo.recipe.toneCurve == points) state
                else state.withPhoto(photo.id) {
                    it.copy(recipe = it.recipe.copy(toneCurve = points), save = SaveStatus.SAVING)
                }
            }

            is Action.SetChannelCurve -> {
                val photo = state.photo() ?: return state
                if (action.channel !in 0..2) return state
                val points = action.points
                if (photo.recipe.channelCurve(action.channel) == points) state
                else state.withPhoto(photo.id) {
                    it.copy(
                        recipe = it.recipe.withChannelCurve(action.channel, points),
                        save = SaveStatus.SAVING,
                    )
                }
            }

            is Action.CommitAdjust -> {
                val photo = state.photo() ?: return state
                if (action.base == photo.recipe) state
                else state.withPhoto(photo.id) { it.commit(action.base) }
            }

            Action.ResetAdjust -> {
                val photo = state.photo() ?: return state
                val next = photo.recipe.resetTone()
                if (next == photo.recipe) state
                else state.withPhoto(photo.id) { it.commitRecipe(next) }
            }

            Action.ResetAll -> {
                val photo = state.photo() ?: return state
                state.withPhoto(photo.id) {
                    it.copy(
                        recipe = Recipe(), past = emptyList(), future = emptyList(),
                        draft = false, save = SaveStatus.SAVING,
                    )
                }.copy(ui = state.ui.leaveCrop().copy(
                    compare = false, portraitFace = 0, portraitTab = "skin", presetStrength = 100,
                ))
            }

            Action.Undo -> {
                val photo = state.photo() ?: return state
                val prev = photo.past.lastOrNull() ?: return state
                state.withPhoto(photo.id) {
                    it.copy(
                        recipe = prev,
                        past = it.past.dropLast(1),
                        future = listOf(it.recipe) + it.future,
                        save = SaveStatus.SAVING,
                    )
                }.copy(ui = state.ui.leaveCrop())
            }

            Action.Redo -> {
                val photo = state.photo() ?: return state
                val next = photo.future.firstOrNull() ?: return state
                state.withPhoto(photo.id) {
                    it.copy(
                        recipe = next,
                        past = it.past + it.recipe,
                        future = it.future.drop(1),
                        save = SaveStatus.SAVING,
                    )
                }.copy(ui = state.ui.leaveCrop())
            }

            is Action.CropSet -> {
                if (!state.ui.crop.active) state
                else state.copy(ui = state.ui.copy(crop = state.ui.crop.copy(rect = action.rect)))
            }

            is Action.CropRatio -> {
                val photo = state.photo() ?: return state
                if (!state.ui.crop.active) return state
                val rect = when (action.ratio) {
                    "none" -> null
                    "free" -> state.ui.crop.rect ?: defaultCropRect()
                    else -> centeredRect(photo, action.ratio)
                }
                state.copy(ui = state.ui.copy(crop = state.ui.crop.copy(ratio = action.ratio, rect = rect)))
            }

            Action.CropRotateFrame -> {
                val photo = state.photo() ?: return state
                val draft = state.ui.crop
                val rect = draft.rect ?: return state
                if (!draft.canRotateFrame) return state
                val rotated = rotateFrame(rect, displayedAspect(photo))
                state.copy(ui = state.ui.copy(crop = draft.copy(rect = rotated)))
            }

            is Action.CropRotate -> {
                val quarterTurns = Math.floorMod(action.delta / 90, 4)
                if (quarterTurns == 0) state else transformCropImage(state, swapAxes = quarterTurns % 2 == 1) {
                    var viewport = it
                    repeat(quarterTurns) { viewport = viewport.rotateClockwise() }
                    viewport
                }
            }

            is Action.CropFlip -> transformCropImage(state) {
                if (action.horizontal) it.mirrorHorizontal() else it.mirrorVertical()
            }

            Action.CropApply -> {
                val photo = state.photo() ?: return state
                if (!state.ui.crop.active) return state
                val rect = state.ui.crop.rect
                val updated = if (rect == photo.recipe.crop) state else state.withPhoto(photo.id) {
                    it.commitRecipe(it.recipe.copy(crop = rect))
                }
                updated.copy(ui = updated.ui.leaveCrop())
            }

            Action.CropCancel -> state.copy(ui = state.ui.leaveCrop())

            is Action.ResolveDraft -> {
                val photo = state.photos.firstOrNull { it.id == action.photoId } ?: return state
                state.withPhoto(photo.id) {
                    if (action.restore) it.copy(draft = false, save = SaveStatus.SAVED)
                    else it.copy(
                        recipe = Recipe(),
                        past = emptyList(),
                        future = emptyList(),
                        draft = false,
                        save = SaveStatus.SAVED,
                    )
                }
            }

            is Action.SetWatermark -> {
                val photo = state.photo() ?: return state
                if (photo.recipe.watermark == action.watermark) return state
                val next = photo.recipe.copy(watermark = action.watermark)
                state.withPhoto(photo.id) {
                    if (action.commit) it.commitRecipe(next)
                    else it.copy(recipe = next, save = SaveStatus.SAVING)
                }
            }

            is Action.CommitRecipe -> {
                val photo = state.photo() ?: return state
                if (action.base == photo.recipe) state
                else state.withPhoto(photo.id) { it.commit(action.base) }
            }

            is Action.SetCompare -> {
                val ui = if (action.on) state.ui.leaveCrop() else state.ui
                state.copy(ui = ui.copy(compare = action.on))
            }

            is Action.SetZoom -> state.copy(ui = state.ui.copy(zoom = action.zoom.coerceIn(100, 300)))

            is Action.SetSave -> state.withPhoto(action.photoId) { it.copy(save = action.status) }

            is Action.ToggleExportSheet -> {
                val ui = if (action.open) state.ui.leaveCrop() else state.ui
                state.copy(ui = ui.copy(exportOpen = action.open))
            }

            is Action.SetExportCustom -> state.copy(ui = state.ui.copy(exportCustom = action.edge.filter { it in '0'..'9' }.take(5)))
            is Action.SetExportSize -> state.copy(ui = state.ui.copy(exportSize = action.size))

            is Action.SetExportFormat -> state.copy(
                ui = state.ui.copy(
                    exportFormat = if (action.format == "png") "png" else "jpeg",
                    exportMeta = if (action.format == "png") "none" else state.ui.exportMeta,
                    exportQuality = if (action.format == "png") 100 else if (state.ui.exportFormat == "png") 97 else state.ui.exportQuality,
                ),
            )

            is Action.SetExportMeta -> state.copy(ui = state.ui.copy(exportMeta = action.policy))

            is Action.SetExportLocation -> state.copy(ui = state.ui.copy(exportLocation = action.location))

            is Action.SetExportBg -> state.copy(ui = state.ui.copy(exportBg = action.bg))

            is Action.SetExportQuality ->
                state.copy(ui = state.ui.copy(exportQuality = action.quality.coerceIn(1, 100)))

            is Action.TogglePreviewSheet -> {
                val ui = if (action.open) state.ui.leaveCrop() else state.ui
                state.copy(ui = ui.copy(previewResOpen = action.open))
            }

            is Action.SetPreviewRes -> state.copy(ui = state.ui.copy(previewRes = action.res))

            is Action.SetPreviewCustom -> state.copy(ui = state.ui.copy(previewCustom = action.edge.take(5)))

            is Action.SetLivePanel -> {
                if (state.page != Page.LIVE) state
                else state.copy(ui = state.ui.copy(livePanel = action.panel))
            }

            is Action.SetScene -> {
                if (action.sceneId != null && action.sceneId !in SCENE_IDS) state
                else state.copy(ui = state.ui.copy(sceneId = action.sceneId, livePanel = null))
            }

            is Action.SetFnType -> {
                if (action.fnType != null && action.fnType !in FN_IDS) state
                else state.copy(ui = state.ui.copy(fnType = action.fnType))
            }

            is Action.SetFnParam -> {
                val ui = when (action.key) {
                    "fnStep" -> state.ui.copy(fnStep = action.value.coerceIn(1, 3))
                    "fnBracket" -> state.ui.copy(fnBracket = action.value.coerceIn(1, 3))
                    "fnShots" -> state.ui.copy(fnShots = action.value.coerceIn(3, 7))
                    "fnHdrShots" -> state.ui.copy(fnHdrShots = action.value.coerceIn(3, 7))
                    else -> state.ui
                }
                state.copy(ui = ui)
            }

            is Action.SetPoseOverlay -> {
                val clean = action.settings.sanitized()
                if (clean == state.ui.poseOverlay) state
                else state.copy(ui = state.ui.copy(poseOverlay = clean))
            }

            is Action.SetGuide -> {
                if (action.guideId !in GUIDE_IDS) state
                else state.copy(ui = state.ui.copy(guideId = action.guideId, livePanel = null))
            }

            is Action.SetLiveMonitor -> {
                val clean = action.settings.sanitized()
                if (clean == state.ui.liveMonitor) state
                else state.copy(ui = state.ui.copy(liveMonitor = clean))
            }


            is Action.SetCamera -> {
                val model = action.model.takeIf { it.isNotBlank() } ?: state.camera.model
                if (state.camera.connected == action.connected && state.camera.model == model) state
                else state.copy(
                    camera = CameraState(action.connected, model),
                    ui = if (!action.connected && state.ui.sceneId != null) {
                        state.ui.copy(sceneId = null)
                    } else state.ui,
                )
            }

            Action.GoLive -> {
                if (state.page == Page.LIVE) state
                else state.copy(
                    page = Page.LIVE,
                    ui = state.ui.leaveCrop().copy(compare = false, livePanel = null),
                )
            }

            Action.BackFromLive -> state.copy(
                page = if (state.projectId != null) Page.EDITOR else Page.PROJECTS,
                ui = state.ui.copy(livePanel = null, poseOverlay = PoseOverlaySettings()),
            )

            is Action.OpenMtpGallery -> {
                if (state.projects.none { it.id == action.projectId }) state
                else {
                    state.copy(
                        page = Page.MTP,
                        projectId = action.projectId,
                        photoId = state.photoId?.takeIf { id ->
                            state.photos.any { it.id == id && it.projectId == action.projectId }
                        },
                        ui = state.ui.resetForEditor().copy(livePanel = null),
                    )
                }
            }

            Action.BackFromMtp -> state.copy(
                page = Page.PROJECTS,
                projectId = null,
                photoId = null,
                ui = state.ui.copy(crop = CropDraft(), compare = false, exportOpen = false, livePanel = null),
            )
        }
    }

    private fun transformCropImage(
        state: AppState,
        swapAxes: Boolean = false,
        transform: (ViewportSpec) -> ViewportSpec,
    ): AppState {
        val photo = state.photo() ?: return state
        val draft = state.ui.crop
        if (!draft.active) return state

        val recipe = photo.recipe
        val transformed = transform(recipe.toViewport())
        val next = recipe.copy(
            rotation = transformed.turns * 90,
            flipH = transformed.flipH,
            flipV = transformed.flipV,
            crop = recipe.crop?.let { transformed.cropRect() },
        )
        val rect = draft.rect?.let {
            if (it == recipe.crop) next.crop
            else transform(recipe.copy(crop = it).toViewport()).cropRect()
        }
        val ratio = if (swapAxes && rect != null && draft.ratio != "1:1") "free" else draft.ratio
        return state.withPhoto(photo.id) { it.commitRecipe(next) }
            .copy(ui = state.ui.copy(crop = draft.copy(rect = rect, ratio = ratio)))
    }

    private fun ViewportSpec.cropRect() =
        CropRect(left.toFloat(), top.toFloat(), (right - left).toFloat(), (bottom - top).toFloat())

    private fun UiState.leaveCrop(): UiState =
        if (tool == Tool.CROP) copy(tool = Tool.ADJUST, crop = CropDraft(), zoom = 100) else this

    private fun setTool(state: AppState, tool: Tool): AppState {
        if (state.page != Page.EDITOR) return state
        val base = state.ui.copy(tool = tool, compare = false, exportOpen = false)
        if (tool != Tool.CROP) return state.copy(ui = base.copy(crop = CropDraft()))
        val photo = state.photo()
        val existing = photo?.recipe?.crop
        return state.copy(
            ui = base.copy(
                crop = CropDraft(
                    active = true,
                    rect = existing,
                    ratio = if (existing == null) "none" else "free",
                ),
                zoom = 100,
            ),
        )
    }

    private fun AppState.photo(): Photo? = Selectors.currentPhoto(this)

    private fun AppState.withPhoto(id: String, fn: (Photo) -> Photo): AppState =
        copy(photos = photos.map { if (it.id == id) fn(it) else it })

    private fun Photo.commit(base: Recipe?): Photo {
        if (base == null || base == recipe) return this
        return copy(past = past + base, future = emptyList())
    }

    private fun Photo.commitRecipe(next: Recipe): Photo =
        copy(recipe = next, past = past + recipe, future = emptyList(), save = SaveStatus.SAVING)

    private fun UiState.resetForEditor(): UiState = copy(
        tool = Tool.ADJUST,
        compare = false,
        crop = CropDraft(),
        exportOpen = false,
        zoom = 100,
    )

    private fun defaultCropRect(): CropRect = CropRect(0.07f, 0.07f, 0.86f, 0.86f)

    private fun displayedAspect(photo: Photo): Float {
        val swapped = photo.recipe.rotation % 180 != 0
        val width = if (swapped) photo.height else photo.width
        val height = if (swapped) photo.width else photo.height
        return width.coerceAtLeast(1).toFloat() / height.coerceAtLeast(1)
    }

    private fun rotateFrame(rect: CropRect, aspect: Float): CropRect {
        val swappedWidth = rect.h / aspect
        val swappedHeight = rect.w * aspect
        val scale = 1f / maxOf(1f, swappedWidth, swappedHeight)
        val width = swappedWidth * scale
        val height = swappedHeight * scale
        val left = (rect.x + (rect.w - width) / 2f).coerceIn(0f, (1f - width).coerceAtLeast(0f))
        val top = (rect.y + (rect.h - height) / 2f).coerceIn(0f, (1f - height).coerceAtLeast(0f))
        return CropRect(left, top, width, height)
    }

    private fun centeredRect(photo: Photo, ratio: String): CropRect {
        val aspect = displayedAspect(photo)
        val (width, height) = ratio.split(":").map { it.toFloat() }
        val longToShort = maxOf(width, height) / minOf(width, height)
        val targetAspect = if (aspect < 1f) 1f / longToShort else longToShort
        val k = targetAspect / aspect
        var w = 0.86f
        var h = w / k
        if (h > 0.86f) {
            h = 0.86f
            w = h * k
        }
        return CropRect(round4((1 - w) / 2f), round4((1 - h) / 2f), round4(w), round4(h))
    }

    private fun round4(value: Float): Float = kotlin.math.round(value * 10000f) / 10000f
}

object PreviewAssets {
    const val LAKE = "snow_lake"
    const val FOREST = "forest"
    const val DUSK = "dusk"
}

fun createInitialState(): AppState = AppState(page = Page.PROJECTS)

internal fun Recipe.toViewport(): ViewportSpec {
    val turns = Math.floorMod(rotation, 360) / 90
    val rect = crop ?: return ViewportSpec(turns = turns, flipH = flipH, flipV = flipV)
    val left = rect.x.toDouble().coerceIn(0.0, 0.999)
    val top = rect.y.toDouble().coerceIn(0.0, 0.999)
    return ViewportSpec(
        turns = turns,
        flipH = flipH,
        flipV = flipV,
        left = left,
        top = top,
        right = (rect.x + rect.w).toDouble().coerceIn(left + 0.001, 1.0),
        bottom = (rect.y + rect.h).toDouble().coerceIn(top + 0.001, 1.0),
    )
}

private val RAW_EXTENSIONS = setOf("ARW", "CR2", "CR3", "NEF", "NRW", "RAF", "DNG", "ORF", "RW2")

val Photo.isRaw: Boolean
    get() = name.substringAfterLast('.', "").uppercase() in RAW_EXTENSIONS
