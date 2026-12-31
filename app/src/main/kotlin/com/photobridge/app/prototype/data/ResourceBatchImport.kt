package com.photobridge.app.prototype.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal enum class ResourceInstall { INSTALLED, RESTORED, DUPLICATE }

internal data class ResourceImportSummary(
    val installed: Int,
    val restored: Int,
    val duplicates: Int,
    val failed: Int,
    val errors: List<String>,
) {
    val text: String get() =
        "成功 ${installed + restored}，重复 $duplicates，失败 $failed" +
            if (restored == 0) "" else "（含恢复归档 $restored）"
}

internal suspend fun <T> importResourceBatch(
    files: List<T>,
    displayName: (T) -> String,
    install: suspend (T, String) -> ResourceInstall,
): ResourceImportSummary {
    var installed = 0
    var restored = 0
    var duplicates = 0
    var failed = 0
    val errors = mutableListOf<String>()
    files.forEachIndexed { index, file ->
        currentCoroutineContext().ensureActive()
        var name = "文件 ${index + 1}"
        try {
            name = displayName(file).take(120).ifBlank { name }
            when (install(file, name)) {
                ResourceInstall.INSTALLED -> installed++
                ResourceInstall.RESTORED -> restored++
                ResourceInstall.DUPLICATE -> duplicates++
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            failed++
            if (errors.size < 5) {
                val reason = error.message?.lineSequence()?.firstOrNull()?.take(160)?.ifBlank { null }
                errors += "$name：${reason ?: "无法导入文件"}"
            }
        }
    }
    return ResourceImportSummary(installed, restored, duplicates, failed, errors)
}
