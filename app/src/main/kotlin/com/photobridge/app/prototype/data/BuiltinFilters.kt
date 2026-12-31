package com.photobridge.app.prototype.data

import android.content.res.AssetManager
import com.photobridge.core.model.CubeLut
import com.photobridge.core.model.LutAsset
import com.photobridge.core.model.LutFormat
import org.json.JSONObject
import java.util.UUID

class BuiltinFilters(private val assets: AssetManager) {

    data class Entry(
        val id: String,
        val name: String,
        val category: String,
        val group: String,
        val thumb: String,
        val lutId: String,
    ) {
        val versionId: String get() = versionIdOf(lutId)
    }

    private class Decoded(
        val lut: CubeLut,
        val hash: String,
        val format: LutFormat,
    )

    private val catalog: List<Entry> = loadCatalog()
    private val byVersion = catalog.associateBy { it.versionId }
    private val lock = Any()
    private val cache = object : LinkedHashMap<String, CubeLut>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CubeLut>?) = size > 4
    }

    fun entries(): List<Entry> = catalog

    fun thumbnail(entry: Entry): ByteArray? =
        runCatching { assets.open(entry.thumb).use { it.readBytes() } }.getOrNull()

    fun materialize(filterId: String): LutAsset {
        val entry = catalog.firstOrNull { it.id == filterId } ?: error("内置滤镜不存在：$filterId")
        return materialize(entry)
    }

    fun find(
        versionId: String,
        expectedHash: String,
    ): LutAsset? {
        val entry = byVersion[versionId] ?: return null
        return runCatching { materialize(entry) }.getOrNull()?.takeIf { it.contentHash == expectedHash }
    }

    fun resolve(
        versionId: String,
        expectedHash: String,
    ): CubeLut? {
        val entry = byVersion[versionId] ?: return null
        synchronized(lock) { cache[versionId + expectedHash]?.let { return it } }
        val decoded = decode(entry)
        require(decoded.hash == expectedHash) { "内置 LUT 内容哈希不匹配" }
        synchronized(lock) { cache[versionId + expectedHash] = decoded.lut }
        return decoded.lut
    }

    private fun materialize(entry: Entry): LutAsset {
        val decoded = decode(entry)
        synchronized(lock) { cache[entry.versionId + decoded.hash] = decoded.lut }
        return LutAsset(entry.versionId, entry.name, decoded.hash, decoded.lut.size, decoded.format)
    }

    private fun decode(entry: Entry): Decoded {
        val path = lutPath(entry) ?: error("缺少内置 LUT 文件：${entry.lutId}")
        val bytes = assets.open(path).use { it.readBytes() }
        val lut: CubeLut
        val format: LutFormat
        if (path.endsWith(".cube")) {
            val curve = bytes.toString(Charsets.UTF_8).contains("LUT_1D_SIZE")
            lut = if (curve) CubeLut.parseCurve33(bytes) else CubeLut.parse(bytes)
            format = if (curve) LutFormat.CUBE_1D else LutFormat.CUBE
        } else {
            val png = LutPng.decode(bytes)
            lut = png.first
            format = png.second
        }
        return Decoded(lut, PortraitAssets.sha256(bytes), format)
    }

    private fun lutPath(entry: Entry): String? =
        listOf(".cube", ".png").map { "luts/${entry.lutId}$it" }.firstOrNull { path ->
            runCatching { assets.open(path).close() }.isSuccess
        }

    private fun loadCatalog(): List<Entry> = runCatching {
        val text = assets.open("filters/catalog.json").bufferedReader().use { it.readText() }
        val array = JSONObject(text).getJSONArray("entries")
        buildList {
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                if (!item.optBoolean("available", true)) continue
                val lut = item.getString("lut")
                if (!lut.startsWith("builtin:")) continue
                val rawGroup = item.optString("group")
                add(
                    Entry(
                        id = item.getString("id"),
                        name = item.getString("name"),
                        category = item.getString("category"),
                        group = rawGroup.substringAfter('|').ifBlank { "其他" },
                        thumb = item.getString("thumb"),
                        lutId = lut.removePrefix("builtin:"),
                    ),
                )
            }
        }
    }.getOrDefault(emptyList())

    companion object {
        fun versionIdOf(lutId: String): String =
            UUID.nameUUIDFromBytes("photobridge.builtin.filter:$lutId".toByteArray(Charsets.UTF_8)).toString()
    }
}
