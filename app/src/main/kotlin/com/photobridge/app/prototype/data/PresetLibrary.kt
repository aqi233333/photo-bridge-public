package com.photobridge.app.prototype.data

import com.photobridge.core.model.JsonNumber
import com.photobridge.core.model.JsonObject
import com.photobridge.core.model.JsonString
import com.photobridge.core.model.PresetDocument
import com.photobridge.core.model.PresetLoadResult
import com.photobridge.core.model.PresetLoader
import com.photobridge.core.model.PresetSummary
import java.io.File
import java.util.UUID

class PresetLibrary(
    directory: File,
    private val appVersion: String = "",
) {
    constructor(context: android.content.Context) : this(
        File(context.filesDir, "presets"),
        appVersionOf(context),
    )

    private companion object {
        fun appVersionOf(context: android.content.Context): String =
            runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName
            }.getOrNull().orEmpty()
    }

    private val dir = directory
    private val lock = Any()

    init {
        dir.mkdirs()
    }

    fun list(): List<PresetSummary> =
        synchronized(lock) {
            dir.listFiles { file -> file.isFile && file.extension == "json" }
                ?.map(::summary)
                ?.sortedByDescending { it.createdAt }
                ?: emptyList()
        }

    fun load(id: String): PresetDocument =
        when (val result = loadFile(fileOf(id))) {
            is PresetLoadResult.Loaded -> result.document
            is PresetLoadResult.Unsupported -> throw IllegalArgumentException(result.reason)
            is PresetLoadResult.Invalid -> throw IllegalArgumentException(result.reason)
        }

    fun save(
        preset: PresetDocument,
        name: String,
    ): PresetSummary {
        synchronized(lock) {
            val id = UUID.randomUUID().toString()
            val createdAt = System.currentTimeMillis()
            val metadata =
                buildMap {
                    put("name", JsonString(name.take(80).ifBlank { "未命名预设" }))
                    put("createdAt", JsonNumber(createdAt.toString()))
                    if (appVersion.isNotBlank()) put("appVersion", JsonString(appVersion.take(32)))
                }
            val withMeta =
                PresetDocument.parse(
                    JsonObject(preset.root.members + ("extensions" to JsonObject(metadata))).canonical(),
                )
            val temp = File(dir, "$id.json.tmp")
            temp.writeText(withMeta.originalJson)
            val target = fileOf(id)
            if (!temp.renameTo(target)) {
                target.writeText(withMeta.originalJson)
                temp.delete()
            }
            return summary(target)
        }
    }

    fun delete(id: String): Boolean = synchronized(lock) { fileOf(id).delete() }

    private fun loadFile(file: File): PresetLoadResult {
        if (!file.isFile) return PresetLoadResult.Invalid("预设文件不存在")
        if (file.length() > PresetDocument.MAX_BYTES) return PresetLoadResult.Invalid("预设文件超过 1 MB")
        val text =
            try {
                file.readText(Charsets.UTF_8)
            } catch (_: Exception) {
                return PresetLoadResult.Invalid("无法读取预设文件")
            }
        return PresetLoader.load(text)
    }

    private fun summary(file: File): PresetSummary {
        val id = file.nameWithoutExtension
        val result = loadFile(file)
        val extensions =
            when (result) {
                is PresetLoadResult.Loaded -> result.document.root["extensions"] as? JsonObject
                is PresetLoadResult.Unsupported -> result.document?.root?.get("extensions") as? JsonObject
                is PresetLoadResult.Invalid -> null
            }
        val storedName = (extensions?.get("name") as? JsonString)?.value?.takeIf { it.isNotBlank() }
        val name =
            storedName ?: if (result is PresetLoadResult.Invalid) "损坏的预设（${id.take(8)}）" else id
        val created =
            (extensions?.get("createdAt") as? JsonNumber)?.value
                ?.let { runCatching { it.toLong() }.getOrNull() }
                ?: file.lastModified()
        val issue =
            when (result) {
                is PresetLoadResult.Loaded -> if (result.document.supported) null else "预设内容与当前版本不兼容"
                is PresetLoadResult.Unsupported -> result.reason
                is PresetLoadResult.Invalid -> result.reason
            }
        return PresetSummary(id, name, created, result is PresetLoadResult.Loaded, issue)
    }

    private fun fileOf(id: String): File = File(dir, "$id.json")
}
