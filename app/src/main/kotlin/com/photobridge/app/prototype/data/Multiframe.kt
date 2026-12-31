package com.photobridge.app.prototype.data

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import androidx.exifinterface.media.ExifInterface
import com.photobridge.stitch.RegionPixels
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.StatFs
import com.photobridge.app.prototype.domain.Photo
import com.photobridge.app.prototype.domain.Project
import com.photobridge.stitch.AstroBlend
import com.photobridge.stitch.ExposureBlend
import com.photobridge.stitch.StitchConfig
import com.photobridge.stitch.StitchFileSession
import com.photobridge.stitch.StitchException
import com.photobridge.stitch.StitchMode
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

internal class MultiframeBudget(
    val inputFramePixels: Long,
    val scratchBytes: Long,
) {
    fun inputBytes(pixels: Long) = pixels * 4
    fun outputPixelsAfter(inputPixels: Long) = (scratchBytes - inputBytes(inputPixels)).coerceAtLeast(0) / 9
}

internal fun multiframeBudget(context: Context): MultiframeBudget {
    val runtime = Runtime.getRuntime()
    val heapAvailable = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
    val memory = ActivityManager.MemoryInfo()
    context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
    val nativeAvailable = (memory.availMem - memory.threshold).coerceAtLeast(0L)
    val framePixels = minOf(heapAvailable / 6, nativeAvailable / 16, Int.MAX_VALUE.toLong()).coerceAtLeast(0)
    val disk = StatFs(context.cacheDir.absolutePath).availableBytes
    val workingDisk = (disk - 128L * 1024 * 1024).coerceAtLeast(0)
    return MultiframeBudget(framePixels, workingDisk)
}

internal enum class CaptureField(
    val label: String, val initial: String, val minimum: Double, val maximum: Double, val integer: Boolean = false,
) {
    INTERVAL("拍摄间隔（秒）", "1", 0.0, 3600.0),
    OVERLAP("目标重叠率（%）", "35", 10.0, 90.0, true),
    EXPOSURE_STEP("曝光包围步长（EV）", "1", 0.1, 5.0),
    FOCUS_STEP("中心前后各偏移的镜头位置单位", "1", 1.0, 7.0, true),
    EXPOSURE_TIME("单张曝光时间（秒）", "1", 0.001, 60.0),
    ISO("ISO", "400", 25.0, 409600.0, true);

    val choices: List<Double>
        get() = when (this) {
            INTERVAL -> listOf(0.0, 0.25, 0.5, 1.0, 2.0, 3.0, 5.0, 10.0, 15.0, 30.0, 60.0, 120.0, 300.0, 600.0, 1800.0, 3600.0)
            OVERLAP -> (10..90 step 5).map(Int::toDouble)
            EXPOSURE_STEP -> (1..50).map { it / 10.0 }
            FOCUS_STEP -> (1..7).map(Int::toDouble)
            EXPOSURE_TIME -> listOf(0.001, 0.002, 0.004, 0.008, 0.01, 0.02, 0.04, 0.05, 0.1, 0.125, 0.2, 0.25,
                0.3, 0.5, 0.6, 0.8, 1.0, 1.3, 1.6, 2.0, 2.5, 3.2, 4.0, 5.0, 6.0, 8.0, 10.0,
                13.0, 15.0, 20.0, 25.0, 30.0, 45.0, 60.0)
            ISO -> listOf(25, 50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800, 1000, 1250,
                1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000, 10000, 12800, 16000, 20000, 25600,
                32000, 40000, 51200, 64000, 80000, 102400, 204800, 409600).map(Int::toDouble)
        }

    fun accepts(text: String): Boolean {
        val value = text.toDoubleOrNull() ?: return false
        return value in minimum..maximum && (!integer || value == value.toLong().toDouble())
    }
}

internal enum class FocusSweep(val label: String) {
    NEAR_TO_FAR("由近到远"),
    FAR_TO_NEAR("由远到近"),
}

internal enum class MultiframeMode(
    val label: String,
    val native: StitchMode?,
    val captureFields: List<CaptureField>,
) {
    PANORAMA("全景拼接", StitchMode.PANORAMA, listOf(CaptureField.OVERLAP)),
    EXPOSURE("曝光包围", StitchMode.MULTI_EXPOSURE, listOf(CaptureField.EXPOSURE_STEP)),
    DOUBLE_EXPOSURE("双重曝光", null, emptyList()),
    FOCUS("景深合成", StitchMode.FOCUS_STACK, listOf(CaptureField.FOCUS_STEP)),
    PIXEL_SHIFT("像素位移", StitchMode.PIXEL_SHIFT, emptyList()),
    LUNAR("月亮堆栈", StitchMode.LUNAR_STACK, listOf(CaptureField.EXPOSURE_TIME, CaptureField.ISO)),
    STARS("星空堆栈", StitchMode.STAR_STACK, listOf(CaptureField.EXPOSURE_TIME, CaptureField.ISO));

    val isAstronomy get() = native?.isAstronomy == true
    val supportsUnlimitedCapture get() = this == PANORAMA || isAstronomy
    val autoComposeInLive get() = this == PANORAMA || this == EXPOSURE || this == FOCUS
    val minFrames get() = if (this == FOCUS) 3 else 2
    val maxFrames get() = when {
        isAstronomy -> 64
        this == FOCUS -> 15
        this == DOUBLE_EXPOSURE -> 2
        else -> 8
    }

    val blendChoices: List<ExposureBlend>
        get() = when (this) {
            EXPOSURE -> listOf(ExposureBlend.AVERAGE, ExposureBlend.LIGHTEN)
            DOUBLE_EXPOSURE -> ExposureBlend.entries
            else -> emptyList()
        }

    fun defaultBlend(): ExposureBlend = if (this == DOUBLE_EXPOSURE) ExposureBlend.SCREEN else ExposureBlend.AVERAGE

    fun normalizeOptions(saved: MultiframeOptions?): MultiframeOptions {
        if (blendChoices.isEmpty()) return saved ?: MultiframeOptions()
        val base = saved ?: MultiframeOptions()
        val blend = if (saved == null) defaultBlend()
        else base.exposureBlend.takeIf { it in blendChoices } ?: defaultBlend()
        return base.copy(exposureBlend = blend)
    }
}

internal fun exposureBlendLabel(blend: ExposureBlend): String = when (blend) {
    ExposureBlend.AVERAGE -> "平均"
    ExposureBlend.LIGHTEN -> "变亮"
    ExposureBlend.SCREEN -> "滤色"
    ExposureBlend.WEIGHTED_65_35 -> "主图 65% + 叠加 35%"
    ExposureBlend.MULTIPLY -> "正片叠底"
}

internal data class MultiframeOptions(
    val workingLongEdge: Int = 1536,
    val featherMinPx: Double = 6.0,
    val exposureBlend: ExposureBlend = ExposureBlend.AVERAGE,
    val astroBlend: AstroBlend = AstroBlend.SIGMA_CLIP,
) {
    fun config(mode: MultiframeMode, outputPixels: Long) = StitchConfig(
        workingLongEdge = workingLongEdge,
        maxFrames = mode.maxFrames,
        maxOutputPixels = outputPixels,
        featherMinPx = featherMinPx,
        mode = requireNotNull(mode.native) { "${mode.label}不在离线合成工具中提供" },
        exposureBlend = exposureBlend,
        astroBlend = astroBlend,
        requireGpu = mode != MultiframeMode.PANORAMA,
    )
}

internal data class MultiframeCapturePlan(
    val mode: MultiframeMode,
    val frameCount: Int?,
    val fields: Map<CaptureField, Double>,
    val sweep: String,
    val options: MultiframeOptions,
    val focusSweep: FocusSweep = FocusSweep.NEAR_TO_FAR,
)

internal fun readMultiframeCapturePlan(context: Context): MultiframeCapturePlan? {
    val prefs = context.getSharedPreferences("multiframe_capture", Context.MODE_PRIVATE)
    val mode = MultiframeMode.entries.firstOrNull { it.name == prefs.getString("mode", null) }
        ?.takeUnless { it == MultiframeMode.PIXEL_SHIFT } ?: return null
    val savedBlend = ExposureBlend.entries.firstOrNull { it.name == prefs.getString("exposureBlend", null) }
    val options = mode.normalizeOptions(
        MultiframeOptions(
            workingLongEdge = prefs.getInt("workingEdge", 1536),
            featherMinPx = prefs.getFloat("feather", 6f).toDouble(),
            exposureBlend = savedBlend ?: ExposureBlend.AVERAGE,
            astroBlend = AstroBlend.entries.firstOrNull { it.name == prefs.getString("astroBlend", null) }
                ?: AstroBlend.SIGMA_CLIP,
        ),
    )
    val fields = (mode.captureFields + CaptureField.INTERVAL).associateWith { field ->
        prefs.getString("field.${field.name}", null)?.takeIf(field::accepts)?.toDouble() ?: field.initial.toDouble()
    }
    val frameCount = prefs.getInt("frameCount", 3)
    val focusSweep = FocusSweep.entries.firstOrNull { it.name == prefs.getString("focusSweep", null) }
        ?: FocusSweep.NEAR_TO_FAR
    return MultiframeCapturePlan(
        mode, when {
            frameCount == 0 && mode.supportsUnlimitedCapture -> null
            else -> frameCount.coerceIn(mode.minFrames, mode.maxFrames)
        },
        fields, if (mode == MultiframeMode.PANORAMA) prefs.getString("sweep", "").orEmpty() else "", options,
        focusSweep = if (mode == MultiframeMode.FOCUS) focusSweep else FocusSweep.NEAR_TO_FAR,
    )
}

internal fun writeMultiframeCapturePlan(context: Context, plan: MultiframeCapturePlan) {
    val editor = context.getSharedPreferences("multiframe_capture", Context.MODE_PRIVATE).edit().clear()
        .putString("mode", plan.mode.name)
        .putInt("frameCount", plan.frameCount ?: 0)
        .putString("sweep", plan.sweep)
        .putInt("workingEdge", plan.options.workingLongEdge)
        .putFloat("feather", plan.options.featherMinPx.toFloat())
        .putString("exposureBlend", plan.options.exposureBlend.name)
        .putString("astroBlend", plan.options.astroBlend.name)
        .putString("focusSweep", plan.focusSweep.name)
    plan.fields.forEach { (field, value) -> editor.putString("field.${field.name}", value.toString()) }
    editor.apply()
}

internal data class MultiframeInputSize(val pixels: Long?)

internal fun multiframeSource(context: Context, photo: Photo): ImageDecoder.Source =
    if (photo.linked || photo.src.startsWith("content://")) {
        ImageDecoder.createSource(context.contentResolver, Uri.parse(photo.src))
    } else {
        ImageDecoder.createSource(File(photo.src))
    }

internal fun probeMultiframeInput(context: Context, photo: Photo): MultiframeInputSize {
    var pixels = 0L
    return try {
        ImageDecoder.decodeBitmap(multiframeSource(context, photo)) { decoder, info, _ ->
            pixels = info.size.width.toLong() * info.size.height
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(1, 1)
        }.recycle()
        MultiframeInputSize(pixels.takeIf { it > 0 })
    } catch (_: Exception) {
        MultiframeInputSize(null)
    }
}

internal fun sonyScratch(count: Int) = count * 9600L * 6376 * 2 + (if (count > 4) 4 else 1) * 9504L * 6336 * 7

private suspend fun composeMultiframe(
    context: Context,
    mode: MultiframeMode,
    photos: List<Photo>,
    options: MultiframeOptions,
    output: File,
) = withContext(Dispatchers.IO) {
    require(mode != MultiframeMode.DOUBLE_EXPOSURE) { "双重曝光在手动拍摄两张后自动合成，不在离线工具中提供" }
    if (mode == MultiframeMode.PIXEL_SHIFT && photos.any { it.name.endsWith(".arw", true) }) {
        require(photos.size in listOf(4, 16) && photos.all { it.name.endsWith(".arw", true) && !it.linked }) {
            "请选择项目内同组的 4 张或 16 张 ARW 原片"
        }
        require(multiframeBudget(context).scratchBytes >= sonyScratch(photos.size)) { "缓存空间不足" }
        val task = currentCoroutineContext()
        com.photobridge.engine.raw.SonyShift.merge(photos.map { it.src }.toTypedArray(), output.absolutePath) {
            task.isActive
        }
        task.ensureActive()
        return@withContext
    }
    require(photos.size in 2..mode.maxFrames)
    val budget = multiframeBudget(context)
    require(budget.scratchBytes >= 9 && budget.inputFramePixels > 0) { "设备的可用内存或缓存空间不足" }
    val config = options.config(mode, budget.outputPixelsAfter(0))
    StitchFileSession(context.cacheDir, config, budget.scratchBytes).use { session ->
        for (photo in photos) {
            val current = multiframeBudget(context)
            val pixels = requireNotNull(probeMultiframeInput(context, photo).pixels) { "无法读取原图尺寸" }
            require(pixels <= current.scratchBytes / 4) { "原图暂存空间不足" }
            if (pixels > current.inputFramePixels) {
                addRegions(context, photo, current.inputFramePixels, session)
                continue
            }
            val bitmap = readMultiframeInput(context, photo, current.inputFramePixels)
            try {
                val decodeContext = currentCoroutineContext()
                session.addBitmap(bitmap) { !decodeContext.isActive }
            } finally {
                bitmap.recycle()
            }
        }
        withContext(Dispatchers.Default) {
            val renderContext = currentCoroutineContext()
            session.finishToJpeg(output, isCancelled = { !renderContext.isActive })
        }
    }
}

@Suppress("DEPRECATION")
private suspend fun addRegions(context: Context, photo: Photo, budget: Long, session: StitchFileSession) {
    val task = currentCoroutineContext()
    fun open() = if (photo.linked || photo.src.startsWith("content://"))
        requireNotNull(context.contentResolver.openInputStream(Uri.parse(photo.src)))
    else File(photo.src).inputStream()

    val exif = open().use { ExifInterface(it) }
    open().use { input ->
        val decoder = requireNotNull(BitmapRegionDecoder.newInstance(input, false)) { "该图片格式不支持分片解码" }
        var strip: Bitmap? = null
        try {
            val transform = Matrix().apply {
                if (exif.isFlipped) setScale(-1f, 1f)
                postRotate(exif.rotationDegrees.toFloat())
            }
            val bounds = RectF(0f, 0f, decoder.width.toFloat(), decoder.height.toFloat())
            transform.mapRect(bounds)
            val inverse = Matrix()
            check(transform.invert(inverse))
            val w = bounds.width().toInt()
            val h = bounds.height().toInt()
            val rows = (minOf(budget / 2, 4194304L) / w).toInt()
            require(rows > 0) { "分片解码可用内存不足" }
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
            }
            var top = -1
            android.util.Log.i("PhotoBridge", "Region decode ${w}x$h, rows=$rows")
            session.addRegions(w, h, object : RegionPixels {
                override fun getPixels(dst: IntArray, offset: Int, stride: Int, x: Int, y: Int, width: Int, height: Int) {
                    var row = y
                    while (row < y + height) {
                        task.ensureActive()
                        if (strip == null || row >= top + checkNotNull(strip).height) {
                            strip?.recycle()
                            top = row
                            val rect = RectF(0f, row.toFloat(), w.toFloat(), minOf(row + rows, h).toFloat())
                            rect.offset(bounds.left, bounds.top)
                            inverse.mapRect(rect)
                            val raw = checkNotNull(decoder.decodeRegion(Rect().also { rect.round(it) }, opts))
                            strip = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, transform, false)
                            if (strip !== raw) raw.recycle()
                        }
                        val tile = checkNotNull(strip)
                        val count = minOf(y + height - row, top + tile.height - row)
                        tile.getPixels(dst, offset + (row - y) * stride, stride, x, row - top, width, count)
                        row += count
                    }
                }
            }) { !task.isActive }
        } finally {
            strip?.recycle()
            decoder.recycle()
        }
    }
}

private suspend fun readMultiframeInput(context: Context, photo: Photo, pixelBudget: Long): Bitmap {
    currentCoroutineContext().ensureActive()
    val bitmap = ImageDecoder.decodeBitmap(multiframeSource(context, photo)) { decoder, info, _ ->
        require(info.size.width.toLong() * info.size.height <= pixelBudget) { "单张原图超出当前可用内存或缓存空间" }
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        decoder.isMutableRequired = true
    }
    try {
        currentCoroutineContext().ensureActive()
        require(bitmap.width.toLong() * bitmap.height <= pixelBudget) { "单张原图超出当前可用内存或缓存空间" }
        return bitmap
    } catch (failure: Throwable) {
        bitmap.recycle()
        throw failure
    }
}

internal suspend fun composeProjectMultiframe(
    context: Context,
    project: Project,
    mode: MultiframeMode,
    photos: List<Photo>,
    options: MultiframeOptions,
    onPublishing: suspend () -> Unit,
): String = withContext(Dispatchers.IO) {
        val temp = File.createTempFile("composite-", ".jpg", context.cacheDir)
        try {
            composeMultiframe(context, mode, photos, options, temp)
            currentCoroutineContext().ensureActive()
            onPublishing()
            currentCoroutineContext().ensureActive()
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
            val name = "${mode.label}_$stamp.jpg"
            check(PhotoLibrary.publishExport(context, project.name, temp, name, "image/jpeg")) {
                "无法写入项目「${project.name}」的成片目录"
            }
            name
        } finally {
            temp.delete()
        }
    }

internal fun multiframeFailure(error: Exception): String? = when (error) {
    is StitchException -> when (error.code) {
        "STITCH_GEOMETRY_INVALID", "STITCH_BUDGET_EXCEEDED" -> "超出画布或临时存储预算，或图片变换无效"
        "STITCH_ALIGN_FEW_MATCHES", "STITCH_ALIGN_LOW_INLIERS" -> "相邻照片缺少可靠重叠，请检查选图"
        "STITCH_FRAME_INVALID" -> "请使用尺寸一致、方向相同的照片"
        "STITCH_ALIGNMENT_UNTRUSTED" -> "图片无法可靠对齐"
        "STITCH_EXPOSURE_OVERLAP_INVALID" -> "没有足够的有效曝光重叠区域"
        "STITCH_LUNAR_DISK_NOT_FOUND" -> "至少需要两张可对齐的清晰月亮照片"
        "STITCH_STAR_MATCH_INSUFFICIENT" -> "至少需要两张有足够共同星点的照片"
        "STITCH_SCRATCH_IO_FAILED" -> "无法读写天文堆栈临时文件"
        "STITCH_GPU_UNAVAILABLE" -> "GPU 无法完成本次合成"
        "STITCH_OUTPUT_IO_FAILED" -> "无法写入合成临时文件或 JPG"
        "STITCH_CANCELLED" -> null
        else -> "合成失败（${error.code}）"
    }
    is IllegalArgumentException, is IllegalStateException -> error.message ?: "无法读取图片或保存合成结果"
    else -> "无法读取图片或保存合成结果"
}
