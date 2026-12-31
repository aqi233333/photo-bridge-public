package com.photobridge.app.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

object Diagnostics {
    private lateinit var app: Context
    lateinit var directory: File
        private set
    private val lock = Any()
    private val _pendingCrash = MutableStateFlow<File?>(null)
    val pendingCrash: StateFlow<File?> = _pendingCrash
    private val _reportRevision = MutableStateFlow(0L)
    val reportRevision: StateFlow<Long> = _reportRevision

    internal fun reportsChanged() { _reportRevision.update { it + 1 } }

    internal fun problemReports(uploaded: Set<String>): List<DiagnosticReportEntry> = synchronized(lock) {
        if (!::directory.isInitialized) return@synchronized emptyList()
        val files = directory.listFiles()?.filter { it.extension == "txt" || CloudLogUpload.isApprovedArchive(it) }
        DiagnosticReportIndex.entries(files.orEmpty(), uploaded)
    }

    internal fun consentReport(entry: DiagnosticReportEntry, contact: DiagnosticContact): File = synchronized(lock) {
        entry.approved?.takeIf { it.isFile }?.let { return@synchronized it }
        val source = requireNotNull(entry.source)
        require(source.isFile && DiagnosticReportIndex.idOf(source) == entry.id)
        when (entry.kind) {
            DiagnosticReportKind.PTP -> consentPtpUpload(source, contact)
            DiagnosticReportKind.EDITOR -> consentEditorUpload(source, contact)
            DiagnosticReportKind.FEEDBACK -> consentTextUpload(source, "feedback", "feedback.txt", contact)
            DiagnosticReportKind.CRASH -> if (source == _pendingCrash.value) {
                requireNotNull(resolveCrash(source, true, contact))
            } else consentTextUpload(source, "crash", "crash.txt", contact)
        }
    }
    @Volatile private var cameraInfo: String? = null

    fun updateCameraInfo(identity: String?) {
        cameraInfo = identity
        if (!::directory.isInitialized) return
        runCatching { saveReport("camera-context.txt", identity ?: "camera=disconnected") }
    }

    private fun refreshPendingCrash() {
        _pendingCrash.value = directory.listFiles()
            ?.filter { it.name.startsWith("crash-pending-") && it.extension == "txt" }
            ?.minByOrNull { it.lastModified() }
    }

    private fun saveCrashText(kind: String, text: String, camera: String? = cameraInfo): File =
        saveReport("crash-pending-${System.currentTimeMillis()}-${UUID.randomUUID()}.txt",
            incident(kind, text) + "\n" + (camera ?: "camera=unknown or disconnected"))

    fun resolveCrash(report: File, upload: Boolean, contact: DiagnosticContact = DiagnosticContact()): File? = synchronized(lock) {
        require(report == _pendingCrash.value && report.isFile)
        val queued = if (upload) consentTextUpload(report, "crash", "crash.txt", contact) else null
        val reviewed = File(directory, report.name.replaceFirst("crash-pending-", "crash-reviewed-"))
        check(report.renameTo(reviewed)) { "无法记录崩溃报告处理状态" }
        refreshPendingCrash()
        reportsChanged()
        queued
    }
    private const val LIMIT = 2 * 1024 * 1024L
    private const val CLOUD_PREFIX = "cloud-"
    private val logcatHeader = Regex("^\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}\\.\\d{3}\\s+\\d+\\s+\\d+\\s+([VDIWEFS])\\s")

    fun init(context: Context) {
        app = context.applicationContext
        directory = File(app.getExternalFilesDir(null) ?: app.filesDir, "Diagnostics").apply { mkdirs() }
        val previousCamera = runCatching { File(directory, "camera-context.txt").readText().take(2048) }.getOrNull()
        refreshPendingCrash()
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try { recordCrash(thread, error) }
            catch (_: Throwable) {  }
            finally {
                if (previous != null) previous.uncaughtException(thread, error)
                else { android.os.Process.killProcess(android.os.Process.myPid()); kotlin.system.exitProcess(10) }
            }
        }
        event("app", "start pid=${android.os.Process.myPid()}")
        Thread({
            runCatching {
                if (File(directory, "pending-crash.txt").isFile) {
                    val fallback = File(directory, "pending-crash.txt")
                    val hasReport = directory.listFiles()?.any {
                        it.name.startsWith("crash-pending-") && it.lastModified() >= fallback.lastModified()
                    } == true
                    if (!hasReport) saveCrashText("recovered-java-crash", fallback.readText().take(128_000), previousCamera)
                    bundle("recovered-java-crash")
                    fallback.delete()
                }
                recoverExitInfo(previousCamera)
                refreshPendingCrash()
            }.onFailure { event("diagnostics", "recovery failed: ${it.javaClass.simpleName}: ${it.message}") }
            CloudLogUpload.schedule(app)
            runCatching {
                val process = ProcessBuilder("logcat", "-v", "threadtime", "--pid=${android.os.Process.myPid()}")
                    .redirectErrorStream(true).start()
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { event("logcat", it) }
                }
            }.onFailure { event("diagnostics", "logcat unavailable: $it") }
        }, "diagnostic-logcat").apply { isDaemon = true; start() }
    }

    fun recordCrash(thread: Thread, error: Throwable): File {
        synchronized(lock) {
            File(directory, "pending-crash.txt").printWriter().use { writer ->
                writer.println("time=${System.currentTimeMillis()} thread=${thread.name}")
                var cause: Throwable? = error
                repeat(8) {
                    val current = cause ?: return@repeat
                    writer.println(current.javaClass.name)
                    current.stackTrace.take(128).forEach { writer.println("  at $it") }
                    cause = current.cause?.takeUnless { it === current }
                }
            }
            saveCrashText("java-crash", File(directory, "pending-crash.txt").readText().take(128_000))
            app.getSharedPreferences("diagnostics", Context.MODE_PRIVATE).edit()
                .putLong("lastJavaCrash", System.currentTimeMillis()).commit()
            val file = bundle("java-crash", "Thread: ${thread.name}; see pending-crash.txt")
            File(directory, "pending-crash.txt").delete()
            return file
        }
    }

    fun event(tag: String, message: String) {
        if (!::directory.isInitialized) return
        runCatching {
            synchronized(lock) {
                appendLocked(File(directory, "current.log"), File(directory, "previous.log"), tag, message)
                if (tag == "logcat" && isErrorLine(message))
                    appendLocked(File(directory, "errors.log"), File(directory, "errors-previous.log"), tag, message)
            }
        }
    }

    private fun appendLocked(log: File, previous: File, tag: String, message: String) {
        if (log.length() >= LIMIT) {
            previous.delete()
            log.renameTo(previous)
        }
        log.appendText("${System.currentTimeMillis()} [$tag] ${com.photobridge.ptp.PtpLog.safeMessage(message.take(16000))}\n")
    }

    private fun isErrorLine(line: String): Boolean {
        val level = logcatHeader.find(line)?.groupValues?.get(1) ?: return false
        return level == "E" || level == "F"
    }

    fun saveReport(name: String, contents: String): File = synchronized(lock) {
        val target = File(directory, name)
        val temp = File(directory, "$name.tmp")
        temp.writeText(contents)
        check(temp.renameTo(target)) { "诊断报告保存失败" }
        if (DiagnosticReportIndex.idOf(target) != null) reportsChanged()
        target
    }

    fun bundle(kind: String = "manual", detail: String = ""): File = synchronized(lock) {
        val base = "$kind-${System.currentTimeMillis()}-${UUID.randomUUID()}"
        val tmp = File(directory, "$base.tmp")
        val result = File(directory, "$base.zip")
        ZipOutputStream(tmp.outputStream().buffered()).use { zip ->
            fun entry(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
            }
            entry("incident.txt", incident(kind, detail).toByteArray())
            directory.listFiles()?.filter { it.extension in setOf("log", "json", "txt", "bin") }
                ?.forEach { entry(it.name, it.inputStream().use { input -> input.readBytesBounded(4 * 1024 * 1024) }) }
        }
        check(tmp.renameTo(result)) { "日志包保存失败" }
        directory.listFiles()?.filter { it.extension == "zip" && !it.name.startsWith(CLOUD_PREFIX) }
            ?.sortedByDescending { it.lastModified() }?.drop(12)?.forEach { it.delete() }
        result
    }

    fun savePtpReport(text: String, existing: File? = null): File = synchronized(lock) {
        val name = existing?.takeIf { it.parentFile == directory && it.name.startsWith("ptp-") &&
            it.extension == "txt" }?.name ?: "ptp-${System.currentTimeMillis()}-${UUID.randomUUID()}.txt"
        saveReport(name, incident("ptp-compatibility", "") + "\n" + text)
    }

    internal fun saveEditorReport(detail: String): File =
        saveReport("editor-${System.currentTimeMillis()}-${UUID.randomUUID()}.txt", incident("editor", detail))

    internal fun consentEditorUpload(report: File, contact: DiagnosticContact): File {
        require(report.name.startsWith("editor-"))
        return consentTextUpload(report, "feedback", "feedback.txt", contact)
    }

    internal fun saveFeedback(message: String): File {
        val text = message.filter { !it.isISOControl() || it == '\n' || it == '\t' }.trim().take(4000)
        require(text.isNotBlank()) { "请填写反馈内容" }
        return saveReport(
            "feedback-${System.currentTimeMillis()}-${UUID.randomUUID()}.txt",
            incident("feedback", text),
        )
    }

    internal fun submitFeedback(message: String, contact: DiagnosticContact): File =
        consentTextUpload(saveFeedback(message), "feedback", "feedback.txt", contact)

    fun consentPtpUpload(report: File, contact: DiagnosticContact = DiagnosticContact()): File {
        require(report.name.startsWith("ptp-"))
        return consentTextUpload(report, "ptp-compatibility", "ptp.txt", contact)
    }

    private fun consentTextUpload(report: File, kind: String, entry: String, contact: DiagnosticContact): File = synchronized(lock) {
        require(report.parentFile == directory && report.extension == "txt" && report.isFile)
        val target = File(directory, DiagnosticReportIndex.approvedName(report, requireNotNull(CloudLogUpload.endpointId)))
        if (target.isFile) return@synchronized target
        val temp = File(directory, "${target.name}.tmp")
        try {
            ZipOutputStream(temp.outputStream().buffered()).use { zip ->
                zip.putNextEntry(ZipEntry("incident.txt"))
                zip.write(incident(kind, "User approved a text-only diagnostic report").toByteArray())
                zip.closeEntry()
                zip.putNextEntry(ZipEntry(entry))
                report.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
                contact.text()?.let {
                    zip.putNextEntry(ZipEntry("contact.txt"))
                    zip.write(it.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
            }
            check(temp.renameTo(target)) { "诊断包保存失败" }
            reportsChanged()
        } finally {
            temp.delete()
        }
        target
    }

    private fun incident(kind: String, detail: String): String {
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        return "kind=$kind\npackage=${app.packageName}\nversion=${info.versionName} (${info.longVersionCode})\n" +
            "device=${Build.MANUFACTURER} ${Build.MODEL}\nandroid=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT} " +
            "securityPatch=${Build.VERSION.SECURITY_PATCH}\nabis=${Build.SUPPORTED_ABIS.joinToString()}\n" +
            "timestamp=${System.currentTimeMillis()}\n$detail"
    }

    private fun java.io.InputStream.readBytesBounded(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (out.size() < limit) {
            val count = read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (count <= 0) break
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    private fun recoverExitInfo(previousCamera: String?) {
        if (Build.VERSION.SDK_INT < 30) return
        val prefs = app.getSharedPreferences("diagnostics", Context.MODE_PRIVATE)
        val since = prefs.getLong("lastExit", 0)
        val exits = (app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
            .getHistoricalProcessExitReasons(app.packageName, 0, 8).sortedBy { it.timestamp }
        for (exit in exits) {
            if (exit.timestamp <= since) continue
            if (exit.reason in setOf(ApplicationExitInfo.REASON_CRASH,
                    ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR)) {
                val trace = runCatching { exit.traceInputStream?.use { it.readBytesBounded(2 * 1024 * 1024) } }
                    .getOrNull()
                synchronized(lock) {
                    val detail = "reason=${exit.reason} status=${exit.status} time=${exit.timestamp} " +
                        "pid=${exit.pid} importance=${exit.importance} traceBytes=${trace?.size ?: 0}"
                    val javaAlreadyCaptured = exit.reason == ApplicationExitInfo.REASON_CRASH &&
                        kotlin.math.abs(exit.timestamp - prefs.getLong("lastJavaCrash", 0)) < 60_000
                    if (!javaAlreadyCaptured) {
                        saveCrashText("previous-exit", detail, previousCamera)
                    }
                    val evidence = File(directory, "exit-trace.bin")
                    if (trace != null) evidence.writeBytes(trace) else evidence.delete()
                    bundle("previous-exit", detail)
                    evidence.delete()
                }
            }
            prefs.edit().putLong("lastExit", exit.timestamp).commit()
        }
    }
}
