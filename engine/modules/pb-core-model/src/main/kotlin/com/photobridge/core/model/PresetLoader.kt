package com.photobridge.core.model

sealed interface PresetLoadResult {
    data class Loaded(
        val document: PresetDocument,
    ) : PresetLoadResult

    data class Unsupported(
        val reason: String,
        val document: PresetDocument? = null,
    ) : PresetLoadResult

    data class Invalid(
        val reason: String,
    ) : PresetLoadResult
}

object PresetLoader {
    fun load(text: String): PresetLoadResult {
        if (text.toByteArray(Charsets.UTF_8).size > PresetDocument.MAX_BYTES) {
            return PresetLoadResult.Invalid("预设文件超过 1 MB")
        }
        val root =
            try {
                FrozenJson.parse(text) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: return PresetLoadResult.Invalid("预设文件不是有效的 JSON")
        val format = (root["format"] as? JsonString)?.value
        if (format != PresetDocument.FORMAT) return PresetLoadResult.Invalid("预设格式不受支持")
        val schema =
            (root["schema"] as? JsonNumber)?.value?.let { runCatching { it.intValueExact() }.getOrNull() }
                ?: return PresetLoadResult.Invalid("预设缺少有效的版本号")
        if (schema < 1) return PresetLoadResult.Invalid("预设版本号无效")
        if (schema > PresetDocument.CURRENT_SCHEMA) {
            val document = runCatching { PresetDocument.parse(text) }.getOrNull()
            return PresetLoadResult.Unsupported(
                "预设由更新版本的应用创建（schema $schema），当前最高支持 schema ${PresetDocument.CURRENT_SCHEMA}，请升级应用",
                document,
            )
        }
        val document =
            try {
                PresetDocument.parse(text)
            } catch (error: Exception) {
                return PresetLoadResult.Invalid("预设内容无法读取：${error.message?.take(80) ?: "格式错误"}")
            }
        if (!document.supported) return PresetLoadResult.Invalid("预设内容与当前版本不兼容")
        return PresetLoadResult.Loaded(document)
    }
}
