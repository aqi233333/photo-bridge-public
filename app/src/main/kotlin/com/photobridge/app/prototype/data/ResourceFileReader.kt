package com.photobridge.app.prototype.data

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.io.ByteArrayOutputStream

internal fun ContentResolver.resourceDisplayName(uri: Uri): String {
    val name = try {
        query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
    return (name ?: uri.lastPathSegment?.substringAfterLast('/')).orEmpty()
        .filterNot { it.isISOControl() }.trim().take(120)
}

internal fun ContentResolver.readResourceBytes(uri: Uri, maxBytes: Int): ByteArray {
    val input = openInputStream(uri) ?: error("无法读取所选文件")
    return input.use { stream ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = stream.read(buffer)
            if (read < 0) break
            if (read == 0) error("文件读取未完成")
            if (read > maxBytes - output.size()) error("文件过大，超过 ${maxBytes / 1024 / 1024} MiB 限制")
            output.write(buffer, 0, read)
        }
        require(output.size() > 0) { "文件为空" }
        output.toByteArray()
    }
}
