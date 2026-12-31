package com.photobridge.ptp

import android.os.SystemClock
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log2
import kotlin.math.pow
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface CaptureProgram {
    data object Fixed : CaptureProgram
    data class ExposureBracket(val stepEv: Double) : CaptureProgram
    data class FocusBracket(val steps: Int, val frames: Int = 3, val nearFirst: Boolean = true) : CaptureProgram
    data class TimedExposure(val seconds: Double, val iso: Long) : CaptureProgram
}

internal class SonyCaptureSeries(
    private val camera: SonyCamera,
    private val checkConnection: () -> Unit,
    private val setTransferring: (Boolean) -> Unit,
) {
    suspend fun run(
        count: Int?,
        intervalMs: Long,
        program: CaptureProgram,
        directory: File,
        beforeFrame: suspend (Int) -> Unit,
        confirmManualFocus: suspend (near: Boolean) -> Unit,
        onFrame: suspend (Int) -> Unit,
        finishRequested: Deferred<Unit>?,
    ): String? {
        require(intervalMs in 0..3_600_000)
        if (count == null) {
            require(finishRequested != null && (program == CaptureProgram.Fixed || program is CaptureProgram.TimedExposure))
        } else {
            require(count in 2..64)
        }
        check(camera.fetchAllPropData()) { "无法读取相机参数" }
        check(camera.currentProp(0x500E) == 1L) { "请在相机上选择 M 手动曝光" }
        check(camera.currentProp(0x5013) == 1L) { "请在相机上选择单张驱动模式" }
        check(camera.currentProp(0x5004) in listOf(1L, 2L, 3L, 4L)) { "请在相机上选择仅 JPEG，关闭 RAW 和 RAW+JPEG" }
        val baselineShutter = camera.currentProp(0xD20D) ?: camera.currentProp(0xD229)
        val baselineIso = camera.currentProp(0xD21E) ?: camera.currentProp(0xD226)
        val settings = camera.properties().associateBy { it.code }
        val baselineIsoSetting = settings[0xD226]?.current
        if (program !is CaptureProgram.TimedExposure) {
            check(baselineIso != null && baselineIso in 1..409600 && baselineIsoSetting != 0x00ff_ffffL) {
                "请在相机上选择固定 ISO"
            }
        }
        val baseSeconds = baselineShutter?.let(::shutterSeconds)
        val focusMode = settings[0x500A]
        val baselineFocus = focusMode?.current
        val focusBracket = (program as? CaptureProgram.FocusBracket)?.let {
            require(it.steps in 1..7) { "对焦步进必须在 1..7" }
            require(it.frames in 3..15) { "景深拍摄张数必须在 3..15" }
            require(count == it.frames) { "景深拍摄张数与计划不一致" }
            it
        }
        val firstFocusMode = if (focusBracket != null) 2L else 1L
        if (focusBracket != null || baselineFocus != firstFocusMode) {
            check(focusMode?.writable == true && focusMode.accepts(1L) &&
                focusMode.accepts(focusMode.current) && (focusBracket == null || focusMode.accepts(2L))) {
                "相机未开放本次拍摄所需的远程对焦模式切换"
            }
        }
        val baselineAperture = camera.currentProp(0x5007)?.takeIf { it in 1..0xfffd }
        val shutter = settings[0xD229]?.takeIf { it.writable && it.dataType == PtpConstants.DT_UINT32 }
        val bracket = if (program is CaptureProgram.ExposureBracket) {
            require(program.stepEv in 0.1..5.0)
            check(shutter != null && baseSeconds != null) { "相机没有可用的快门档位，无法执行曝光包围" }
            bracketShutters(shutter.values, baseSeconds, requireNotNull(count), program.stepEv)
        } else null
        val timedShutter = if (program is CaptureProgram.TimedExposure) {
            check(shutter != null) { "相机未开放可写快门档位" }
            val iso = settings[0xD226]
            check(iso?.writable == true && iso.accepts(program.iso)) { "相机不支持 ISO ${program.iso}" }
            closestShutter(shutter.values, program.seconds)
        } else null
        check(baseSeconds != null) { "相机未返回有效快门，请选择普通快门档位" }
        if (bracket != null || timedShutter != null) {
            check(shutter != null && shutter.accepts(shutter.current) && shutterSeconds(shutter.current) == baseSeconds) {
                "当前快门无法写回，无法启动序列"
            }
        }
        if (program is CaptureProgram.TimedExposure) {
            check(baselineIsoSetting != null && settings[0xD226]?.accepts(baselineIsoSetting) == true) {
                "当前 ISO 无法写回"
            }
        }
        check(camera.pendingImages()?.first == 0) { "请先等待相机的旧照片传输完成" }
        check(directory.isDirectory) { "拍摄暂存目录不可用" }

        val originals = linkedMapOf<Int, Long>()
        var centerFocusPosition: Int? = null
        var focusTargets: List<Int>? = null
        var restoreFocus = false
        var manualFocus = false
        var failure: Throwable? = null
        var restoreWarning: String?
        try {
            if (baselineFocus != firstFocusMode) {
                originals[0x500A] = requireNotNull(baselineFocus)
                applySetting(0x500A, firstFocusMode)
            }
            var index = 0
            while ((count == null || index < count) && finishRequested?.isCompleted != true) {
                if (index > 0 && intervalMs > 0) {
                    if (finishRequested == null) delay(intervalMs)
                    else if (withTimeoutOrNull(intervalMs) { finishRequested.await() } != null) break
                }
                beforeFrame(index)
                if (finishRequested?.isCompleted == true) break
                checkConnection()
                currentCoroutineContext().ensureActive()
                check(camera.fetchAllPropData() && camera.pendingImages()?.first == 0) { "相机仍有待传照片或状态不可用" }
                val centerAf = focusBracket != null && index == 0
                val expectedFocus = if (focusBracket != null && index <= 1) 2L else 1L
                check(camera.currentProp(0x5013) == 1L && camera.currentProp(0x500A) == expectedFocus &&
                    camera.currentProp(0x500E) == 1L && camera.currentProp(0x5004) in listOf(1L, 2L, 3L, 4L)) {
                    "相机拍摄模式已变化，序列已停止"
                }
                check(baselineAperture == null || camera.currentProp(0x5007) == baselineAperture) {
                    "相机光圈已变化或无法确认，序列已停止"
                }
                if (program is CaptureProgram.TimedExposure) {
                    originals.putIfAbsent(0xD226, requireNotNull(baselineIsoSetting))
                    applySetting(0xD226, program.iso)
                }
                val shutterValue = bracket?.get(index) ?: timedShutter
                if (shutterValue != null) {
                    originals.putIfAbsent(0xD229, requireNotNull(shutter).current)
                    applySetting(0xD229, shutterValue)
                }
                if (focusBracket != null && index > 0) {
                    if (index == 1) {
                        originals.putIfAbsent(0x500A, requireNotNull(baselineFocus))
                        applySetting(0x500A, 1L)
                        delay(1500)
                        centerFocusPosition = awaitFocusPosition(null, ::sampleFocusPosition)
                        val center = centerFocusPosition
                        if (focusBracket.frames > 3 && !camera.supportsProperty(0xD2D1)) {
                            error("当前镜头不支持精细对焦步进，无法执行超过三张的景深拍摄")
                        }
                        if (center != null) {
                            val targets = focusBracketTargets(center, focusBracket.steps, focusBracket.frames, focusBracket.nearFirst)
                            check(targets != null) { "中心焦点太靠近镜头端点，当前偏移无法覆盖所选张数" }
                            focusTargets = targets
                        }
                        manualFocus = center == null
                        if (manualFocus && focusBracket.frames > 3) {
                            error("无法读取中心焦点位置，多张景深拍摄需要镜头支持自动对焦步进")
                        }
                    }
                    if (!manualFocus) {
                        val target = requireNotNull(focusTargets)[index - 1]
                        restoreFocus = true
                        manualFocus = !seekFocus(target, centerFocusPosition)
                    }
                    if (manualFocus) {
                        if (focusBracket.frames > 3) error("镜头未能移动到目标焦点位置，景深序列已停止")
                        restoreFocus = false
                        confirmManualFocus(index == 1)
                        checkConnection()
                        check(camera.fetchAllPropData() && camera.pendingImages()?.first == 0 &&
                            camera.currentProp(0x500A) == 1L && camera.currentProp(0x5013) == 1L &&
                            camera.currentProp(0x500E) == 1L && camera.currentProp(0x5004) in listOf(1L, 2L, 3L, 4L) &&
                            (baselineAperture == null || camera.currentProp(0x5007) == baselineAperture)) {
                            "相机拍摄模式或待传队列已变化，序列已停止"
                        }
                    }
                }
                if (program !is CaptureProgram.TimedExposure) {
                    check(camera.currentProp(0xD21E) == baselineIso) { "相机 ISO 已变化，序列已停止" }
                }
                if (shutterValue == null) {
                    check(camera.currentProp(0xD20D) == baselineShutter) { "相机快门速度已变化，序列已停止" }
                }
                currentCoroutineContext().ensureActive()
                if (finishRequested?.isCompleted == true) break
                setTransferring(true)
                try {
                    check(camera.captureWithHold(
                        doAf = centerAf, holdMs = PtpConstants.SONY_CAPTURE_HOLD_MS.toLong(),
                        meterInManualFocus = !centerAf,
                    )) { if (centerAf) "中心帧未确认合焦或快门，已停止景深拍摄" else "快门回执异常，已停止序列" }
                    withContext(NonCancellable) {
                        receiveFrame(directory, index, shutterValue?.let(::shutterSeconds) ?: baseSeconds)
                    }
                } finally {
                    setTransferring(false)
                }
                currentCoroutineContext().ensureActive()
                index++
                onFrame(index)
            }
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            restoreWarning = withContext(NonCancellable) {
                val focusWarning = if (restoreFocus && !runCatching {
                        seekFocus(requireNotNull(centerFocusPosition))
                    }.getOrDefault(false)) "未能确认返回中心焦点" else null
                val failed = originals.entries.reversed().mapNotNull { (code, value) ->
                    val restored = runCatching { applySetting(code, value, polls = 40) }.recoverCatching {
                        delay(300)
                        applySetting(code, value, polls = 40)
                    }
                    if (restored.isSuccess) null else "0x${code.toString(16).uppercase(Locale.US)}"
                }
                listOfNotNull(focusWarning, failed.takeIf { it.isNotEmpty() }?.let {
                    "未能确认恢复相机参数 ${it.joinToString()}"
                }).joinToString("。").ifEmpty { null }
            }
            restoreWarning?.let { failure?.addSuppressed(IOException(it)) }
        }
        return restoreWarning
    }

    private suspend fun seekFocus(target: Int, center: Int? = null): Boolean {
        var position = awaitFocusPosition(null, ::sampleFocusPosition) ?: return false
        if (focusReached(position, target, center)) return true
        val signed = camera.supportsProperty(0xD2D1)
        var extraPulse = 0
        repeat(8) {
            val distance = target - position
            if (distance == 0) return focusReached(position, target, center)
            val baseMagnitude = abs(focusDriveStep(distance))
            val magnitude = (baseMagnitude + extraPulse).coerceAtMost(7)
            val step = Integer.signum(distance) * magnitude
            checkConnection()
            val accepted = if (signed) camera.moveFocus(step) else camera.focusStep(near = step < 0)
            if (!accepted) return false
            val next = awaitFocusPosition(position, ::sampleFocusPosition)
                ?: awaitFocusPosition(null, ::sampleFocusPosition)
                ?: return false
            if (next == position) {
                if (!signed || magnitude >= 7) return false
                extraPulse += 1
                return@repeat
            }
            PtpLog.d("CaptureSeries", "MF target=$target step=$step position=$position → $next")
            if (focusReached(next, target, center)) return true
            position = next
            extraPulse = 0
        }
        return false
    }

    private suspend fun sampleFocusPosition(): Int? {
        delay(300)
        checkConnection()
        if (!camera.fetchAllPropData() || camera.currentProp(0x500A) != 1L) return null
        return camera.currentProp(0xD24C)?.takeIf { it in 0..100 }?.toInt()
    }

    private suspend fun applySetting(code: Int, value: Long, polls: Int = 20) {
        checkConnection()
        if (camera.fetchAllPropData() && settingMatches(code, value)) return
        check(camera.writeSetting(code, value)) { "相机未接受参数设置（0x${code.toString(16).uppercase(Locale.US)}）" }
        repeat(polls) {
            delay(150)
            checkConnection()
            if (camera.fetchAllPropData() && settingMatches(code, value)) return
        }
        error("相机参数写入后未回读到目标值")
    }

    private fun settingMatches(code: Int, value: Long): Boolean {
        if (camera.currentProp(code) != value) return false
        return when (code) {
            0xD229 -> camera.currentProp(0xD20D)?.let(::shutterSeconds) == shutterSeconds(value)
            0xD226 -> value == 0x00ff_ffffL || camera.currentProp(0xD21E) == value
            else -> true
        }
    }

    private suspend fun receiveFrame(directory: File, index: Int, seconds: Double) {
        val deadline = SystemClock.elapsedRealtime() + (2 * seconds * 1000).toLong() + 30_000
        while (SystemClock.elapsedRealtime() < deadline) {
            checkConnection()
            val pending = camera.refreshPendingImages()
            if (pending?.second == true && pending.first > 0) {
                check(pending.first == 1) { "该次快门返回多张文件，请确认相机为单张 JPEG" }
                val handle = PtpConstants.SONY_BUF_HANDLE_BEGIN
                val info = camera.objectInfo(handle)
                if (info != null && info.objectCompressedSize > 0) {
                    check(info.objectCompressedSize <= Int.MAX_VALUE) { "相机返回的 JPEG 太大" }
                    val bytes = camera.readCaptureJpeg(handle, info.objectCompressedSize)
                        ?: error("新图下载失败，文件长度或 JPEG 格式校验未通过")
                    val original = info.filename.substringAfterLast('/').substringAfterLast('\\')
                    val stem = original.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._-]"), "_")
                    val target = File(directory, "%03d_%s.jpg".format(Locale.US, index + 1, stem.ifBlank { "capture" }))
                    val temporary = File.createTempFile("capture-", ".part", directory)
                    try {
                        temporary.writeBytes(bytes)
                        check(temporary.renameTo(target)) { "无法提交相机下载的照片" }
                    } finally {
                        temporary.delete()
                    }
                    return
                }
            }
            delay(250)
        }
        error("相机快门已触发，但没有在曝光结束后收到可下载的照片")
    }
}

internal fun focusBracketTargets(center: Int, offset: Int): List<Int>? {
    require(center in 0..100 && offset in 1..7)
    val near = center - offset
    val far = center + offset
    return if (near >= 0 && far <= 100) listOf(near, far) else null
}

internal fun focusBracketOffsets(steps: Int, frames: Int, nearFirst: Boolean): List<Int> {
    require(steps in 1..7 && frames in 3..15)
    val others = frames - 1
    val nearCount = others / 2
    val farCount = others - nearCount
    val near = (nearCount downTo 1).map { -it * steps }
    val far = (1..farCount).map { it * steps }
    val ordered = near + far
    return if (nearFirst) ordered else ordered.reversed()
}

internal fun focusBracketTargets(center: Int, steps: Int, frames: Int, nearFirst: Boolean): List<Int>? {
    require(center in 0..100)
    val offsets = focusBracketOffsets(steps, frames, nearFirst)
    val targets = offsets.map { center + it }
    return if (targets.all { it in 0..100 }) targets else null
}

internal fun focusDriveStep(distance: Int): Int {
    require(distance != 0)
    val magnitude = when (abs(distance)) {
        in 1..4 -> 4
        in 5..9 -> 5
        in 10..19 -> 6
        else -> 7
    }
    return Integer.signum(distance) * magnitude
}

internal fun focusReached(position: Int, target: Int, center: Int?): Boolean {
    if (position == target) return true
    if (center == null || target == center) return abs(position - target) <= 2
    val intended = Integer.signum(target - center)
    if (Integer.signum(position - center) != intended) return false
    val tolerance = if (abs(target - center) == 1) 3 else 2
    return abs(position - target) <= tolerance
}

internal suspend fun awaitFocusPosition(previous: Int?, sample: suspend () -> Int?): Int? {
    var candidate: Int? = null
    var count = 0
    repeat(16) {
        val position = sample()
        if (position == null || position == previous) {
            candidate = null
            count = 0
        } else {
            count = if (candidate == position) count + 1 else 1
            candidate = position
            if (count == 3) return position
        }
    }
    return null
}

internal fun shutterSeconds(value: Long): Double? {
    if (value !in 1L..0xffff_fffeL) return null
    val numerator = value ushr 16
    val denominator = value and 0xffff
    return if (numerator > 0 && denominator > 0) numerator.toDouble() / denominator else null
}

internal fun closestShutter(choices: List<Long>, seconds: Double): Long {
    require(seconds.isFinite() && seconds > 0)
    val best = choices.mapNotNull { code -> shutterSeconds(code)?.let { code to abs(log2(it / seconds)) } }
        .minByOrNull { it.second }
    require(best != null && best.second <= 0.25) { "相机没有接近 ${"%.4g".format(Locale.US, seconds)} 秒的快门档位" }
    return best.first
}

internal fun bracketShutters(choices: List<Long>, baseSeconds: Double, count: Int, stepEv: Double): List<Long> {
    val values = List(count) { index ->
        closestShutter(choices, baseSeconds * 2.0.pow((index - (count - 1) / 2.0) * stepEv))
    }
    require(values.map(::shutterSeconds).distinct().size == count) { "曝光步长太小，多个目标会落在同一快门档位" }
    return values
}
