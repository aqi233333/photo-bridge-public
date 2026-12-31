package com.photobridge.app.diagnostics

import java.io.File

internal enum class DiagnosticReportKind(val label: String) {
    CRASH("应用异常退出"), PTP("相机兼容性诊断"), FEEDBACK("反馈与建议"), EDITOR("编辑异常")
}

internal enum class DiagnosticReportStatus(val label: String) {
    LOCAL("未上传"), QUEUED("等待上传"), UPLOADED("已上传")
}

internal data class DiagnosticReportEntry(
    val id: String,
    val kind: DiagnosticReportKind,
    val timestamp: Long,
    val source: File?,
    val approved: File?,
    val status: DiagnosticReportStatus,
) {
    val sizeBytes: Long get() = (approved ?: source)?.length() ?: 0
}

internal object DiagnosticReportIndex {
    private val endpointPrefix = Regex("^[0-9a-f]{64}-")

    fun idOf(file: File): String? {
        val stem = when {
            file.extension == "txt" -> file.nameWithoutExtension
            file.extension == "zip" && file.name.startsWith("cloud-approved-") ->
                file.nameWithoutExtension.removePrefix("cloud-approved-").replaceFirst(endpointPrefix, "")
            else -> return null
        }
        return when {
            stem.startsWith("crash-pending-") -> stem.replaceFirst("crash-pending-", "crash-")
            stem.startsWith("crash-reviewed-") -> stem.replaceFirst("crash-reviewed-", "crash-")
            stem.startsWith("ptp-") || stem.startsWith("feedback-") || stem.startsWith("editor-") -> stem
            else -> null
        }
    }

    fun approvedName(source: File, endpointId: String? = null): String {
        require(source.extension == "txt" && idOf(source) != null)
        val stem = source.nameWithoutExtension.replaceFirst("crash-reviewed-", "crash-pending-")
        return "cloud-approved-" + endpointId?.let { "$it-" }.orEmpty() + "$stem.zip"
    }

    fun entries(files: List<File>, uploaded: Set<String>): List<DiagnosticReportEntry> =
        files.filter { it.isFile }.mapNotNull { file -> idOf(file)?.let { it to file } }
            .groupBy({ it.first }, { it.second })
            .map { (id, group) ->
                val source = group.filter { it.extension == "txt" }.maxByOrNull { it.lastModified() }
                val approved = group.filter { it.extension == "zip" }
                    .maxWithOrNull(compareBy<File> { it.name in uploaded }.thenBy { it.lastModified() })
                DiagnosticReportEntry(
                    id = id,
                    kind = when {
                        id.startsWith("crash-") -> DiagnosticReportKind.CRASH
                        id.startsWith("editor-") -> DiagnosticReportKind.EDITOR
                        id.startsWith("feedback-") -> DiagnosticReportKind.FEEDBACK
                        else -> DiagnosticReportKind.PTP
                    },
                    timestamp = id.substringAfter('-').substringBefore('-').toLongOrNull()
                        ?: (source ?: approved)?.lastModified() ?: 0,
                    source = source,
                    approved = approved,
                    status = when {
                        approved == null -> DiagnosticReportStatus.LOCAL
                        approved.name in uploaded -> DiagnosticReportStatus.UPLOADED
                        else -> DiagnosticReportStatus.QUEUED
                    },
                )
            }.sortedByDescending { it.timestamp }
}
