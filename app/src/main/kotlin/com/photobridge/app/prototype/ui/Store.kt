package com.photobridge.app.prototype.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.hardware.usb.UsbDevice
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import com.photobridge.app.diagnostics.Diagnostics
import com.photobridge.app.diagnostics.EditorFailures
import com.photobridge.app.diagnostics.EditorPrompt
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import com.photobridge.app.prototype.data.EngineBackends
import com.photobridge.app.prototype.data.CameraController
import com.photobridge.app.prototype.data.DcpLibrary
import com.photobridge.app.prototype.data.BuiltinFilters
import com.photobridge.app.prototype.data.LiveLook
import com.photobridge.app.prototype.data.LiveLookSource
import com.photobridge.app.prototype.data.LiveMonitorSettings
import com.photobridge.app.prototype.data.MultiframeMode
import com.photobridge.app.prototype.data.PoseOverlaySettings
import com.photobridge.app.prototype.data.SafeShutter
import com.photobridge.app.prototype.data.SafeShutterPolicy
import com.photobridge.app.prototype.data.SeriesPostCapture
import com.photobridge.app.prototype.data.applyEditorStyle
import com.photobridge.app.prototype.data.applyLiveLook
import com.photobridge.app.prototype.data.editorCaptureStyle
import com.photobridge.app.prototype.data.captureCropFromMask
import com.photobridge.app.prototype.data.composeAndPublishDoubleExposure
import com.photobridge.app.prototype.data.composeProjectMultiframe
import com.photobridge.app.prototype.data.readResourceBytes
import com.photobridge.app.prototype.data.resourceDisplayName
import com.photobridge.app.prototype.data.importResourceBatch
import com.photobridge.app.prototype.data.ResourceImportSummary
import com.photobridge.app.prototype.data.ResourceInstall
import com.photobridge.app.prototype.data.LutLibrary
import com.photobridge.app.prototype.data.MultiframeCapturePlan
import com.photobridge.app.prototype.data.multiframeFailure
import com.photobridge.app.prototype.data.readMultiframeCapturePlan
import com.photobridge.app.prototype.data.writeMultiframeCapturePlan
import com.photobridge.app.prototype.data.FrameLayout
import com.photobridge.app.prototype.data.FrameMetadata
import com.photobridge.app.prototype.data.PhotoFrameComposer
import com.photobridge.app.prototype.data.PhotoLibrary
import com.photobridge.app.prototype.data.PhotoLinks
import com.photobridge.app.prototype.data.PoseArtworkLoader
import com.photobridge.app.prototype.data.PosePack
import com.photobridge.app.prototype.data.PosePackStore
import com.photobridge.app.prototype.data.PortraitAnalyzer
import com.photobridge.app.prototype.data.PortraitAssets
import com.photobridge.app.prototype.data.PresetLibrary
import com.photobridge.app.prototype.data.ProjectEdits
import com.photobridge.app.prototype.data.ProjectPhotoEntry
import com.photobridge.app.prototype.data.RecipeCodec
import com.photobridge.app.prototype.data.RecipeRepository
import com.photobridge.app.prototype.data.ProjectSyncPending
import com.photobridge.app.prototype.domain.Action
import com.photobridge.app.prototype.domain.Page
import com.photobridge.app.prototype.domain.Photo
import com.photobridge.app.prototype.domain.Project
import com.photobridge.app.prototype.domain.ProjectCover
import com.photobridge.app.prototype.domain.Recipe
import com.photobridge.app.prototype.domain.Reducer
import com.photobridge.app.prototype.domain.SaveStatus
import com.photobridge.app.prototype.domain.Selectors
import com.photobridge.app.prototype.domain.ShapeParam
import com.photobridge.app.prototype.domain.SkinParam
import com.photobridge.app.prototype.domain.Tool
import com.photobridge.app.prototype.domain.createInitialState
import com.photobridge.app.prototype.domain.isRaw
import com.photobridge.app.prototype.domain.withParam
import com.photobridge.ptp.ExposureReadout
import com.photobridge.ptp.MTP_OPEN_PROMPT
import com.photobridge.ptp.MtpDownloadResult
import com.photobridge.ptp.MtpFolderListResult
import com.photobridge.ptp.MtpListResult
import com.photobridge.ptp.MtpPhoto
import com.photobridge.ptp.MtpPhotoDetail
import com.photobridge.stitch.StitchException
import com.photobridge.core.model.CubeLut
import com.photobridge.core.model.ExportSpec
import com.photobridge.core.model.KelvinTintWhitePoint
import com.photobridge.core.model.LutAsset
import com.photobridge.core.model.LutCodec
import com.photobridge.core.model.MetadataPolicy
import com.photobridge.core.model.OutputFormat
import com.photobridge.core.model.PortraitAnalysisData
import com.photobridge.core.model.PortraitAnalysisIdentity
import com.photobridge.core.model.PortraitCodec
import com.photobridge.core.model.PortraitShapeBinding
import com.photobridge.core.model.PortraitShapeCodec
import com.photobridge.core.model.PortraitShapeParameters
import com.photobridge.core.model.PortraitShapeSource
import com.photobridge.core.model.PortraitShapeSpec
import com.photobridge.core.model.PortraitSkinBinding
import com.photobridge.core.model.PortraitSkinParameters
import com.photobridge.core.model.PortraitSkinSpec
import com.photobridge.core.model.PresetDocument
import com.photobridge.core.model.PresetSummary
import com.photobridge.core.model.RawDevelopCodec
import com.photobridge.core.model.RawDevelopSpec
import com.photobridge.core.model.dcp.DcpParser
import com.photobridge.core.model.dcp.DcpReference
import com.photobridge.engine.raw.NativeRaw
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.render.BitmapFrame
import com.photobridge.core.render.ImageWorkAdmission
import com.photobridge.core.render.OutputEncoder
import com.photobridge.core.render.RenderLimit
import com.photobridge.core.render.RenderPurpose
import com.photobridge.core.render.RenderRequest
import com.photobridge.data.export.JpegEncoder
import com.photobridge.data.export.PngEncoder
import com.photobridge.engine.gpu.GpuRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.max

enum class ToastTone { INFO, OK, WARN }

data class ToastMsg(val text: String, val tone: ToastTone)

data class MtpItemUi(
    val photo: MtpPhoto,
    val thumb: Bitmap? = null,
    val thumbFailed: Boolean = false,
    val infoLoaded: Boolean = false,
)

sealed interface MtpListState {
    data object Idle : MtpListState
    data object Loading : MtpListState
    data class Ready(val items: List<MtpItemUi>, val deviceName: String) : MtpListState
    data class Unavailable(val message: String) : MtpListState
    data class Error(val message: String) : MtpListState
}

data class MtpImportProgress(val done: Int, val total: Int, val currentName: String)

sealed interface Modal {
    data class Draft(val photoId: String) : Modal
    data object Reanalyze : Modal
}

data class PortraitStatus(
    val faceCount: Int,
    val createdLabel: String,
    val stale: Boolean,
)

enum class MediaAccess { NONE, PARTIAL, FULL }

class Store(
    private val scope: CoroutineScope,
    private val context: Context? = null,
) {

    var state by mutableStateOf(createInitialState())
        private set

    var modal by mutableStateOf<Modal?>(null)
    var toast by mutableStateOf<ToastMsg?>(null)

    private val editorFailures = EditorFailures()
    private val editorReports = androidx.compose.runtime.mutableStateListOf<EditorPrompt>()
    internal val editorPrompt: EditorPrompt? get() = editorReports.firstOrNull()

    internal fun dismissEditorPrompt(report: EditorPrompt) {
        editorReports.remove(report)
    }

    internal fun reportFailure(operation: String, error: Throwable, job: EnginePreview.PreviewJob? = null) {
        if (context == null || error is CancellationException) return
        scope.launch {
            val geometry = job?.let {
                val fixed = runCatching { PortraitShapeCodec.read(it.recipe)?.source }.getOrNull()
                "maxSide=${it.maxSide} raw=${it.raw}" +
                    (fixed?.let { source -> " grid=${source.baseWidth}x${source.baseHeight}" } ?: "")
            }.orEmpty()
            val detail = editorFailures.describe(operation, error, android.os.SystemClock.elapsedRealtime(), geometry)
                ?: return@launch
            Log.e("PhotoBridge", detail)
            try {
                val file = withContext(Dispatchers.IO) {
                    val size = job?.takeUnless { it.raw }?.let {
                        runCatching { PhotoLibrary.dimensionsOf(it.source) }.getOrNull()
                    }
                    Diagnostics.saveEditorReport(
                        if (size == null) detail else detail + "source=${size.first}x${size.second}\n",
                    )
                }
                val reason = if (error is RenderLimit) renderErrorText(error) else "${operation}失败"
                editorReports.add(EditorPrompt(reason, file))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showToast("无法保存异常日志，请检查存储空间", ToastTone.WARN)
            }
        }
    }

    var mediaAccess by mutableStateOf(MediaAccess.NONE)
        private set
    val permissionGranted get() = mediaAccess != MediaAccess.NONE
    var libraryLoading by mutableStateOf(false)
        private set
    var libraryReady by mutableStateOf(context == null)
        private set
    var onRequestPermission: (() -> Unit)? = null

    var previewFrame by mutableStateOf<BitmapFrame?>(null)
        private set
    var previewPhotoId by mutableStateOf<String?>(null)
        private set
    var previewRendering by mutableStateOf(false)
        private set
    var previewError by mutableStateOf<String?>(null)
        private set

    var compareFrame by mutableStateOf<BitmapFrame?>(null)
        private set
    var comparePhotoId by mutableStateOf<String?>(null)
        private set
    var compareRendering by mutableStateOf(false)
        private set

    var exporting by mutableStateOf(false)
        private set

    var portraitBusy by mutableStateOf(false)
        private set

    var debugPortraitOverlay by mutableStateOf(false)
        private set

    var luts by mutableStateOf<List<LutAsset>>(emptyList())
        private set
    var archivedLuts by mutableStateOf<List<LutAsset>>(emptyList())
        private set
    var lutBusy by mutableStateOf(false)
        private set
    internal var lutImportSummary by mutableStateOf<ResourceImportSummary?>(null)
        private set
    internal var poseImportSummary by mutableStateOf<ResourceImportSummary?>(null)
        private set
    var presets by mutableStateOf<List<PresetSummary>>(emptyList())
        private set
    var presetBusy by mutableStateOf(false)
        private set

    var liveLook by mutableStateOf<LiveLook?>(null)
        private set
    private var liveLookLut: CubeLut? = null
    private var liveLookJob: Job? = null
    private var liveLookSelectionJob by mutableStateOf<Job?>(null)
    val liveLookPreparing: Boolean get() = liveLookSelectionJob != null
    private data class CaptureRecipe(
        val look: LiveLook?,
        val aspectMask: Float?,
        val editorStyle: Recipe? = null,
    )

    private var pendingCaptureRecipe: CaptureRecipe? = null

    private fun snapshotCaptureRecipe(): CaptureRecipe =
        if (state.page == Page.EDITOR) {
            CaptureRecipe(null, null, editorCaptureStyle(state))
        } else {
            CaptureRecipe(liveLook, state.ui.liveMonitor.aspectMask)
        }

    private fun clearCaptureRecipe(snapshot: CaptureRecipe) {
        if (pendingCaptureRecipe === snapshot) pendingCaptureRecipe = null
    }
    private var pendingSelectPhotoId: String? = null

    private val shutterPrefs = context?.getSharedPreferences("safe_shutter", Context.MODE_PRIVATE)
    var safeShutterEnabled by mutableStateOf(shutterPrefs?.getBoolean("enabled", false) ?: false)
        private set
    var safeShutterPolicy by mutableStateOf(
        SafeShutterPolicy(
            cropFactor = shutterPrefs?.getFloat("cropFactor", 1f) ?: 1f,
            stabilizationStops = shutterPrefs?.getFloat("stabilizationStops", 0f) ?: 0f,
            toleranceStops = shutterPrefs?.getFloat("toleranceStops", 0f) ?: 0f,
            manualFocalLengthMm = shutterPrefs?.getInt("manualFocalLengthMm", 0)
                ?.takeIf { it > 0 },
        ).sanitized(),
    )
        private set

    internal val poseLoader = PoseArtworkLoader()
    private val posePackStore = context?.let { PosePackStore(it) }
    var posePacks by mutableStateOf<List<PosePack>>(emptyList())
        private set
    var poseImporting by mutableStateOf(false)
        private set
    var poseDeleting by mutableStateOf(false)
        private set
    private var poseImagesSaved by mutableStateOf(0)
    private var poseImageTotal by mutableStateOf(0)
    val poseImportStatus: String
        get() = if (poseImageTotal > 0) "正在导入姿势图片 $poseImagesSaved/$poseImageTotal…"
        else "正在导入姿势包…"

    init {
        val packStore = posePackStore
        if (packStore != null) {
            scope.launch {
                val loaded = withContext(Dispatchers.IO) {
                    runCatching { packStore.packs() }.getOrNull()
                }
                if (loaded != null) posePacks = loaded
            }
        }
    }

    private val projectEdits = context?.let(::ProjectEdits)
    private val repository = context?.let { RecipeRepository(it, projectEdits) }
    internal val frameComposer = context?.let { PhotoFrameComposer() }
    private val portraitAssets = context?.let(::PortraitAssets)
    private val lutLibrary = context?.let(::LutLibrary)
    private val dcpLibrary = context?.let(::DcpLibrary)
    private val builtinFilters = context?.let { BuiltinFilters(it.assets) }

    val builtinFilterList: List<BuiltinFilters.Entry> = builtinFilters?.entries() ?: emptyList()

    private val resolveLutAsset: (String, String) -> CubeLut = { versionId, hash ->
        if (lutLibrary?.find(versionId, hash) != null) {
            lutLibrary.resolve(versionId, hash)
        } else {
            builtinFilters?.resolve(versionId, hash) ?: error("LUT 资产不存在")
        }
    }
    private val presetLibrary = context?.let(::PresetLibrary)
    private val renderBudgetBytes: Long =
        context?.let(EngineBackends::workingBudgetFor) ?: (256L * 1024 * 1024)
    private val backends =
        if (portraitAssets != null && lutLibrary != null) {
            EngineBackends(
                portraitAssets,
                resolveLutAsset,
                renderBudgetBytes,
                gpuConfig = context?.let { EngineBackends.gpuConfigFor(it) },
                shaderAssets = context?.assets,
                resolveDcp = dcpLibrary?.let { it::resolve },
            )
        } else {
            null
        }
    private val analyzer =
        if (context != null && backends != null) {
            PortraitAnalyzer(context, { backends.jpeg.profileId })
        } else {
            null
        }
    private val curvePreviews = CurvePreviewQueue()
    private var curveWakeup: Job? = null
    private var previewSignature: String? = null
    private var compareSignature: String? = null
    private var previewHashJob: Job? = null
    private val sourceHashes = mutableMapOf<String, String>()

    init {
        luts = lutLibrary?.installed() ?: emptyList()
        archivedLuts = lutLibrary?.archived() ?: emptyList()
        presets = presetLibrary?.list() ?: emptyList()
    }

    val cameraController: CameraController? = context?.let { ctx ->
        CameraController(
            ctx,
            scope,
            onState = { cameraState ->
                val connected = cameraState is com.photobridge.ptp.CameraState.Connected
                val model = (cameraState as? com.photobridge.ptp.CameraState.Connected)?.deviceName ?: ""
                if (!connected) pendingCaptureRecipe = null
                state = Reducer.reduce(state, Action.SetCamera(connected, model))
            },
            onNotice = { text, ok -> showToast(text, if (ok) ToastTone.OK else ToastTone.WARN) },
            onPhotos = ::importCameraPhotos,
        )
    }

    init {
        cameraController?.start()
        cameraController?.setLiveMonitor(state.ui.liveMonitor)
    }

    var projectSync by mutableStateOf(projectEdits?.available == true)
        private set

    private val backendFor: (Boolean) -> com.photobridge.core.render.ImageBackend = {
        backends?.gpu ?: error("GPU 图像引擎不可用")
    }

    private var loggedPreviewRoute: GpuRoute? = null

    private fun BitmapFrame.forDisplay(): BitmapFrame {
        if (!bitmap.isPremultiplied) bitmap.setPremultiplied(true)
        return this
    }

    private fun notePreviewRoute() {
        val route = backends?.gpu?.lastRoute ?: return
        if (route != loggedPreviewRoute) {
            loggedPreviewRoute = route
            Log.i("PhotoBridge", "preview route: $route")
        }
    }

    private val enginePreview =
        EnginePreview(
            backendFor = backendFor,
            onFrame = { job, frame ->
                if (job.photoId != previewPhotoId || job.signature != previewSignature) {
                    frame.bitmap.recycle()
                } else {
                    previewFrame = frame.forDisplay()
                    val photo = Selectors.currentPhoto(state)
                    if (photo?.id == job.photoId && (photo.width != frame.baseWidth || photo.height != frame.baseHeight)) {
                        state = Reducer.reduce(state, Action.SetPhotoDimensions(photo.id, frame.baseWidth, frame.baseHeight))
                    }
                    previewRendering = false
                    previewError = null
                    notePreviewRoute()
                    drainCurvePreview()
                }
            },
            onError = { job, error ->
                if (job.photoId == previewPhotoId && job.signature == previewSignature) {
                    previewRendering = false
                    previewError = renderErrorText(error)
                    reportFailure("照片预览", error, job)
                    drainCurvePreview()
                }
            },
        )

    private val comparePreview =
        EnginePreview(
            backendFor = backendFor,
            onFrame = { job, frame ->
                if (job.photoId != comparePhotoId || job.signature != compareSignature) {
                    frame.bitmap.recycle()
                } else {
                    compareFrame = frame.forDisplay()
                    compareRendering = false
                    notePreviewRoute()
                }
            },
            onError = { job, error ->
                if (job.photoId == comparePhotoId && job.signature == compareSignature) {
                    reportFailure("原图对比", error, job)
                    compareRendering = false
                }
            },
        )

    private var toastJob: Job? = null
    private var libraryJob: Job? = null
    private var libraryScan = 0L
    private var focalJob: Job? = null
    private val coverDispatcher = Dispatchers.IO.limitedParallelism(2)
    private val covers = mutableMapOf<Project, ProjectCover?>()
    var coverGeneration by mutableIntStateOf(0)
        private set

    private fun clearCovers() {
        covers.clear()
        coverGeneration++
    }

    internal suspend fun loadCover(project: Project, generation: Int): ProjectCover? {
        val ctx = context ?: return null
        if (!permissionGranted || generation != coverGeneration) return null
        if (project in covers) return covers[project]
        val cover = try {
            withContext(coverDispatcher) { PhotoLibrary.firstPhoto(ctx, project) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            reportFailure("读取项目封面", error)
            return null
        }
        if (generation != coverGeneration || !permissionGranted || state.projectId != null) return null
        covers[project] = cover
        return cover
    }

    private var pendingAction: Action? = null
    private var portraitJob: Job? = null
    private var portraitPhotoId: String? = null
    private val rebuilding = mutableSetOf<String>()
    private val saveJobs = mutableMapOf<String, Job>()

    var creatingProject by mutableStateOf(false)
        private set
    private var createAfterPermission: String? = null

    var mtpListState by mutableStateOf<MtpListState>(MtpListState.Idle)
        private set
    var mtpProgressiveStatus by mutableStateOf<String?>(null)
        private set
    var mtpSelected by mutableStateOf<Set<Long>>(emptySet())
        private set
    var mtpImporting by mutableStateOf(false)
        private set
    var mtpImportProgress by mutableStateOf<MtpImportProgress?>(null)
        private set
    private var mtpWindowHandles: List<Long> = emptyList()
    private var mtpWindowJob: Job? = null
    private var mtpWindowToken = 0
    private var mtpGeneration = 0
    private var mtpListJob: Job? = null

    fun createProject(folderName: String) {
        val ctx = context ?: return
        if (creatingProject) return
        if (!permissionGranted) {
            createAfterPermission = folderName
            requestPermission()
            return
        }
        creatingProject = true
        scope.launch {
            try {
                val name = withContext(Dispatchers.IO) { PhotoLibrary.createProject(ctx, folderName) }
                refreshLibrary()
                showToast("已创建「$name」", ToastTone.OK)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                showToast("新建项目失败，请检查存储权限和可用空间", ToastTone.WARN)
            } finally {
                creatingProject = false
            }
        }
    }

    fun onPermission(access: MediaAccess) {
        if (access != mediaAccess || access == MediaAccess.PARTIAL) clearCovers()
        mediaAccess = access
        if (access == MediaAccess.NONE) {
            libraryScan++
            focalJob?.cancel()
            libraryJob?.cancel()
            libraryLoading = false
            state = Reducer.reduce(state, Action.ReplaceLibrary(emptyList(), emptyList()))
            schedulePreview()
        } else if (access == MediaAccess.PARTIAL) {
            state = state.copy(photos = state.photos.filter { it.projectId == state.projectId })
        }
        val granted = permissionGranted
        val pending = createAfterPermission
        createAfterPermission = null
        if (granted && pending != null) createProject(pending)
        else if (granted) refreshLibrary()
        else libraryReady = true
    }

    fun requestPermission() {
        onRequestPermission?.invoke() ?: showToast("无法申请照片访问权限", ToastTone.WARN)
    }

    fun linkProjectTree(uri: Uri, deletingProjectId: String): Boolean {
        val edits = projectEdits ?: return false
        if (!edits.attach(uri)) {
            showToast("请授权内部存储的 ${PhotoLibrary.displayPath()} 目录，项目未删除", ToastTone.WARN)
            return false
        }
        projectSync = true
        showToast("已链接项目目录，后续配方随项目保存", ToastTone.OK)
        scope.launch {
            val remaining = state.photos.filterNot { it.projectId == deletingProjectId }
            val synced = withContext(Dispatchers.IO) { repository?.syncToProject(remaining) ?: 0 }
            if (synced > 0) showToast("已把 $synced 个本机配方补写入项目目录", ToastTone.OK)
        }
        return true
    }

    fun deleteProject(project: com.photobridge.app.prototype.domain.Project) {
        val edits = projectEdits
        if (edits == null || !edits.available) {
            showToast("删除项目需要先授权项目目录", ToastTone.WARN)
            return
        }
        scope.launch {
            val deleted = withContext(Dispatchers.IO) {
                val photos = context?.let { PhotoLibrary.scanProject(it, project) }
                    .orEmpty().map { it.toPhoto(project.id) }
                val ok = runCatching { edits.deleteProject(project.id, project.name) }.getOrDefault(false)
                if (ok) {
                    photos.forEach { repository?.delete(it) }
                    if (context != null && !PhotoLinks.removeProject(context, project.name)) return@withContext false
                }
                ok
            }
            if (deleted) {
                showToast("已删除项目「${project.name}」", ToastTone.OK)
                refreshLibrary()
            } else {
                showToast("删除项目失败：${project.name}", ToastTone.WARN)
            }
        }
    }

    fun deletePhoto(photo: Photo) {
        val ctx = context ?: return
        val project = state.projects.firstOrNull { it.id == photo.projectId } ?: return
        saveJobs.remove(photo.id)?.cancel()
        rebuilding.remove(photo.id)
        scope.launch {
            val deleted = withContext(Dispatchers.IO) {
                if (photo.linked) PhotoLinks.remove(ctx, project.name, photo.src)
                else runCatching { File(photo.src).delete() }.getOrDefault(false)
            }
            if (deleted) {
                state = Reducer.reduce(state, Action.ReplaceLibrary(state.projects, state.photos.filterNot { it.id == photo.id }))
                schedulePreview()
                withContext(Dispatchers.IO) { repository?.delete(photo) }
                refreshLibrary()
                showToast(if (photo.linked) "已从项目移除照片链接" else "已删除照片", ToastTone.OK)
            } else {
                showToast("删除失败，请检查照片的存储权限", ToastTone.WARN)
            }
        }
    }

    fun refreshLibrary(reuseCovers: Boolean = false) {
        val ctx = context ?: run {
            libraryReady = true
            return
        }
        if (!permissionGranted) {
            requestPermission()
            return
        }
        val project = Selectors.currentProject(state)
        if (project == null && !reuseCovers) clearCovers()
        if (project != null) covers.remove(project)
        focalJob?.cancel()
        val scan = ++libraryScan
        libraryJob?.cancel()
        libraryLoading = true
        libraryJob = scope.launch {
            try {
                if (project == null) {
                    cameraController?.setLatestPhotoFocalLengthMm(null)
                    val projects = withContext(Dispatchers.IO) { PhotoLibrary.scanProjects(ctx) }
                    val ids = projects.mapTo(mutableSetOf(), Project::id)
                    covers.keys.retainAll(projects.toHashSet())
                    val retainedPhotos = state.photos.filter { it.projectId in ids }
                    state = Reducer.reduce(state, Action.ReplaceLibrary(projects, retainedPhotos))
                } else {
                    loadProject(ctx, project)
                }
                schedulePreview()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                reportFailure("刷新照片", error)
                showToast("刷新照片失败：${error.message ?: "无法读取项目"}", ToastTone.WARN)
            } finally {
                if (libraryScan == scan) {
                    libraryLoading = false
                    libraryReady = true
                }
            }
        }
    }

    private suspend fun loadProject(ctx: Context, project: Project) {
        val (indexed, validIds) = withContext(Dispatchers.IO) {
            val entries = PhotoLibrary.scanProject(ctx, project)
            entries to entries.mapTo(hashSetOf(), ProjectPhotoEntry::id)
        }
        if (state.projectId != project.id) return
        covers[project] = indexed.firstOrNull()?.cover()
        val initial = PhotoLibrary.initialPhoto(indexed, pendingSelectPhotoId, state.photoId)
        loadPhotoBatch(project, listOfNotNull(initial), validIds)
        pendingSelectPhotoId?.let { photoId ->
            pendingSelectPhotoId = null
            if (state.projectId == project.id && state.photos.any { it.id == photoId && it.projectId == project.id }) {
                dispatch(Action.SelectPhoto(project.id, photoId))
            }
        }

        focalJob = scope.launch {
            val focal = withContext(Dispatchers.IO) { PhotoLibrary.latestFocalLengthMm(indexed) }
            if (state.projectId == project.id) cameraController?.setLatestPhotoFocalLengthMm(focal)
        }
        if (indexed.size > 1) {
            withFrameNanos { }
            for (batch in indexed.asSequence().filterNot { it === initial }.chunked(24)) {
                loadPhotoBatch(project, batch, validIds)
            }
        }

        if (projectSync) {
            val projectPhotos = state.photos.filter { it.projectId == project.id }
            withContext(Dispatchers.IO) { repository?.syncToProject(projectPhotos) }
        }
    }

    private suspend fun loadPhotoBatch(project: Project, entries: List<ProjectPhotoEntry>, validIds: Set<String>) {
        val batchIds = entries.mapTo(hashSetOf(), ProjectPhotoEntry::id)
        val baseline = state.photos.filter { it.id in batchIds && it.projectId == project.id }.associateBy(Photo::id)
        val loaded = withContext(Dispatchers.IO) {
            entries.map { entry ->
                currentCoroutineContext().ensureActive()
                val photo = entry.toPhoto(project.id)
                repository?.load(photo)?.let { photo.copy(recipe = it) } ?: photo
            }
        }
        if (state.projectId != project.id) return
        val currentPhotos = state.photos.filter { it.projectId == project.id }.associateBy(Photo::id)
        val refreshed = loaded.map { scanned ->
            val current = currentPhotos[scanned.id]
            if (current != null && current.createdAt == scanned.createdAt && current.sizeBytes == scanned.sizeBytes) {
                if (current.recipe != baseline[scanned.id]?.recipe || current.save != SaveStatus.SAVED ||
                    current.recipe == scanned.recipe
                ) current
                else scanned.copy(width = current.width, height = current.height)
            } else scanned
        }
        val retained = state.photos.filter { it.projectId != project.id || (it.id in validIds && it.id !in batchIds) }
        state = Reducer.reduce(state, Action.ReplaceLibrary(state.projects, retained + refreshed))
        schedulePreview()
    }

    fun dispatch(action: Action) {
        if (action is Action.OpenPhoto) {
            val target = state.photos.firstOrNull { it.id == action.photoId }
            if (target?.draft == true) {
                pendingAction = action
                modal = Modal.Draft(target.id)
                return
            }
        }
        val reset = if (action == Action.ResetAll) Selectors.currentPhoto(state) else null
        if (reset != null) {
            editorFilterJob?.cancel()
            if (portraitPhotoId == reset.id) {
                portraitJob?.cancel()
                portraitBusy = false
            }
            previewHashJob?.cancel()
            previewPhotoId = null
            debugPortraitOverlay = false
        }
        val previousProjectId = state.projectId
        state = Reducer.reduce(state, action)
        if (reset != null) rebuildRecipe(reset)
        val openedProject = action is Action.OpenProject && state.projectId == action.projectId
        val closedProject = previousProjectId != null && state.projectId == null
        if (openedProject || closedProject) {
            refreshLibrary(reuseCovers = closedProject)
        }
        scheduleAutoSave()
        when (action) {
            is Action.SetToneCurve, is Action.SetChannelCurve, is Action.SetHsl -> {
                curvePreviews.changed()
                if (curveWakeup == null) drainCurvePreview()
            }
            is Action.CommitAdjust -> {
                curvePreviews.finish()
                curveWakeup?.cancel()
                curveWakeup = null
                drainCurvePreview()
            }
            else -> schedulePreview()
        }
        if (action is Action.SetCompare && action.on) scheduleCompare()
    }

    fun resolveDraft(restore: Boolean, discard: Boolean) {
        val target = modal as? Modal.Draft ?: return
        val pending = pendingAction
        modal = null
        pendingAction = null
        if (!restore && !discard) return
        dispatch(Action.ResolveDraft(target.photoId, restore))
        if (discard) {
            state.photos.firstOrNull { it.id == target.photoId }?.let { photo ->
                repository?.let { repo -> scope.launch(Dispatchers.IO) { repo.delete(photo) } }
            }
        }
        pending?.let { dispatch(it) }
        showToast(if (restore) "已恢复草稿编辑" else "已丢弃草稿", if (restore) ToastTone.OK else ToastTone.WARN)
    }

    fun exportLongEdge(photo: Photo): Int {
        val frame = previewFrame?.takeIf { previewPhotoId == photo.id }
        val width = frame?.baseWidth ?: photo.width
        val height = frame?.baseHeight ?: photo.height
        return RecipeCodec.exportLongEdge(photo.recipe, width, height)
    }

    fun startExport() {
        val photo = Selectors.currentPhoto(state) ?: return
        val ctx = context ?: return
        if (exporting) return
        if (photo.save != SaveStatus.SAVED) {
            showToast("照片保存中，暂时不能导出", ToastTone.WARN)
            return
        }
        val ui = state.ui
        val selectedEdge = ui.exportEdge ?: run {
            showToast("请输入有效的导出长边", ToastTone.WARN)
            return
        }
        val portrait = RecipeCodec.hasEnabledPortrait(photo.recipe.document)
        if (selectedEdge > 0) {
            val natural = exportLongEdge(photo)
            if (selectedEdge > natural) {
                showToast("导出长边超出原图长边（$natural px），不会放大；请选择更小尺寸", ToastTone.WARN)
                return
            }
        }
        val maxSide = selectedEdge
        val spec =
            if (ui.exportFormat == "png") {
                ExportSpec.png(maxSide)
            } else {
                ExportSpec(
                    maxSide = maxSide,
                    quality = ui.exportQuality,
                    backgroundArgb = when (ui.exportBg) {
                        "black" -> 0xFF000000.toInt()
                        "gray" -> 0xFF808080.toInt()
                        else -> 0xFFFFFFFF.toInt()
                    },
                    metadata = when (ui.exportMeta) {
                        "none" -> MetadataPolicy.NONE
                        "gps" -> MetadataPolicy.INCLUDE_GPS
                        else -> MetadataPolicy.CAMERA_ONLY
                    },
                    format = OutputFormat.JPEG,
                )
            }
        val project = state.projects.firstOrNull { it.id == photo.projectId }
        if (project == null) {
            showToast("未找到照片所属项目，无法导出", ToastTone.WARN)
            return
        }
        exporting = true
        showToast("正在导出成片…", ToastTone.INFO)
        scope.launch {
            val result =
                withContext(Dispatchers.IO) {
                    runCatching { exportPhoto(ctx, photo, project.name, spec, portrait) }
                }
            exporting = false
            result.onSuccess { (name, folder) ->
                showToast("已导出到「${project.name}/$folder」：$name", ToastTone.OK)
                dispatch(Action.ToggleExportSheet(false))
                refreshLibrary()
            }.onFailure { error ->
                reportFailure("导出", error)
                showToast("导出失败：${error.message ?: error.javaClass.simpleName}", ToastTone.WARN)
            }
        }
    }

    private fun exportPhoto(
        ctx: Context,
        photo: Photo,
        projectName: String,
        spec: ExportSpec,
        portrait: Boolean,
    ): Pair<String, String> {
        val source =
            if (photo.linked) {
                PhotoLinks.materialize(ctx, photo) ?: error("无法读取链接的原图")
            } else {
                File(photo.src)
            }
        if (!source.isFile) error("原片不存在")
        val backend = backendFor(photo.isRaw)
        val revision =
            if (portrait) {
                "sha256:${fileSha256(source)}"
            } else {
                "export:${photo.createdAt}:${photo.sizeBytes}"
            }
        val frame =
            backend.render(
                RenderRequest(
                    source = source,
                    sourceRevision = revision,
                    recipe = RecipeCodec.toDocument(photo.recipe),
                    maxSide = spec.maxSide,
                    purpose = RenderPurpose.FIXED_OUTPUT,
                ),
                { true },
            )
        try {
            val base = photo.name.substringBeforeLast('.').ifBlank { "成片" }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val displayName = "${base}_成片_$stamp.${spec.format.extension}"
            val dir = File(ctx.cacheDir, "export").apply { mkdirs() }
            val temp = File(dir, displayName)
            val encoder: OutputEncoder =
                when {
                    spec.format != OutputFormat.PNG -> JpegEncoder()
                    photo.recipe.watermark.active -> PngEncoder(budgetBytes = renderBudgetBytes)
                    else -> PngEncoder()
                }
            val output = if (photo.recipe.watermark.active) {
                renderFrameForExport(frame, source, photo, spec.maxSide)
            } else frame
            try {
                encoder.write(output, source, spec, temp, { true })
                if (!PhotoLibrary.publishExport(ctx, projectName, temp, displayName, spec.format.mimeType)) {
                    error("写入项目文件夹失败")
                }
            } finally {
                temp.delete()
                if (output !== frame) output.bitmap.recycle()
            }
            return displayName to PhotoLibrary.EXPORTS_FOLDER
        } finally {
            frame.bitmap.recycle()
        }
    }

    private fun renderFrameForExport(frame: BitmapFrame, source: File, photo: Photo, maxSide: Int): BitmapFrame =
        ImageWorkAdmission.run({ true }) {
            val composer = checkNotNull(frameComposer)
            val watermark = photo.recipe.watermark
            val input = frame.bitmap
            val layout = FrameLayout.calculate(input.width, input.height, watermark.template, watermark.settings)
            val (width, height) = layout.outputSize(maxSide)
            val bytes = width.toLong() * height * 4
            val convertAlpha = input.hasAlpha() && !input.isPremultiplied &&
                !photo.isRaw && source.extension.lowercase(Locale.US) !in setOf("jpg", "jpeg")
            if (width > 32768 || height > 32768 ||
                bytes * 2 + input.allocationByteCount.toLong() * (if (convertAlpha) 2 else 1) > renderBudgetBytes
            ) {
                error("画框成片超出当前设备的内存或尺寸限制，请选择较小的导出长边")
            }
            val drawInput = if (convertAlpha) {
                Bitmap.createBitmap(input.width, input.height, Bitmap.Config.ARGB_8888).apply {
                    val row = IntArray(input.width)
                    for (y in 0 until input.height) {
                        input.getPixels(row, 0, row.size, 0, y, row.size, 1)
                        setPixels(row, 0, row.size, 0, y, row.size, 1)
                    }
                }
            } else {
                if (!input.isPremultiplied) input.setPremultiplied(true)
                input
            }
            try {
                val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    if (watermark.template != null || !drawInput.hasAlpha()) output.setHasAlpha(false)
                    val background = if (watermark.template?.blurred == true) {
                        composer.background(drawInput, layout, checkNotNull(watermark.settings).backgroundBlur)
                    } else null
                    try {
                        val metadata = if (watermark.template != null) composer.metadata(source) else FrameMetadata()
                        composer.draw(Canvas(output), width.toFloat(), height.toFloat(), drawInput, watermark,
                            metadata, background)
                    } finally {
                        background?.recycle()
                    }
                    val immutable = if (Build.VERSION.SDK_INT >= 31) output.asShared()
                        else checkNotNull(output.copy(Bitmap.Config.ARGB_8888, false))
                    BitmapFrame(immutable, frame.sourceRevision, frame.recipeHash, maxSide, frame.approximate,
                        frame.baseWidth, frame.baseHeight)
                } finally {
                    output.recycle()
                }
            } finally {
                if (drawInput !== input) drawInput.recycle()
            }
        }


    fun analyzePortrait() {
        val photo = Selectors.currentPhoto(state) ?: return
        if (portraitBusy) return
        if (photo.isRaw) {
            showToast("RAW 人像分析暂不可用：需要在线性解拜耳基准上检测", ToastTone.WARN)
            return
        }
        if (analyzer == null || portraitAssets == null) {
            showToast("人像引擎未初始化", ToastTone.WARN)
            return
        }
        val document = RecipeCodec.toDocument(photo.recipe)
        val existing = runCatching { PortraitCodec.read(document) }.getOrNull()
        if (existing != null) {
            modal = Modal.Reanalyze
            return
        }
        startPortraitAnalysis(photo)
    }

    fun resolveReanalyze(confirm: Boolean) {
        modal = null
        if (confirm) Selectors.currentPhoto(state)?.let(::startPortraitAnalysis)
    }

    private fun startPortraitAnalysis(photo: Photo) {
        val analyzer = analyzer ?: return
        val assets = portraitAssets ?: return
        val ctx = context ?: return
        portraitBusy = true
        portraitPhotoId = photo.id
        portraitJob = scope.launch {
            try {
                val analyzed =
                    withContext(Dispatchers.IO) {
                        val source = materializeSource(ctx, photo) ?: error("无法读取原片")
                        val hash = fileSha256(source)
                        val baseDoc = RecipeCodec.toDocument(photo.recipe)
                        val developHash = PortraitAnalysisIdentity.developHash(baseDoc)
                        val viewport = RecipeCodec.committedViewport(photo.recipe)
                        val outcome =
                            analyzer.analyze(source, hash, developHash, viewport) {
                                state.photoId == photo.id && portraitBusy
                            }
                        when (outcome) {
                            is PortraitAnalyzer.Outcome.NoFace -> null
                            is PortraitAnalyzer.Outcome.Analyzed -> {
                                val data = outcome.data
                                val name =
                                    "人像分析 " +
                                        SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date())
                                val asset = assets.install(name, data) { state.photoId == photo.id && portraitBusy }
                                assets.recordViewport(asset.versionId, developHash)
                                asset to data
                            }
                        }
                    }
                portraitBusy = false
                if (analyzed == null) {
                    showToast("未检测到人脸，请换用正面清晰的照片", ToastTone.WARN)
                    return@launch
                }
                val (asset, data) = analyzed
                val current = state.photos.firstOrNull { it.id == photo.id } ?: return@launch
                val base = current.recipe
                if (PortraitAnalysisIdentity.developHash(RecipeCodec.toDocument(base)) != data.developHash) {
                    showToast("照片基准已改变，请重新分析", ToastTone.WARN)
                    return@launch
                }
                val existingDoc = PortraitShapeCodec.without(base.document ?: RecipeDocument.empty())
                val personIds = data.faces.map { UUID.randomUUID().toString() }
                val skinBindings =
                    data.faces.mapIndexed { index, face ->
                        PortraitSkinBinding(personIds[index], face.id, PortraitSkinParameters())
                    }
                val skin =
                    PortraitSkinSpec(
                        asset = asset,
                        bindings = skinBindings,
                        enabled = true,
                        autoHealVersion = 3,
                        wrinkleVersion = 4,
                        detailVersion = 4,
                    )
                val shapeBindings =
                    data.faces.mapIndexed { index, face ->
                        PortraitShapeBinding(personIds[index], face.id, PortraitShapeParameters())
                    }
                val shape =
                    PortraitShapeSpec(
                        asset = asset,
                        source =
                            PortraitShapeSource(
                                sourceHash = data.sourceHash,
                                developHash = data.developHash,
                                baseProfile = data.baseProfile,
                                baseWidth = data.baseWidth,
                                baseHeight = data.baseHeight,
                            ),
                        bindings = shapeBindings,
                        legacySkin = true,
                        enabled = false,
                        algorithmVersion = 12,
                    )
                val next = base.copy(document = PortraitShapeCodec.update(PortraitCodec.update(existingDoc, skin), shape))
                state = Reducer.reduce(state, Action.SetPortraitFace(0))
                dispatch(Action.ApplyRecipe(photo.id, next, base))
                showToast("已分析 ${data.faces.size} 张人脸，美肤已启用", ToastTone.OK)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportFailure("人像分析", e)
                showToast("人像分析失败：${e.message ?: e.javaClass.simpleName}", ToastTone.WARN)
            } finally {
                if (portraitJob == coroutineContext[Job]) {
                    portraitPhotoId = null
                    portraitBusy = false
                }
            }
        }
    }

    fun toggleDebugPortraitOverlay(enabled: Boolean) {
        debugPortraitOverlay = enabled
    }

    fun portraitDebugData(photo: Photo): PortraitAnalysisData? {
        val assets = portraitAssets ?: return null
        val document = photo.recipe.document ?: RecipeCodec.toDocument(photo.recipe)
        val spec = runCatching { PortraitCodec.read(document) }.getOrNull() ?: return null
        return runCatching { assets.resolve(spec.asset.versionId, spec.asset.hash) { true } }.getOrNull()
    }

    fun portraitStatus(): PortraitStatus? {
        val photo = Selectors.currentPhoto(state) ?: return null
        val document = photo.recipe.document ?: return null
        val spec = runCatching { PortraitCodec.read(document) }.getOrNull() ?: return null
        val entry = portraitAssets?.entry(spec.asset.versionId)
        val created =
            entry?.createdAt?.let {
                SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(it))
            } ?: "—"
        val expected =
            runCatching {
                val baseDoc = RecipeCodec.toDocument(photo.recipe)
                PortraitAnalysisIdentity.developHash(baseDoc)
            }.getOrNull()
        val stale = entry == null || (expected != null && entry.viewport.substringBefore('|') != expected)
        return PortraitStatus(spec.bindings.size, created, stale)
    }

    fun setSkinEnabled(enabled: Boolean) {
        val photo = Selectors.currentPhoto(state) ?: return
        val document = photo.recipe.document ?: return
        val spec = runCatching { PortraitCodec.read(document) }.getOrNull() ?: return
        if (spec.enabled == enabled) return
        var next =
            PortraitCodec.update(
                document,
                PortraitSkinSpec(spec.asset, spec.bindings, enabled, spec.autoHealVersion, spec.wrinkleVersion, spec.detailVersion),
            )
        val shape = runCatching { PortraitShapeCodec.read(next) }.getOrNull()
        if (shape != null && shape.legacySkin != enabled) {
            next =
                PortraitShapeCodec.update(
                    next,
                    PortraitShapeSpec(shape.asset, shape.source, shape.bindings, enabled, shape.enabled, 12),
                )
        }
        applyDocument(photo, next)
    }

    fun updateSkin(
        key: SkinParam,
        value: Double,
    ) {
        val photo = Selectors.currentPhoto(state) ?: return
        val document = photo.recipe.document ?: return
        val spec = runCatching { PortraitCodec.read(document) }.getOrNull() ?: return
        val index = state.ui.portraitFace
        if (index !in spec.bindings.indices) return
        val bindings =
            spec.bindings.mapIndexed { i, binding ->
                if (i == index) binding.copy(parameters = binding.parameters.withParam(key, value)) else binding
            }
        val next = PortraitSkinSpec(spec.asset, bindings, spec.enabled, 3, 4, 4)
        dispatch(Action.SetRecipe(photo.id, photo.recipe.copy(document = PortraitCodec.update(document, next))))
    }

    fun setShapeEnabled(enabled: Boolean) {
        val photo = Selectors.currentPhoto(state) ?: return
        val document = photo.recipe.document ?: return
        val spec = runCatching { PortraitShapeCodec.read(document) }.getOrNull() ?: return
        if (spec.enabled == enabled) return
        val next =
            PortraitShapeSpec(
                spec.asset,
                spec.source,
                spec.bindings,
                PortraitCodec.enabled(document),
                enabled,
                12,
            )
        applyDocument(photo, PortraitShapeCodec.update(document, next))
    }

    fun updateShape(
        key: ShapeParam,
        value: Double,
    ) {
        val photo = Selectors.currentPhoto(state) ?: return
        val document = photo.recipe.document ?: return
        val spec = runCatching { PortraitShapeCodec.read(document) }.getOrNull() ?: return
        val index = state.ui.portraitFace
        if (index !in spec.bindings.indices) return
        val bindings =
            spec.bindings.mapIndexed { i, binding ->
                if (i == index) binding.copy(parameters = binding.parameters.withParam(key, value)) else binding
            }
        val active = bindings.any { it.parameters.active }
        val next = PortraitShapeSpec(spec.asset, spec.source, bindings, PortraitCodec.enabled(document), active, 12)
        dispatch(Action.SetRecipe(photo.id, photo.recipe.copy(document = PortraitShapeCodec.update(document, next))))
    }

    fun commitNodes(base: Recipe) {
        val photo = Selectors.currentPhoto(state) ?: return
        if (photo.recipe != base) dispatch(Action.ApplyRecipe(photo.id, photo.recipe, base))
    }

    private fun applyDocument(
        photo: Photo,
        document: RecipeDocument,
    ) {
        dispatch(Action.ApplyRecipe(photo.id, photo.recipe.copy(document = document), photo.recipe))
    }


    fun importLuts(uris: List<Uri>) {
        val resolver = context?.contentResolver ?: return
        val library = lutLibrary ?: return
        if (uris.isEmpty() || lutBusy) return
        lutImportSummary = null
        lutBusy = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    importResourceBatch(uris, resolver::resourceDisplayName) { uri, name ->
                        val bytes = resolver.readResourceBytes(uri, CubeLut.MAX_BYTES)
                        when (library.install(bytes, name).status) {
                            LutLibrary.InstallStatus.INSTALLED -> ResourceInstall.INSTALLED
                            LutLibrary.InstallStatus.ALREADY_INSTALLED -> ResourceInstall.DUPLICATE
                            LutLibrary.InstallStatus.RESTORED -> ResourceInstall.RESTORED
                        }
                    }
                }
                refreshLuts(library)
                lutImportSummary = result
                showToast("LUT 导入 · ${result.text}", if (result.failed == 0) ToastTone.OK else ToastTone.WARN)
            } finally {
                lutBusy = false
            }
        }
    }

    private fun refreshLuts(library: LutLibrary) {
        luts = library.installed()
        archivedLuts = library.archived()
    }

    private var editorFilterJob by mutableStateOf<Job?>(null)
    val editorFilterLoading: Boolean get() = editorFilterJob?.isActive == true

    fun cancelEditorFilterLoad() {
        editorFilterJob?.cancel()
        editorFilterJob = null
    }

    fun selectUserLut(asset: LutAsset?) {
        cancelEditorFilterLoad()
        editLutDocument(commit = true) { document ->
            var next = document
            LutCodec.instances(next)
                .filter { it.instanceId != LutCodec.USER_INSTANCE }
                .forEach { next = LutCodec.remove(next, it.instanceId) }
            LutCodec.selectUserLut(next, asset)
        }
    }

    fun lutAmount(
        instanceId: String,
        amount: Double,
    ) {
        editLutDocument(commit = false) { LutCodec.amount(it, instanceId, amount.coerceIn(0.0, 1.0)) }
    }

    fun resolveUserLut(asset: LutAsset): CubeLut? =
        runCatching { lutLibrary?.resolve(asset.versionId, asset.contentHash) }.getOrNull()


    fun updateLiveLook(look: LiveLook?) {
        liveLookSelectionJob?.cancel()
        liveLookSelectionJob = null
        liveLookJob?.cancel()
        liveLookJob = null
        if (look == null) {
            liveLook = null
            liveLookLut = null
            cameraController?.setLiveLookLut(null, 0f)
            return
        }
        val clean = look.copy(
            amount = if (look.amount.isFinite()) look.amount.coerceIn(0f, 1f) else 0.75f,
        )
        liveLook = clean
        liveLookLut = null
        cameraController?.setLiveLookLut(null, 0f)
        val captured = clean
        liveLookJob = scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { resolveLiveLookLut(captured) } }
            val current = liveLook ?: return@launch
            if (current.copy(amount = captured.amount) != captured) return@launch
            result.onSuccess { lut ->
                liveLookLut = lut
                cameraController?.setLiveLookLut(lut, current.amount)
            }.onFailure { error ->
                reportFailure("实时滤镜", error)
                liveLook = null
                liveLookLut = null
                cameraController?.setLiveLookLut(null, 0f)
                showToast("实时滤镜不可用：${error.message ?: "资产缺失"}", ToastTone.WARN)
            }
        }
    }

    fun setLiveLookAmount(amount: Float) {
        val current = liveLook ?: return
        val clean = amount.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: current.amount
        if (clean == current.amount) return
        val next = current.copy(amount = clean)
        liveLook = next
        liveLookLut?.let { cameraController?.setLiveLookLut(it, clean) }
    }

    private fun resolveLiveLookLut(look: LiveLook): CubeLut =
        when (look.source) {
            LiveLookSource.BUILTIN_FILTER -> {
                val filterId = look.filterId ?: error("缺少内置滤镜 ID")
                val library = builtinFilters ?: error("内置滤镜库未初始化")
                val entry = library.entries().firstOrNull { it.id == filterId } ?: error("内置滤镜不存在")
                val asset = library.materialize(entry.id)
                library.resolve(asset.versionId, asset.contentHash) ?: error("内置滤镜资产缺失")
            }
            LiveLookSource.USER_LUT -> {
                val library = lutLibrary ?: error("用户 LUT 库未初始化")
                library.resolve(look.asset.versionId, look.asset.contentHash)
            }
        }

    fun selectLiveLookBuiltin(filterId: String?) {
        if (filterId == null) {
            updateLiveLook(null)
            return
        }
        liveLookSelectionJob?.cancel()
        liveLookSelectionJob = null
        val amount = liveLook?.amount ?: 0.75f
        val library = builtinFilters ?: run {
            showToast("内置滤镜库未初始化", ToastTone.WARN)
            return
        }
        liveLookSelectionJob = scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { library.materialize(filterId) } }
            liveLookSelectionJob = null
            result.onSuccess { asset ->
                val currentAmount = liveLook?.amount ?: amount
                updateLiveLook(LiveLook(asset, filterId, currentAmount, LiveLookSource.BUILTIN_FILTER))
            }.onFailure { error ->
                reportFailure("实时滤镜", error)
                showToast("实时滤镜不可用：${error.message ?: "内置滤镜缺失"}", ToastTone.WARN)
            }
        }
    }

    fun selectLiveLookUser(asset: LutAsset?) {
        if (asset == null) {
            updateLiveLook(null)
            return
        }
        updateLiveLook(LiveLook(asset, amount = liveLook?.amount ?: 0.75f, source = LiveLookSource.USER_LUT))
    }

    fun safeShutterWarning(exposure: ExposureReadout?): String? {
        if (!safeShutterEnabled || exposure == null) return null
        return SafeShutter.warningText(exposure, safeShutterPolicy)
    }

    fun setUserLutArchived(versionId: String, archived: Boolean) {
        val library = lutLibrary ?: return
        if (lutBusy) return
        lutBusy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { library.setArchived(versionId, archived) }
                refreshLuts(library)
                if (archived && liveLook?.source == LiveLookSource.USER_LUT && liveLook?.asset?.versionId == versionId) {
                    updateLiveLook(null)
                    showToast("已归档 LUT，实时滤镜已清空", ToastTone.OK)
                } else {
                    showToast(if (archived) "已归档 LUT" else "已恢复 LUT", ToastTone.OK)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                showToast("LUT 更新失败：${error.message ?: "无法写入索引"}", ToastTone.WARN)
            } finally {
                lutBusy = false
            }
        }
    }

    fun selectBuiltinFilter(filterId: String) {
        val library = builtinFilters ?: return
        val photoId = Selectors.currentPhoto(state)?.id ?: return
        editorFilterJob?.cancel()
        editorFilterJob = scope.launch {
            try {
                val asset = withContext(Dispatchers.IO) { library.materialize(filterId) }
                if (state.photoId != photoId) return@launch
                editLutDocument(commit = true) { base ->
                    var document = base
                    LutCodec.instances(base)
                        .filter { it.instanceId != LutCodec.BUILTIN_INSTANCE }
                        .forEach { document = LutCodec.remove(document, it.instanceId) }
                    LutCodec.selectBuiltin(document, asset, filterId)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                reportFailure("滤镜应用", error)
                showToast("滤镜应用失败：${error.message ?: error.javaClass.simpleName}", ToastTone.WARN)
            } finally {
                if (editorFilterJob == coroutineContext[Job]) editorFilterJob = null
            }
        }
    }

    private fun editLutDocument(
        commit: Boolean,
        transform: (RecipeDocument) -> RecipeDocument,
    ) {
        val photo = Selectors.currentPhoto(state) ?: return
        val base = photo.recipe
        val result = runCatching { transform(base.document ?: RecipeDocument.empty()) }
        result.onFailure {
            reportFailure("LUT 操作", it)
            showToast("LUT 操作失败：${it.message ?: it.javaClass.simpleName}", ToastTone.WARN)
        }
        result.onSuccess { document ->
            val next = base.copy(document = document)
            if (commit) {
                dispatch(Action.ApplyRecipe(photo.id, next, base))
            } else {
                dispatch(Action.SetRecipe(photo.id, next))
            }
        }
    }


    fun savePreset(name: String) {
        val photo = Selectors.currentPhoto(state) ?: return
        val library = presetLibrary ?: return
        val lutsLibrary = lutLibrary ?: return
        if (presetBusy) return
        presetBusy = true
        scope.launch {
            val result =
                withContext(Dispatchers.IO) {
                    runCatching {
                        val document = RecipeCodec.toDocument(photo.recipe)
                        val assets =
                            LutCodec.instances(document).distinctBy { it.versionId }.map { instance ->
                                lutsLibrary.find(instance.versionId, instance.hash)
                                    ?: builtinFilters?.find(instance.versionId, instance.hash)
                                    ?: error("缺少 LUT 资产，无法保存预设")
                            }
                        val preset = PresetDocument.capture(document, assets)
                        library.save(preset, name)
                    }
                }
            presetBusy = false
            result.onSuccess { summary ->
                presets = library.list()
                showToast("已保存预设「${summary.name}」", ToastTone.OK)
            }.onFailure { error ->
                reportFailure("保存预设", error)
                showToast("保存预设失败：${error.message ?: error.javaClass.simpleName}", ToastTone.WARN)
            }
        }
    }

    fun applyPreset(id: String) {
        val photo = Selectors.currentPhoto(state) ?: return
        val library = presetLibrary ?: return
        val strength = state.ui.presetStrength / 100.0
        scope.launch {
            val result =
                withContext(Dispatchers.IO) {
                    runCatching {
                        val preset = library.load(id)
                        require(preset.supported) { "预设版本不受支持" }
                        preset.apply(RecipeCodec.toDocument(photo.recipe), strength)
                    }
                }
            if (state.photos.firstOrNull { it.id == photo.id }?.recipe !== photo.recipe) return@launch
            result.onSuccess { document ->
                val next = RecipeCodec.fromDocument(document, photo.recipe.watermark)
                dispatch(Action.ApplyRecipe(photo.id, next, photo.recipe))
                showToast("已套用预设（${(strength * 100).toInt()}%）", ToastTone.OK)
            }.onFailure { error ->
                reportFailure("套用预设", error)
                showToast("套用预设失败：${error.message ?: error.javaClass.simpleName}", ToastTone.WARN)
            }
        }
    }

    fun deletePreset(id: String) {
        val library = presetLibrary ?: return
        if (presetBusy) return
        presetBusy = true
        scope.launch {
            try {
                val (deleted, updated) = withContext(Dispatchers.IO) {
                    library.delete(id) to library.list()
                }
                presets = updated
                if (deleted) {
                    showToast("已删除预设", ToastTone.INFO)
                } else {
                    showToast("删除预设失败：文件未能删除", ToastTone.WARN)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                showToast("删除预设失败：${error.message ?: "无法访问预设文件"}", ToastTone.WARN)
            } finally {
                presetBusy = false
            }
        }
    }


    internal var dcpImportSummary by mutableStateOf<ResourceImportSummary?>(null)
        private set

    internal suspend fun importedDcps(archived: Boolean = false) = withContext(Dispatchers.IO) {
        dcpLibrary?.installed(archived).orEmpty()
    }

    var dcpImportBusy by mutableStateOf(false)
        private set
    var dcpRevision by mutableIntStateOf(0)
        private set

    fun setDcpArchived(hash: String, archived: Boolean) {
        val library = dcpLibrary ?: return
        if (dcpImportBusy) return
        dcpImportBusy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { library.setArchived(hash, archived) }
                dcpRevision++
                showToast(if (archived) "已删除 DCP" else "已恢复 DCP", ToastTone.OK)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                showToast(error.message ?: "DCP 操作失败", ToastTone.WARN)
            } finally {
                dcpImportBusy = false
            }
        }
    }

    fun importDcps(uris: List<Uri>) {
        val resolver = context?.contentResolver ?: return
        val library = dcpLibrary ?: return
        if (uris.isEmpty() || dcpImportBusy) return
        dcpImportSummary = null
        dcpImportBusy = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    importResourceBatch(uris, resolver::resourceDisplayName) { uri, _ ->
                        library.install(resolver.readResourceBytes(uri, DcpParser.MAX_BYTES))
                    }
                }
                dcpImportSummary = result
                if (result.installed + result.restored > 0) dcpRevision++
                val detail = result.errors.firstOrNull()?.let { " · $it" }.orEmpty()
                showToast("DCP 导入 · ${result.text}$detail", if (result.failed == 0) ToastTone.OK else ToastTone.WARN)
            } finally {
                dcpImportBusy = false
            }
        }
    }

    fun rawDevelopSpec(): RawDevelopSpec? {
        val photo = Selectors.currentPhoto(state) ?: return null
        if (!photo.isRaw) return null
        return runCatching { RawDevelopCodec.read(RecipeCodec.toDocument(photo.recipe)) }.getOrNull()
    }

    internal fun availableFrameSource(photo: Photo): File? =
        context?.let { PhotoLinks.cached(it, photo) }

    internal suspend fun originalDimensions(photo: Photo): Pair<Int, Int>? {
        val ctx = context ?: return null
        return withContext(Dispatchers.IO) {
            runCatching { materializeSource(ctx, photo)?.let { PhotoLibrary.dimensionsOf(it, photo.isRaw) } }.getOrNull()
        }
    }

    internal suspend fun dcpProfiles(photo: Photo): List<DcpReference> {
        val ctx = context ?: return emptyList()
        val library = dcpLibrary ?: return emptyList()
        if (!photo.isRaw) return emptyList()
        return withContext(Dispatchers.IO) {
            val source = checkNotNull(materializeSource(ctx, photo)) { "照片无法读取" }
            val info = checkNotNull(NativeRaw.probe(source)) { "无法读取 RAW 的相机型号" }
            library.profilesFor(info.make, info.model)
        }
    }

    internal fun selectDcp(photoId: String, profile: DcpReference?) {
        val photo = Selectors.currentPhoto(state) ?: return
        if (photo.id != photoId || !photo.isRaw || state.ui.crop.active) return
        if (rawDevelopSpec()?.profile?.versionId == profile?.versionId) return
        editRawDocument(commit = true) { document ->
            RawDevelopCodec.write(document, RawDevelopCodec.read(document).copy(profile = profile))
        }
    }

    fun setRawEv(value: Double) {
        editRawDocument(commit = false) { RawDevelopCodec.update(it, "raw.ev", value.coerceIn(-3.0, 3.0)) }
    }

    fun setRawKelvin(
        kelvin: Double,
        tint: Int,
    ) {
        editRawDocument(commit = false) {
            RawDevelopCodec.withKelvin(
                it,
                kelvin.coerceIn(KelvinTintWhitePoint.MIN_KELVIN, KelvinTintWhitePoint.MAX_KELVIN),
                (tint.coerceIn(-100, 100)) * KelvinTintWhitePoint.TINT_UI_SCALE,
            )
        }
    }

    fun setRawCameraRelative() {
        editRawDocument(commit = true) { RawDevelopCodec.toCameraRelative(it) }
    }

    fun setRawLowLight(enabled: Boolean) {
        editRawDocument(commit = true) {
            RawDevelopCodec.write(it, RawDevelopCodec.read(it).copy(lowLight = enabled))
        }
    }

    private fun editRawDocument(
        commit: Boolean,
        transform: (RecipeDocument) -> RecipeDocument,
    ) {
        val photo = Selectors.currentPhoto(state) ?: return
        val base = photo.recipe
        val result = runCatching { transform(base.document ?: RecipeDocument.empty()) }
        result.onFailure {
            reportFailure("RAW 显影调整", it)
            showToast("RAW 显影调整失败：${it.message ?: it.javaClass.simpleName}", ToastTone.WARN)
        }
        result.onSuccess { document ->
            val next = base.copy(document = document)
            if (commit) {
                dispatch(Action.ApplyRecipe(photo.id, next, base))
            } else {
                dispatch(Action.SetRecipe(photo.id, next))
            }
        }
    }

    internal var multiframeCapturePlan by mutableStateOf(context?.let(::readMultiframeCapturePlan))
        private set

    internal fun saveMultiframeCapturePlan(plan: MultiframeCapturePlan) {
        context?.let { writeMultiframeCapturePlan(it, plan) }
        multiframeCapturePlan = plan
    }

    internal fun startMultiframeCapture(plan: MultiframeCapturePlan): Boolean {
        val ctx = context ?: return false
        val camera = cameraController ?: return false
        val project = Selectors.currentProject(state)
        if (!state.camera.connected || project == null) {
            showToast(if (project == null) "先打开一个项目" else "请先连接 USB 相机", ToastTone.WARN)
            return false
        }
        val captureRecipe = snapshotCaptureRecipe()
        if (plan.mode == MultiframeMode.DOUBLE_EXPOSURE) {
            val started = camera.startDoubleExposure { first, second ->
                val result = withContext(Dispatchers.IO) {
                    runCatching {
                        composeAndPublishDoubleExposure(
                            ctx, project.name, first, second, plan.options.exposureBlend,
                        )
                    }
                }
                result.onSuccess { name ->
                    showToast("双重曝光成片「$name」已保存到「${project.name}」的成片目录", ToastTone.OK)
                }.onFailure { error ->
                    if (error is CancellationException) throw error
                    reportFailure("双重曝光合成", error)
                    Log.w("DoubleExposure", "compose failed", error)
                    val reason = if (error is Exception) multiframeFailure(error) ?: error.message else error.message
                    showToast(
                        "双重曝光合成失败：${reason ?: "未知错误"}；将继续导入两张原片",
                        ToastTone.WARN,
                    )
                }
                val captures = withContext(Dispatchers.IO) {
                    runCatching { PhotoLibrary.importCapturedPhotos(ctx, project.name, listOf(first, second)) }
                        .getOrNull().orEmpty()
                }
                if (captures.isNotEmpty()) {
                    applyCaptureRecipe(project.id, captures, captureRecipe)
                    if (captures.size < 2) showToast("双重曝光仅导入 1 张，另一张仍在暂存目录", ToastTone.WARN)
                    refreshLibrary()
                } else {
                    showToast("双重曝光原片导入项目失败", ToastTone.WARN)
                }
                clearCaptureRecipe(captureRecipe)
            }
            if (started) {
                pendingCaptureRecipe = captureRecipe
                saveMultiframeCapturePlan(plan)
            } else {
                showToast("相机正在拍摄", ToastTone.WARN)
            }
            return started
        }
        var imported: List<PhotoLibrary.ImportedCapture> = emptyList()
        var started = false
        started = camera.captureSeries(
            plan,
            onImport = { files ->
                val captures = withContext(Dispatchers.IO) {
                    runCatching { PhotoLibrary.importCapturedPhotos(ctx, project.name, files) }
                        .getOrNull().orEmpty()
                }
                imported = captures
                if (captures.isNotEmpty()) {
                    applyCaptureRecipe(project.id, captures, captureRecipe)
                }
                clearCaptureRecipe(captureRecipe)
                refreshLibrary()
                captures.size
            },
            onPostCapture = {
                val captures = imported
                val photos = captures.map { photoFromImport(project.id, it) }
                when {
                    !plan.mode.autoComposeInLive -> SeriesPostCapture(
                        "已导入 ${captures.size} 张原片到「${project.name}」的原片目录；请到编辑页的「实验」→「离线合成工具」中选择「${plan.mode.label}」手动合成。",
                        ok = false,
                    )
                    photos.size !in plan.mode.minFrames..plan.mode.maxFrames -> SeriesPostCapture(
                        "已导入 ${captures.size} 张原片，不在「${plan.mode.label}」自动合成的 ${plan.mode.minFrames}..${plan.mode.maxFrames} 张范围内；请到编辑页的「实验」→「离线合成工具」中手动选择照片合成。",
                        ok = false,
                    )
                    else -> composeLiveMultiframe(ctx, project, plan, photos)
                }
            },
        )
        if (started) {
            pendingCaptureRecipe = captureRecipe
            saveMultiframeCapturePlan(plan)
        } else {
            showToast("相机正在拍摄", ToastTone.WARN)
        }
        return started
    }

    private suspend fun composeLiveMultiframe(
        ctx: Context,
        project: Project,
        plan: MultiframeCapturePlan,
        photos: List<Photo>,
    ): SeriesPostCapture = try {
        val name = composeProjectMultiframe(ctx, project, plan.mode, photos, plan.options) {}
        refreshLibrary()
        SeriesPostCapture(
            "${plan.mode.label}成片「$name」已自动保存到「${project.name}」的成片目录（${photos.size} 张原片已导入）。",
            ok = true,
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        if (failure is StitchException && failure.code == "STITCH_CANCELLED") {
            throw CancellationException("已取消自动合成")
        }
        reportFailure("自动合成", failure)
        Log.w("Multiframe", "live auto compose failed", failure)
        val reason = multiframeFailure(failure) ?: failure.message ?: "未知错误"
        SeriesPostCapture(
            "${plan.mode.label}自动合成失败：$reason；${photos.size} 张原片已导入「${project.name}」的原片目录，请到编辑页的「实验」→「离线合成工具」中手动合成。",
            ok = false,
        )
    }

    fun connectCamera() {
        val camera = cameraController
        if (camera == null) {
            showToast("相机管线未初始化", ToastTone.WARN)
            return
        }
        camera.connect()
        showToast(
            if (state.camera.connected) "相机已连接：${state.camera.model}" else "正在扫描 USB 相机…",
            ToastTone.INFO,
        )
    }

    fun connectCameraFromUsb(device: UsbDevice) {
        cameraController?.connect(device)
    }


    fun openMtpGallery(projectId: String) {
        if (state.projects.none { it.id == projectId }) return
        if (mtpImporting) {
            showToast("正在导入相机照片，请稍候", ToastTone.WARN)
            return
        }
        mtpGeneration++
        mtpListJob?.cancel()
        mtpListJob = null
        resetMtpWindow()
        mtpSelected = emptySet()
        mtpImportProgress = null
        mtpListState = MtpListState.Idle
        mtpProgressiveStatus = null
        dispatch(Action.OpenMtpGallery(projectId))
    }

    fun loadMtpPhotos(showPrompt: Boolean = true) {
        val camera = cameraController
        if (camera == null) {
            mtpListState = MtpListState.Unavailable(MTP_OPEN_PROMPT)
            if (showPrompt) showToast(MTP_OPEN_PROMPT, ToastTone.WARN)
            return
        }
        val gen = ++mtpGeneration
        mtpListJob?.cancel()
        resetMtpWindow()
        mtpSelected = emptySet()
        mtpListState = MtpListState.Loading
        mtpProgressiveStatus = null
        mtpListJob = scope.launch {
            fun cancelled() = gen != mtpGeneration || state.page != Page.MTP
            val folderResult = try {
                camera.listMtpFolders()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MtpFolderListResult(
                    available = false,
                    message = if (e.message?.contains("相机未连接") == true) MTP_OPEN_PROMPT
                    else "读取相机目录失败：${e.message ?: "未知错误"}",
                )
            }
            if (cancelled()) return@launch
            if (!folderResult.available) {
                val message = folderResult.message.ifBlank { MTP_OPEN_PROMPT }
                mtpListState = if (message == MTP_OPEN_PROMPT) {
                    MtpListState.Unavailable(message)
                } else {
                    MtpListState.Error(message)
                }
                if (showPrompt) showToast(message, ToastTone.WARN)
                return@launch
            }
            val folders = folderResult.folders
            val deviceName = folderResult.deviceName.ifBlank { "相机" }
            if (folders.isEmpty()) {
                mtpListState = MtpListState.Ready(emptyList(), deviceName)
                if (showPrompt) showToast(folderResult.message.ifBlank { "相机存储卡中没有可用照片" }, ToastTone.INFO)
                return@launch
            }
            var failure: String? = null
            var hadReady = false
            try {
                for ((index, folder) in folders.withIndex()) {
                    if (cancelled()) return@launch
                    if (hadReady) mtpProgressiveStatus = "正在补齐其余目录 $index/${folders.size}"
                    val result = try {
                        camera.listMtpFolderPhotos(folder.handle, fast = index > 0)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        MtpListResult(
                            available = false,
                            message = if (e.message?.contains("相机未连接") == true) MTP_OPEN_PROMPT
                            else "读取目录照片失败：${e.message ?: "未知错误"}",
                        )
                    }
                    if (cancelled()) return@launch
                    if (!result.available) {
                        failure = result.message.ifBlank { "读取目录照片失败" }
                        break
                    }
                    val current = mtpListState as? MtpListState.Ready
                    if (current == null) {
                        if (result.photos.isNotEmpty()) {
                            mtpListState = MtpListState.Ready(
                                items = result.photos.map { MtpItemUi(it) },
                                deviceName = result.deviceName.ifBlank { deviceName },
                            )
                            hadReady = true
                        }
                    } else {
                        val existing = current.items.mapTo(hashSetOf()) { it.photo.handle }
                        val fresh = result.photos.filter { it.handle !in existing }
                        if (fresh.isNotEmpty()) {
                            mtpListState = current.copy(items = current.items + fresh.map { MtpItemUi(it) })
                        }
                    }
                }
            } finally {
                if (gen == mtpGeneration) mtpProgressiveStatus = null
            }
            if (cancelled()) return@launch
            if (failure != null) {
                if (mtpListState is MtpListState.Ready) {
                    showToast(failure, ToastTone.WARN)
                } else {
                    mtpListState = if (failure == MTP_OPEN_PROMPT) {
                        MtpListState.Unavailable(failure)
                    } else {
                        MtpListState.Error(failure)
                    }
                    showToast(failure, ToastTone.WARN)
                }
                return@launch
            }
            if (mtpListState !is MtpListState.Ready) {
                mtpListState = MtpListState.Ready(emptyList(), deviceName)
                showToast("相机存储卡中没有可用照片", ToastTone.INFO)
            }
        }
    }

    fun refreshMtp() {
        loadMtpPhotos(showPrompt = true)
    }

    private fun resetMtpWindow() {
        mtpWindowToken++
        mtpWindowJob?.cancel()
        mtpWindowJob = null
        mtpWindowHandles = emptyList()
    }

    private fun pauseMtpWindowWorker() {
        mtpWindowToken++
        mtpWindowJob?.cancel()
        mtpWindowJob = null
    }

    fun updateMtpWindow(orderedHandles: List<Long>) {
        mtpWindowHandles = orderedHandles
        if (mtpImporting) return
        ensureMtpWindowWorker()
    }

    private fun nextMtpWindowItem(): MtpItemUi? {
        val ready = mtpListState as? MtpListState.Ready ?: return null
        if (ready.items.isEmpty() || mtpWindowHandles.isEmpty()) return null
        val byHandle = ready.items.associateBy { it.photo.handle }
        for (handle in mtpWindowHandles) {
            val item = byHandle[handle] ?: continue
            val needThumb = item.thumb == null && !item.thumbFailed
            if (needThumb || !item.infoLoaded) return item
        }
        return null
    }

    private fun ensureMtpWindowWorker() {
        if (mtpImporting) return
        if (mtpWindowJob?.isActive == true) return
        val camera = cameraController ?: return
        if (nextMtpWindowItem() == null) return
        val gen = mtpGeneration
        val token = ++mtpWindowToken
        mtpWindowJob = scope.launch {
            try {
                while (gen == mtpGeneration && token == mtpWindowToken && !mtpImporting) {
                    val item = nextMtpWindowItem() ?: break
                    val handle = item.photo.handle
                    val detail = try {
                        camera.mtpPhotoDetail(handle, item.photo.name)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        MtpPhotoDetail()
                    }
                    if (gen != mtpGeneration || token != mtpWindowToken) break
                    val bitmap = detail.thumbnail?.let { bytes ->
                        withContext(Dispatchers.Default) { decodeMtpThumb(bytes) }
                    }
                    if (gen != mtpGeneration || token != mtpWindowToken) break
                    val current = mtpListState as? MtpListState.Ready ?: break
                    mtpListState = current.copy(
                        items = current.items.map { ui ->
                            if (ui.photo.handle != handle) ui else ui.copy(
                                photo = detail.photo?.copy(name = ui.photo.name) ?: ui.photo,
                                thumb = ui.thumb ?: bitmap,
                                thumbFailed = ui.thumb == null && bitmap == null,
                                infoLoaded = true,
                            )
                        },
                    )
                }
            } finally {
                if (mtpWindowToken == token) mtpWindowJob = null
            }
        }
    }

    private fun decodeMtpThumb(bytes: ByteArray): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 256) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }.getOrNull()

    fun toggleMtpSelection(handle: Long) {
        if (mtpImporting) return
        mtpSelected = if (handle in mtpSelected) mtpSelected - handle else mtpSelected + handle
    }

    fun toggleMtpSelectAll() {
        if (mtpImporting) return
        val items = (mtpListState as? MtpListState.Ready)?.items ?: return
        val handles = items.mapTo(linkedSetOf()) { it.photo.handle }
        if (handles.isEmpty()) return
        mtpSelected = if (mtpSelected.containsAll(handles)) emptySet() else handles
    }

    fun importSelectedMtpPhotos() {
        val ctx = context ?: return
        val camera = cameraController ?: return
        if (mtpImporting) return
        val project = Selectors.currentProject(state) ?: run {
            showToast("未找到目标项目", ToastTone.WARN)
            return
        }
        val ready = mtpListState as? MtpListState.Ready ?: return
        val selected = ready.items.map { it.photo }.filter { it.handle in mtpSelected }
        if (selected.isEmpty()) {
            showToast("请先选择要导入的照片", ToastTone.WARN)
            return
        }
        mtpImporting = true
        mtpListJob?.cancel()
        mtpListJob = null
        mtpProgressiveStatus = null
        pauseMtpWindowWorker()
        mtpImportProgress = MtpImportProgress(0, selected.size, selected.first().name)
        val gen = mtpGeneration
        scope.launch {
            var imported = 0
            var failedCount = 0
            var lastError = ""
            try {
                camera.clearMtpStaging()
                for ((index, photo) in selected.withIndex()) {
                    if (gen != mtpGeneration || state.page != Page.MTP) break
                    if (!state.camera.connected) {
                        lastError = MTP_OPEN_PROMPT
                        break
                    }
                    mtpImportProgress = MtpImportProgress(index, selected.size, photo.name)
                    val downloaded = try {
                        camera.downloadMtpPhoto(photo)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        MtpDownloadResult(false, "下载失败：${e.message ?: "未知错误"}")
                    }
                    val file = downloaded.file
                    if (!downloaded.ok || file == null) {
                        failedCount++
                        lastError = downloaded.message.ifBlank { "下载失败" }
                        if (lastError == MTP_OPEN_PROMPT) break
                        continue
                    }
                    val count = withContext(Dispatchers.IO) {
                        runCatching { PhotoLibrary.importCapturedPhotos(ctx, project.name, listOf(file)) }
                            .getOrNull()?.size ?: 0
                    }
                    if (count > 0) {
                        imported += count
                        mtpSelected = mtpSelected - photo.handle
                    } else {
                        failedCount++
                        lastError = "照片写入项目失败，原片保留在拍摄暂存目录"
                    }
                    mtpImportProgress = MtpImportProgress(index + 1, selected.size, photo.name)
                }
            } finally {
                withContext(NonCancellable) {
                    camera.clearMtpStaging()
                    mtpImporting = false
                    mtpImportProgress = null
                }
                ensureMtpWindowWorker()
            }
            if (imported > 0) refreshLibrary()
            when {
                imported > 0 && failedCount == 0 ->
                    showToast("已导入 $imported 张到「${project.name}」", ToastTone.OK)
                imported > 0 ->
                    showToast("已导入 $imported 张到「${project.name}」，$failedCount 张失败", ToastTone.WARN)
                lastError == MTP_OPEN_PROMPT -> showToast(MTP_OPEN_PROMPT, ToastTone.WARN)
                else -> showToast(
                    "导入失败：${lastError.ifBlank { "相机未返回完整照片" }}",
                    ToastTone.WARN,
                )
            }
        }
    }

    fun closeMtpGallery() {
        if (mtpImporting) {
            showToast("正在导入相机照片，请稍候", ToastTone.WARN)
            return
        }
        mtpGeneration++
        mtpListJob?.cancel()
        mtpListJob = null
        resetMtpWindow()
        mtpSelected = emptySet()
        mtpImportProgress = null
        mtpListState = MtpListState.Idle
        mtpProgressiveStatus = null
        dispatch(Action.BackFromMtp)
    }

    fun applyScene(sceneId: String?) {
        val camera = cameraController
        val scene = sceneId?.let(::sceneById)
        if (sceneId != null && scene == null) return
        if (sceneId == null && state.ui.sceneId == null) {
            state = Reducer.reduce(state, Action.SetScene(null))
            return
        }
        if (camera == null || !state.camera.connected) {
            if (sceneId == null) {
                state = Reducer.reduce(state, Action.SetScene(null))
                showToast("相机未连接，已退出场景，未改动相机参数", ToastTone.INFO)
            } else {
                showToast("请先连接相机", ToastTone.WARN)
            }
            return
        }
        if (camera.applyingScene) return
        if (camera.capturing) {
            showToast("拍摄中不能切换场景", ToastTone.WARN)
            return
        }
        scope.launch {
            if (scene != null) {
                val result = camera.applyScene(scene.settings)
                if (result.ok) {
                    state = Reducer.reduce(state, Action.SetScene(scene.id))
                    val detail = result.message.ifBlank { "${scene.shutter} · ${scene.aperture} · ${scene.iso}" }
                    showToast(
                        "已应用「${scene.label}」：$detail",
                        if (result.complete) ToastTone.OK else ToastTone.WARN,
                    )
                } else {
                    showToast("应用「${scene.label}」失败：${result.message}", ToastTone.WARN)
                }
            } else {
                val result = camera.restoreScene()
                if (result.ok) {
                    state = Reducer.reduce(state, Action.SetScene(null))
                    showToast(result.message.ifBlank { "已恢复标准" }, ToastTone.OK)
                } else {
                    showToast("恢复标准失败：${result.message}", ToastTone.WARN)
                }
            }
        }
    }

    fun capturePhoto() {
        val camera = cameraController ?: return
        if (!state.camera.connected) {
            showToast("相机未连接，无法拍摄", ToastTone.WARN)
            return
        }
        val snapshot = if (!camera.waitingForNextFrame && !camera.capturing && !camera.applyingScene) {
            snapshotCaptureRecipe().also { pendingCaptureRecipe = it }
        } else {
            null
        }
        camera.capture { snapshot?.let(::clearCaptureRecipe) }
    }

    fun setCameraLiveView(enabled: Boolean) {
        cameraController?.setLiveView(enabled)
    }

    fun setLiveMonitor(settings: LiveMonitorSettings) {
        dispatch(Action.SetLiveMonitor(settings))
        cameraController?.setLiveMonitor(state.ui.liveMonitor)
    }

    fun importPoseImages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        importPosePack(imageTotal = uris.size) {
            importImages(uris) { poseImagesSaved = it }
        }
    }

    fun importPoseZpposeFiles(uris: List<Uri>) {
        val resolver = context?.contentResolver ?: return
        val packStore = posePackStore ?: return
        if (uris.isEmpty() || poseImporting || poseDeleting) return
        poseImportSummary = null
        poseImageTotal = 0
        poseImporting = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    importResourceBatch(uris, resolver::resourceDisplayName) { uri, name ->
                        if (packStore.importZppose(uri, name).getOrThrow().alreadyInstalled) ResourceInstall.DUPLICATE
                        else ResourceInstall.INSTALLED
                    }
                }
                poseImportSummary = result
                posePacks = withContext(Dispatchers.IO) { packStore.packs() }
                showToast("姿势包导入 · ${result.text}", if (result.failed == 0) ToastTone.OK else ToastTone.WARN)
            } finally {
                poseImporting = false
            }
        }
    }

    private fun importPosePack(
        imageTotal: Int = 0,
        install: suspend PosePackStore.() -> Result<PosePackStore.InstallResult>,
    ) {
        val packStore = posePackStore ?: return
        if (poseImporting || poseDeleting) return
        poseImportSummary = null
        poseImageTotal = imageTotal
        poseImagesSaved = 0
        poseImporting = true
        scope.launch {
            try {
                val result = packStore.install().getOrThrow()
                posePacks = withContext(Dispatchers.IO) { packStore.packs() }
                val message = if (result.alreadyInstalled) "姿势包已存在" else "已导入姿势包"
                showToast("$message「${result.pack.name}」：${result.pack.views.size} 个视角", ToastTone.OK)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                showToast("姿势包导入失败：${error.message ?: "文件无效"}", ToastTone.WARN)
            } finally {
                poseImporting = false
            }
        }
    }

    fun deletePosePack(packId: String, viewId: String? = null) {
        val packStore = posePackStore ?: return
        if (poseImporting || poseDeleting) return
        poseDeleting = true
        scope.launch {
            try {
                val deleted = withContext(Dispatchers.IO) { if (viewId == null) packStore.delete(packId) else packStore.deleteView(packId, viewId) }
                if (deleted) {
                    posePacks = withContext(Dispatchers.IO) { packStore.packs() }
                    if (state.ui.poseOverlay.packId == packId && (viewId == null || state.ui.poseOverlay.viewId == viewId)) {
                        clearPoseSelection()
                    }
                }
                showToast(if (deleted) "已删除姿势资源" else "删除姿势资源失败", if (deleted) ToastTone.OK else ToastTone.WARN)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                showToast("删除姿势包失败：${error.message ?: "无法写入索引"}", ToastTone.WARN)
            } finally {
                poseDeleting = false
            }
        }
    }

    fun selectPoseView(packId: String, viewId: String) {
        val current = state.ui.poseOverlay
        if (current.packId != packId || current.viewId != viewId) {
            dispatch(Action.SetPoseOverlay(current.withPose(packId, viewId)))
        }
    }

    fun clearPoseSelection() {
        dispatch(Action.SetPoseOverlay(state.ui.poseOverlay.withPose(null, null)))
    }

    private fun importCameraPhotos(files: List<File>) {
        if (files.isEmpty()) return
        val ctx = context ?: return
        val captureRecipe = pendingCaptureRecipe ?: when (state.page) {
            Page.EDITOR, Page.LIVE -> snapshotCaptureRecipe()
            else -> CaptureRecipe(liveLook, null)
        }
        clearCaptureRecipe(captureRecipe)
        val project = Selectors.currentProject(state)
        if (project == null) {
            showToast("未打开项目，${files.size} 张拍摄照片暂存在应用目录", ToastTone.WARN)
            return
        }
        scope.launch {
            val captures = withContext(Dispatchers.IO) {
                runCatching { PhotoLibrary.importCapturedPhotos(ctx, project.name, files) }
                    .getOrNull().orEmpty()
            }
            if (captures.isNotEmpty()) {
                val recipeApplied = applyCaptureRecipe(project.id, captures, captureRecipe)
                pendingSelectPhotoId = captures.lastOrNull()?.photoId
                if (captures.size < files.size) {
                    showToast("已导入 ${captures.size} 张，未导入的原片仍在暂存目录", ToastTone.WARN)
                } else showToast(
                    if (recipeApplied && captureRecipe.editorStyle != null) {
                        "已导入 ${captures.size} 张拍摄照片并沿用上一张的调色"
                    } else if (recipeApplied) {
                        "已导入 ${captures.size} 张拍摄照片到「${project.name}」并写入取景配方"
                    } else {
                        "已导入 ${captures.size} 张拍摄照片到「${project.name}」"
                    },
                    ToastTone.OK,
                )
                refreshLibrary()
            } else {
                showToast("拍摄照片导入项目失败", ToastTone.WARN)
            }
        }
    }

    private fun photoFromImport(projectId: String, capture: PhotoLibrary.ImportedCapture): Photo {
        val file = File(capture.photoId)
        return Photo(
            id = capture.photoId,
            projectId = projectId,
            name = capture.displayName,
            src = capture.photoId,
            createdAt = file.lastModified().takeIf { it > 0L } ?: System.currentTimeMillis(),
            sizeBytes = file.length(),
        )
    }

    private suspend fun applyCaptureRecipe(
        projectId: String,
        captures: List<PhotoLibrary.ImportedCapture>,
        captureRecipe: CaptureRecipe,
    ): Boolean {
        if (captures.isEmpty()) return false
        val repo = repository ?: return false
        val editorStyle = captureRecipe.editorStyle?.let { recipe ->
            withContext(Dispatchers.Default) { runCatching { RecipeCodec.toDocument(recipe) } }
                .getOrElse {
                    showToast("已导入原片，未能读取上一张的调色", ToastTone.WARN)
                    return false
                }
        }
        val look = captureRecipe.look?.let { look ->
            val available = withContext(Dispatchers.IO) {
                runCatching {
                    when (look.source) {
                        LiveLookSource.BUILTIN_FILTER -> {
                            val filterId = look.filterId ?: error("缺少内置滤镜 ID")
                            checkNotNull(builtinFilters?.entries()?.firstOrNull { it.id == filterId }) { "内置滤镜不存在" }
                            builtinFilters?.find(look.asset.versionId, look.asset.contentHash)
                                ?: error("内置滤镜资产缺失")
                        }
                        LiveLookSource.USER_LUT ->
                            lutLibrary?.find(look.asset.versionId, look.asset.contentHash)
                                ?: error("用户 LUT 已删除或缺失")
                    }
                }
            }
            available.onFailure { error ->
                showToast("未套用实时滤镜：${error.message ?: "LUT 缺失"}", ToastTone.WARN)
            }
            look.takeIf { available.isSuccess }
        }
        val aspect = captureRecipe.aspectMask
        if (editorStyle == null && look == null && aspect == null) return false
        var applied = 0
        for (capture in captures) {
            val photo = photoFromImport(projectId, capture)
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val file = File(photo.src)
                    check(file.isFile) { "找不到回传原片" }
                    val base = repo.load(photo) ?: Recipe()
                    val withLook = when {
                        editorStyle != null -> applyEditorStyle(base, editorStyle)
                        look != null -> applyLiveLook(base, look)
                        else -> base
                    }
                    val crop = aspect?.let {
                        PhotoLibrary.dimensionsOf(file, photo.isRaw)?.let { (width, height) ->
                            if (base.rotation % 180 == 0) captureCropFromMask(width, height, it)
                            else captureCropFromMask(height, width, it)
                        }
                    }
                    check(editorStyle != null || look != null || crop != null) { "无法读取原片尺寸" }
                    val recipe = if (crop == null) withLook else withLook.copy(crop = crop)
                    repo.save(photo.copy(recipe = recipe), recipe)
                    recipe to (aspect != null && crop == null)
                }
            }
            result.onSuccess { (recipe, cropMissing) ->
                applied++
                if (cropMissing) showToast("「${capture.displayName}」已套用滤镜，未能读取原片尺寸以设置画幅", ToastTone.WARN)
                val current = state.photos.firstOrNull { it.id == photo.id }
                if (current != null && current.recipe != recipe) {
                    dispatch(Action.ApplyRecipe(current.id, recipe, current.recipe))
                }
            }.onFailure { error ->
                reportFailure("写入拍摄配方", error)
                Log.w("Store", "apply capture recipe failed: ${error.javaClass.simpleName}")
                val message = if (error is ProjectSyncPending) "拍摄配方已保存到本机，项目同步待重试"
                    else "写入拍摄配方失败：${error.message ?: "未知错误"}"
                    showToast("「${capture.displayName}」$message", ToastTone.WARN)
            }
        }
        return applied > 0
    }


    fun updateSafeShutterEnabled(enabled: Boolean) {
        safeShutterEnabled = enabled
        shutterPrefs?.edit()?.putBoolean("enabled", enabled)?.apply()
    }

    fun updateSafeShutterPolicy(policy: SafeShutterPolicy) {
        val clean = policy.sanitized()
        if (clean == safeShutterPolicy) return
        safeShutterPolicy = clean
        shutterPrefs?.edit()
            ?.putFloat("cropFactor", clean.cropFactor)
            ?.putFloat("stabilizationStops", clean.stabilizationStops)
            ?.putFloat("toleranceStops", clean.toleranceStops)
            ?.putInt("manualFocalLengthMm", clean.manualFocalLengthMm ?: 0)
            ?.apply()
    }

    fun importLinkedPhotos(project: com.photobridge.app.prototype.domain.Project, uris: List<Uri>) {
        if (uris.isEmpty()) return
        val ctx = context ?: return
        scope.launch {
            val added =
                withContext(Dispatchers.IO) {
                    runCatching { PhotoLinks.add(ctx, project.name, uris) }.getOrNull()
                }
            if (added == null) {
                showToast("照片链接保存失败，请检查存储空间后重试", ToastTone.WARN)
            } else if (added > 0) {
                showToast("已链接 $added 张本机照片到「${project.name}」", ToastTone.OK)
                refreshLibrary()
            } else {
                showToast("没有新增照片（可能已在项目中）", ToastTone.INFO)
            }
        }
    }

    fun dismissModal() {
        modal = null
        pendingAction = null
    }

    fun showToast(text: String, tone: ToastTone = ToastTone.INFO) {
        toast = ToastMsg(text, tone)
        toastJob?.cancel()
        toastJob = scope.launch {
            delay(2800)
            toast = null
        }
    }

    fun close() {
        libraryJob?.cancel()
        focalJob?.cancel()
        clearCurvePreview()
        portraitJob?.cancel()
        editorFilterJob?.cancel()
        liveLookSelectionJob?.cancel()
        liveLookJob?.cancel()
        enginePreview.close()
        comparePreview.close()
        cameraController?.close()
    }

    private fun previewMaxSide(): Int {
        val ui = state.ui
        return when (ui.previewRes) {
            "1280" -> 1280
            "1920" -> 1920
            "2560" -> 2560
            "3840" -> 3840
            "full" -> 0
            "custom" -> ui.previewCustomEdge ?: RecipeCodec.PREVIEW_MAX_SIDE
            else -> RecipeCodec.PREVIEW_MAX_SIDE
        }
    }

    private fun clearCurvePreview() {
        curveWakeup?.cancel()
        curveWakeup = null
        curvePreviews.reset()
    }

    private fun drainCurvePreview() {
        val wait = curvePreviews.poll(android.os.SystemClock.uptimeMillis(), previewRendering) ?: return
        if (wait == 0L) {
            schedulePreview(fromCurve = true)
        } else if (curveWakeup == null) {
            curveWakeup = scope.launch {
                delay(wait)
                curveWakeup = null
                drainCurvePreview()
            }
        }
    }

    private fun schedulePreview(fromCurve: Boolean = false) {
        if (!fromCurve) clearCurvePreview()
        val photo = Selectors.currentPhoto(state)
        if (photo == null) {
            previewPhotoId = null
            previewSignature = null
            previewFrame = null
            previewRendering = false
            previewError = null
            comparePhotoId = null
            compareSignature = null
            compareFrame = null
            compareRendering = false
            return
        }
        if (photo.id != previewPhotoId) {
            previewPhotoId = photo.id
            previewSignature = null
            previewFrame = null
            previewError = null
            comparePhotoId = null
            compareSignature = null
            compareFrame = null
            compareRendering = false
        }
        val ui = state.ui
        val cropped = ui.crop.active
        val viewport =
            if (cropped) {
                RecipeCodec.committedViewport(photo.recipe).uncropped()
            } else {
                null
            }
        val document = RecipeCodec.toDocument(photo.recipe, viewport)
        val portrait = RecipeCodec.hasEnabledPortrait(document)
        val maxSide = if (portrait) RecipeCodec.PORTRAIT_MAX_SIDE else previewMaxSide()

        val linkedSource = if (photo.linked) context?.let { PhotoLinks.cached(it, photo) } else null
        if (photo.linked && linkedSource == null) {
            val waiting = "${photo.id}|${document.hash}|$maxSide|materialize"
            if (waiting == previewSignature && previewRendering) return
            previewSignature = waiting
            previewRendering = true
            previewError = null
            val ctx = context ?: return
            scope.launch {
                val file = withContext(Dispatchers.IO) { PhotoLinks.materialize(ctx, photo) }
                if (photo.id == previewPhotoId && previewSignature == waiting) {
                    if (file == null) {
                        previewRendering = false
                        previewError = "无法读取链接的照片"
                        reportFailure("读取链接照片", java.io.IOException())
                    } else {
                        previewSignature = null
                        schedulePreview()
                    }
                }
            }
            return
        }
        val source = linkedSource ?: File(photo.src)

        val hash =
            if (portrait) {
                cachedSha256(source)
            } else {
                null
            }
        if (portrait && hash == null) {
            val waiting = "${photo.id}|${document.hash}|$maxSide|hash"
            if (waiting == previewSignature && previewHashJob?.isActive == true) return
            previewSignature = waiting
            previewRendering = true
            previewError = null
            previewHashJob?.cancel()
            previewHashJob = scope.launch {
                val computed = withContext(Dispatchers.IO) { runCatching { fileSha256(source) } }
                if (photo.id != previewPhotoId || previewSignature != waiting) return@launch
                val failure = computed.exceptionOrNull()
                if (failure != null) {
                    previewRendering = false
                    previewError = "无法读取原片内容"
                    reportFailure("读取原片", failure)
                } else {
                    previewSignature = null
                    schedulePreview()
                }
            }
            return
        }

        val revision =
            when {
                portrait -> "sha256:$hash"
                photo.linked -> "link:${photo.createdAt}:${photo.sizeBytes}"
                else -> "fs:${photo.createdAt}:${photo.sizeBytes}"
            }
        val signature =
            "${photo.id}|${photo.createdAt}|${photo.sizeBytes}|${document.hash}|$maxSide|$revision"

        if (signature == previewSignature &&
            (previewRendering || previewFrame != null || previewError != null)
        ) {
            return
        }
        previewSignature = signature
        previewRendering = true
        previewError = null
        enginePreview.submit(
            EnginePreview.PreviewJob(
                photoId = photo.id,
                signature = signature,
                source = source,
                sourceRevision = revision,
                recipe = document,
                maxSide = maxSide,
                raw = photo.isRaw,
            ),
        )
    }

    private fun scheduleCompare() {
        if (!state.ui.compare) return
        val photo = Selectors.currentPhoto(state) ?: return
        if (photo.id != comparePhotoId) {
            comparePhotoId = photo.id
            compareSignature = null
            compareFrame = null
            compareRendering = false
        }
        val document = RecipeCodec.toDocument(photo.recipe)
        val maxSide =
            if (RecipeCodec.hasEnabledPortrait(document)) RecipeCodec.PORTRAIT_MAX_SIDE else previewMaxSide()

        val linkedSource = if (photo.linked) context?.let { PhotoLinks.cached(it, photo) } else null
        if (photo.linked && linkedSource == null) {
            val waiting = "${photo.id}|$maxSide|materialize"
            if (waiting == compareSignature) return
            compareSignature = waiting
            compareRendering = true
            val ctx = context ?: return
            scope.launch {
                val file = withContext(Dispatchers.IO) { PhotoLinks.materialize(ctx, photo) }
                if (photo.id == comparePhotoId) {
                    if (file == null) {
                        compareRendering = false
                        compareSignature = null
                    } else {
                        compareSignature = null
                        scheduleCompare()
                    }
                }
            }
            return
        }
        val source = linkedSource ?: File(photo.src)
        val revision =
            if (photo.linked) {
                "link:${photo.createdAt}:${photo.sizeBytes}"
            } else {
                "fs:${photo.createdAt}:${photo.sizeBytes}"
            }
        val signature = "${photo.id}|${photo.createdAt}|${photo.sizeBytes}|compare|$maxSide|$revision"
        if (signature == compareSignature && (compareRendering || compareFrame != null)) return
        compareSignature = signature
        compareRendering = true
        comparePreview.submit(
            EnginePreview.PreviewJob(
                photoId = photo.id,
                signature = signature,
                source = source,
                sourceRevision = revision,
                recipe = RecipeDocument.empty(),
                maxSide = maxSide,
                raw = photo.isRaw,
            ),
        )
    }

    private fun rebuildRecipe(photo: Photo) {
        val previous = saveJobs.remove(photo.id)
        previous?.cancel()
        rebuilding.add(photo.id)
        saveJobs[photo.id] = scope.launch {
            previous?.join()
            val failure = withContext(Dispatchers.IO) {
                runCatching { repository?.rebuild(photo) }.exceptionOrNull()
            }
            rebuilding.remove(photo.id)
            saveJobs.remove(photo.id)
            if (failure != null) {
                reportFailure("重建照片配方", failure)
                showToast(if (failure is ProjectSyncPending) "已在本机重置，项目同步待重试" else "重建照片配方失败，请检查存储权限", ToastTone.WARN)
            }
            val current = state.photos.firstOrNull { it.id == photo.id } ?: return@launch
            if (current.recipe == Recipe()) {
                state = Reducer.reduce(state, Action.SetSave(photo.id, if (failure == null) SaveStatus.SAVED else SaveStatus.FAILED))
            } else {
                scheduleAutoSave()
            }
        }
    }

    private fun scheduleAutoSave() {
        state.photos.forEach { photo ->
            if (photo.save != SaveStatus.SAVING || photo.id in rebuilding) return@forEach
            saveJobs[photo.id]?.cancel()
            saveJobs[photo.id] = scope.launch {
                delay(600)
                val current = state.photos.firstOrNull { it.id == photo.id } ?: return@launch
                if (current.save != SaveStatus.SAVING) return@launch
                val failure = withContext(Dispatchers.IO) {
                    runCatching { repository?.save(current, current.recipe) }.exceptionOrNull()
                }
                if (failure != null) reportFailure("保存照片配方", failure)
                val ok = failure == null
                saveJobs.remove(photo.id)
                state = Reducer.reduce(state, Action.SetSave(photo.id, if (ok) SaveStatus.SAVED else SaveStatus.FAILED))
                if (!ok) {
                    val reason = if (failure is ProjectSyncPending) "已保存到本机，项目同步待重试" else "保存配方失败"
                    showToast("$reason：${current.name}", ToastTone.WARN)
                }
            }
        }
    }

    private fun renderErrorText(error: Throwable): String {
        val code = (error as? RenderLimit)?.code
        return when (code) {
            null -> "预览失败：${error.message ?: error.javaClass.simpleName}"
            "PORTRAIT_ANALYSIS_STALE" -> "人像分析已过期：原片、显影或算法变化后请重新分析"
            "WARP_GEOMETRY_MISMATCH" -> "塑形网格与当前基准不一致，请重新分析"
            "ASSET_MISSING_OR_INVALID" -> "人像分析资产缺失或损坏，请重新分析"
            "RECIPE_SOURCE_MISMATCH" -> "人像分析与当前原片不一致，请重新分析"
            "RECIPE_UNSUPPORTED" -> "当前配方包含不支持的 RAW 显影节点"
            "MEMORY_BUDGET_EXCEEDED" -> "内存不足：请降低预览分辨率或关闭部分效果"
            else -> "预览失败 [$code]：${error.message.orEmpty()}"
        }
    }

    private fun materializeSource(
        ctx: Context,
        photo: Photo,
    ): File? =
        if (photo.linked) {
            PhotoLinks.materialize(ctx, photo)
        } else {
            File(photo.src).takeIf { it.isFile }
        }

    private fun statKey(file: File) = "${file.absolutePath}:${file.length()}:${file.lastModified()}"

    private fun cachedSha256(file: File): String? = synchronized(sourceHashes) { sourceHashes[statKey(file)] }

    private fun fileSha256(file: File): String {
        val key = statKey(file)
        synchronized(sourceHashes) { sourceHashes[key] }?.let { return it }
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(16384)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        synchronized(sourceHashes) { sourceHashes[key] = hash }
        return hash
    }
}
