package com.photobridge.app.prototype.data

import android.content.Context
import com.photobridge.core.model.PortraitAnalysisAsset
import com.photobridge.core.model.PortraitAnalysisAssetPort
import com.photobridge.core.model.PortraitAnalysisData
import com.photobridge.core.model.PortraitAnalysisPacket
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

class PortraitAssets(context: Context) : PortraitAnalysisAssetPort {

    data class Entry(
        val versionId: String,
        val name: String,
        val hash: String,
        val sourceHash: String,
        val baseWidth: Int,
        val baseHeight: Int,
        val faceIds: List<String>,
        val createdAt: Long,
        val viewport: String,
    )

    private val dir = File(context.filesDir, "portrait")
    private val indexFile = File(dir, "index.json")
    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>()
    private val dataCache = object : LinkedHashMap<String, PortraitAnalysisData>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, PortraitAnalysisData>?) = size > 3
    }

    init {
        dir.mkdirs()
        loadIndex()
    }

    fun entry(versionId: String): Entry? = synchronized(lock) { entries[versionId] }

    fun latest(): Entry? = synchronized(lock) { entries.values.maxByOrNull { it.createdAt } }

    private fun loadIndex() {
        synchronized(lock) {
            if (!indexFile.isFile) return
            runCatching {
                val array = JSONArray(indexFile.readText())
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    val entry =
                        Entry(
                            versionId = item.getString("versionId"),
                            name = item.getString("name"),
                            hash = item.getString("hash"),
                            sourceHash = item.getString("sourceHash"),
                            baseWidth = item.getInt("baseWidth"),
                            baseHeight = item.getInt("baseHeight"),
                            faceIds =
                                item.getJSONArray("faceIds").let { ids ->
                                    List(ids.length()) { ids.getString(it) }
                                },
                            createdAt = item.optLong("createdAt"),
                            viewport = item.optString("viewport"),
                        )
                    if (File(dir, "${entry.hash}.pbpa").isFile) entries[entry.versionId] = entry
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
                        .put("versionId", entry.versionId)
                        .put("name", entry.name)
                        .put("hash", entry.hash)
                        .put("sourceHash", entry.sourceHash)
                        .put("baseWidth", entry.baseWidth)
                        .put("baseHeight", entry.baseHeight)
                        .put("faceIds", JSONArray(entry.faceIds))
                        .put("createdAt", entry.createdAt)
                        .put("viewport", entry.viewport),
                )
            }
            dir.mkdirs()
            val temp = File(dir, "index.json.tmp")
            temp.writeText(array.toString())
            if (!temp.renameTo(indexFile)) {
                indexFile.writeText(array.toString())
                temp.delete()
            }
        }
    }

    override fun install(
        name: String,
        data: PortraitAnalysisData,
        isCurrent: () -> Boolean,
    ): PortraitAnalysisAsset {
        require(isCurrent())
        val bytes = PortraitAnalysisPacket.encode(data)
        val hash = sha256(bytes)
        synchronized(lock) {
            entries.values.firstOrNull { it.hash == hash }?.let { existing ->
                return PortraitAnalysisAsset(existing.versionId, existing.name, existing.hash)
            }
            val versionId = UUID.randomUUID().toString()
            val target = File(dir, "$hash.pbpa")
            val temp = File(dir, "$hash.pbpa.tmp")
            temp.writeBytes(bytes)
            if (!temp.renameTo(target) && !target.isFile) {
                target.writeBytes(bytes)
                temp.delete()
            }
            val entry =
                Entry(
                    versionId = versionId,
                    name = name.take(200).ifBlank { "人像分析" },
                    hash = hash,
                    sourceHash = data.sourceHash,
                    baseWidth = data.baseWidth,
                    baseHeight = data.baseHeight,
                    faceIds = data.faces.map { it.id },
                    createdAt = System.currentTimeMillis(),
                    viewport = "",
                )
            entries[versionId] = entry
            dataCache[hash] = data
            persistIndex()
            return PortraitAnalysisAsset(versionId, entry.name, hash)
        }
    }

    fun recordViewport(
        versionId: String,
        viewport: String,
    ) {
        synchronized(lock) {
            val entry = entries[versionId] ?: return
            entries[versionId] = entry.copy(viewport = viewport)
            persistIndex()
        }
    }

    override fun resolve(
        versionId: String,
        expectedHash: String,
        isCurrent: () -> Boolean,
    ): PortraitAnalysisData {
        require(isCurrent())
        val entry = entry(versionId) ?: error("Portrait analysis version is not installed")
        require(entry.hash == expectedHash) { "Portrait analysis content hash differs" }
        synchronized(lock) {
            dataCache[expectedHash]?.let {
                require(isCurrent())
                require(it.sourceHash == entry.sourceHash) { "Portrait analysis source identity differs" }
                return it
            }
        }
        val file = File(dir, "${entry.hash}.pbpa")
        require(file.isFile) { "Portrait analysis payload is missing" }
        val bytes = file.readBytes()
        require(sha256(bytes) == expectedHash) { "Portrait analysis payload is corrupt" }
        if (!isCurrent()) error("Portrait analysis read cancelled")
        val data = PortraitAnalysisPacket.decode(bytes)
        require(data.sourceHash == entry.sourceHash) { "Portrait analysis source identity differs" }
        synchronized(lock) { dataCache[expectedHash] = data }
        return data
    }

    companion object {
        fun sha256(bytes: ByteArray): String =
            MessageDigest
                .getInstance("SHA-256")
                .digest(bytes)
                .joinToString("") { "%02x".format(it) }

        fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(16384)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    digest.update(buffer, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
