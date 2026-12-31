package com.photobridge.app.prototype.data

import android.content.Context
import android.util.AtomicFile
import com.photobridge.core.model.CubeLut
import com.photobridge.core.model.LutAsset
import com.photobridge.core.model.LutFormat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class LutLibrary(context: Context) {

    data class Entry(
        val asset: LutAsset,
        val file: String,
        val addedAt: Long,
        val archived: Boolean = false,
    )

    private val dir = File(context.filesDir, "luts")
    private val indexFile = File(dir, "index.json")
    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>()
    private val parsed = object : LinkedHashMap<String, CubeLut>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CubeLut>?) = size > 4
    }

    init {
        dir.mkdirs()
        loadIndex()
    }

    fun installed(): List<LutAsset> = synchronized(lock) {
        entries.values.filterNot { it.archived }.map { it.asset }
    }

    fun archived(): List<LutAsset> = synchronized(lock) {
        entries.values.filter { it.archived }.map { it.asset }
    }

    enum class InstallStatus { INSTALLED, ALREADY_INSTALLED, RESTORED }

    data class InstallResult(val asset: LutAsset, val status: InstallStatus)


    fun entry(versionId: String): Entry? = synchronized(lock) { entries[versionId] }

    fun find(
        versionId: String,
        hash: String,
    ): LutAsset? = synchronized(lock) {
        entries[versionId]?.asset?.takeIf { it.contentHash == hash }
    }

    private fun loadIndex() {
        synchronized(lock) {
            runCatching {
                val array = JSONArray(AtomicFile(indexFile).readFully().toString(Charsets.UTF_8))
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    val versionId = item.getString("versionId")
                    val file = item.getString("file")
                    val format = runCatching { LutFormat.valueOf(item.getString("format")) }.getOrDefault(LutFormat.CUBE)
                    val asset =
                        LutAsset(
                            versionId = versionId,
                            name = item.getString("name"),
                            contentHash = item.getString("hash"),
                            size = item.getInt("size"),
                            format = format,
                        )
                    if (File(dir, file).isFile) {
                        entries[versionId] = Entry(asset, file, item.optLong("addedAt"), item.optBoolean("archived"))
                    }
                }
            }
        }
    }

    private fun persistIndex() {
        synchronized(lock) {
            val array = JSONArray()
            entries.values.forEach { entry ->
                array.put(
                    JSONObject()
                        .put("versionId", entry.asset.versionId)
                        .put("name", entry.asset.name)
                        .put("hash", entry.asset.contentHash)
                        .put("size", entry.asset.size)
                        .put("format", entry.asset.format.name)
                        .put("file", entry.file)
                        .put("addedAt", entry.addedAt)
                        .put("archived", entry.archived),
                )
            }
            val atomic = AtomicFile(indexFile)
            val output = atomic.startWrite()
            try {
                output.write(array.toString().toByteArray(Charsets.UTF_8))
                atomic.finishWrite(output)
            } catch (error: Exception) {
                atomic.failWrite(output)
                throw error
            }
        }
    }

    fun install(
        bytes: ByteArray,
        name: String,
    ): InstallResult {
        require(bytes.isNotEmpty() && bytes.size <= CubeLut.MAX_BYTES) { "LUT 文件为空或超过 16MB" }
        val (lut, format) =
            if (LutPng.isPng(bytes)) {
                LutPng.decode(bytes)
            } else {
                val text = runCatching { bytes.toString(Charsets.UTF_8).removePrefix("\uFEFF").trimStart() }
                    .getOrElse { error("无法读取 LUT 文本") }
                val headers = text.lineSequence().map { line ->
                    line.substringBefore('#').trimStart().takeWhile { !it.isWhitespace() }
                }.filter { it == "LUT_3D_SIZE" || it == "LUT_1D_SIZE" }.toSet()
                val fmt = when (headers) {
                    setOf("LUT_3D_SIZE") -> LutFormat.CUBE
                    setOf("LUT_1D_SIZE") -> LutFormat.CUBE_1D
                    setOf("LUT_3D_SIZE", "LUT_1D_SIZE") -> error("暂不支持同时含 1D 和 3D 段的 .cube")
                    else -> error("仅支持 .cube 3D LUT、曲线 LUT 或 PNG LUT")
                }
                val decoded =
                    when (fmt) {
                        LutFormat.CUBE -> CubeLut.parse(bytes)
                        else -> CubeLut.parseCurve33(bytes)
                    }
                decoded to fmt
            }
        val hash = PortraitAssets.sha256(bytes)
        synchronized(lock) {
            entries.values.firstOrNull { it.asset.contentHash == hash && it.asset.format == format }?.let {
                if (it.archived) {
                    setArchived(it.asset.versionId, false)
                    return InstallResult(it.asset, InstallStatus.RESTORED)
                }
                return InstallResult(it.asset, InstallStatus.ALREADY_INSTALLED)
            }
            val versionId = UUID.randomUUID().toString()
            val png = format == LutFormat.IMAGE_STRIP || format == LutFormat.IMAGE_TILED
            val file = if (png) "$versionId.png" else "$versionId.cube"
            val target = File(dir, file)
            val asset =
                LutAsset(
                    versionId = versionId,
                    name = name.take(120).ifBlank { "用户 LUT" },
                    contentHash = hash,
                    size = lut.size,
                    format = format,
                )
            try {
                val atomic = AtomicFile(target)
                val output = atomic.startWrite()
                try {
                    output.write(bytes)
                    atomic.finishWrite(output)
                } catch (error: Exception) {
                    atomic.failWrite(output)
                    throw error
                }
                entries[versionId] = Entry(asset, file, System.currentTimeMillis())
                persistIndex()
            } catch (error: Exception) {
                entries.remove(versionId)
                target.delete()
                throw error
            }
            parsed[versionId + hash] = lut
            return InstallResult(asset, InstallStatus.INSTALLED)
        }
    }

    fun resolve(
        versionId: String,
        expectedHash: String,
    ): CubeLut {
        synchronized(lock) {
            parsed[versionId + expectedHash]?.let { return it }
        }
        val entry = entry(versionId) ?: error("LUT 资产不存在")
        require(entry.asset.contentHash == expectedHash) { "LUT 内容哈希不匹配" }
        val file = File(dir, entry.file)
        require(file.isFile) { "LUT 文件缺失" }
        val bytes = file.readBytes()
        require(PortraitAssets.sha256(bytes) == expectedHash) { "LUT 文件已损坏" }
        val lut =
            when (entry.asset.format) {
                LutFormat.CUBE -> CubeLut.parse(bytes)
                LutFormat.CUBE_1D -> CubeLut.parseCurve33(bytes)
                else -> LutPng.decode(bytes).first
            }
        synchronized(lock) { parsed[versionId + expectedHash] = lut }
        return lut
    }

    fun setArchived(versionId: String, archived: Boolean) {
        synchronized(lock) {
            val entry = entries[versionId] ?: error("LUT 资产不存在")
            if (entry.archived == archived) return
            entries[versionId] = entry.copy(archived = archived)
            try {
                persistIndex()
            } catch (error: Exception) {
                entries[versionId] = entry
                throw error
            }
        }
    }
}
