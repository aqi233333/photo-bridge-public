package com.photobridge.app.diagnostics

import com.photobridge.core.render.RenderLimit
import java.io.File
import java.util.concurrent.CancellationException

internal data class EditorPrompt(val reason: String, val file: File)

internal class EditorFailures {
    private val recent = mutableMapOf<String, Long>()

    fun describe(operation: String, error: Throwable, now: Long, geometry: String = ""): String? {
        val causes = generateSequence(error) { it.cause }.take(5).toList()
        if (causes.any { it is CancellationException }) return null
        val code = causes.filterIsInstance<RenderLimit>().firstOrNull()?.code
        val key = "$operation/${code ?: error.javaClass.name}"
        recent.entries.removeAll { now - it.value >= 60_000 }
        if (recent.putIfAbsent(key, now) != null) return null
        return buildString {
            appendLine("operation=$operation")
            if (code != null) appendLine("code=$code")
            if (geometry.isNotBlank()) appendLine(geometry)
            for (cause in causes) {
                appendLine(cause.javaClass.name)
                cause.stackTrace.take(12).forEach { appendLine("  ${it.className}.${it.methodName}:${it.lineNumber}") }
            }
        }
    }
}
