package com.photobridge.app.prototype.data

import android.content.Context
import android.util.AtomicFile
import android.util.LruCache
import com.photobridge.core.model.dcp.DcpAsset
import com.photobridge.core.model.dcp.DcpDualIlluminant
import com.photobridge.core.model.dcp.DcpParser
import com.photobridge.core.model.dcp.DcpProfile
import com.photobridge.core.model.dcp.DcpReference
import com.photobridge.core.model.dcp.DcpValidation
import java.io.File
import java.security.MessageDigest
import java.util.UUID

internal class DcpLibrary(context: Context) {
    private data class Entry(
        val asset: DcpAsset,
        val matrixMix: Double,
        val matrixMixReason: String,
        val builtin: Boolean,
    )

    private val assets = context.assets
    private val directory = File(context.filesDir, "dcp")
    private val cache = LruCache<String, DcpProfile>(2)
    private val bundled by lazy {
        assets.list("dcp").orEmpty().filter { it.endsWith(".dcp", ignoreCase = true) }.sorted()
            .mapNotNull { filename ->
                runCatching {
                    val bytes = assets.open("dcp/$filename").use { it.readBytes() }
                    val profile = parse(bytes)
                    entry(bytes, profile, filename.substringBeforeLast('.')) to profile
                }.getOrNull()
            }.associateBy { it.first.asset.hash }
    }
    private val imported by lazy {
        directory.listFiles().orEmpty().filter { it.isFile && it.extension == "dcp" }
            .mapNotNull { file ->
                runCatching {
                    val bytes = read(file)
                    val entry = entry(bytes, parse(bytes))
                    check(file.nameWithoutExtension == entry.asset.hash)
                    entry.asset.hash to entry
                }.getOrNull()
            }.toMap().toMutableMap()
    }

    @Synchronized
    fun install(bytes: ByteArray): ResourceInstall {
        val profile = parse(bytes)
        val entry = entry(bytes, profile)
        val hash = entry.asset.hash
        if (hash in bundled) return ResourceInstall.DUPLICATE
        if (hash in imported) {
            if (isArchived(hash)) {
                setArchived(hash, false)
                return ResourceInstall.RESTORED
            }
            return ResourceInstall.DUPLICATE
        }
        check(directory.isDirectory || directory.mkdirs()) { "无法创建 DCP 资源目录" }
        val file = AtomicFile(File(directory, "$hash.dcp"))
        val output = file.startWrite()
        try {
            output.write(bytes)
            file.finishWrite(output)
        } catch (error: Exception) {
            file.failWrite(output)
            throw error
        }
        imported[hash] = entry
        cache.put(hash, profile)
        return ResourceInstall.INSTALLED
    }

    @Synchronized
    fun installed(archived: Boolean = false): List<DcpAsset> =
        imported.values.map { it.asset }.filter { isArchived(it.hash) == archived }.sortedBy { it.name }

    private fun archiveMarker(hash: String) = File(directory, "$hash.archived")
    private fun isArchived(hash: String) = archiveMarker(hash).isFile

    @Synchronized
    fun setArchived(hash: String, archived: Boolean) {
        check(hash in imported) { "DCP 不存在" }
        val marker = archiveMarker(hash)
        if (archived) {
            check(marker.isFile || marker.createNewFile()) { "无法删除 DCP" }
        } else {
            check(!marker.exists() || marker.delete()) { "无法恢复 DCP" }
        }
    }

    @Synchronized
    fun profilesFor(make: String, model: String): List<DcpReference> =
        (bundled.values.map { it.first } + imported.values.filterNot { isArchived(it.asset.hash) })
            .distinctBy { it.asset.hash }
            .filter { DcpValidation.matchesModel(it.asset.cameraModel, make, model) }
            .sortedBy { it.asset.name }
            .map { entry ->
                val asset = entry.asset
                DcpReference(
                    versionId = asset.versionId,
                    hash = asset.hash,
                    name = asset.name,
                    cameraModel = asset.cameraModel,
                    sourceMake = make,
                    sourceModel = model,
                    matrixMix = entry.matrixMix,
                    reason = if (entry.builtin) "BUILTIN_EXACT_MODEL" else "USER_EXACT_MODEL",
                    matrixMixReason = entry.matrixMixReason,
                )
            }

    @Synchronized
    fun resolve(versionId: String, hash: String): DcpProfile {
        bundled[hash]?.let { (entry, profile) ->
            if (entry.asset.versionId == versionId) return profile
        }
        check(imported[hash]?.asset?.versionId == versionId) { "DCP 资产不存在或版本不匹配" }
        return cache.get(hash) ?: run {
            val bytes = read(File(directory, "$hash.dcp"))
            check(digest(bytes) == hash) { "DCP 内容校验失败" }
            parse(bytes).also { cache.put(hash, it) }
        }
    }

    private fun parse(bytes: ByteArray): DcpProfile = DcpParser.parse(bytes).also(DcpValidation::validate)

    private fun read(file: File): ByteArray {
        require(file.length() in 10..DcpParser.MAX_BYTES.toLong()) { "DCP 文件大小无效" }
        return file.readBytes()
    }

    private fun entry(bytes: ByteArray, profile: DcpProfile, builtinName: String? = null): Entry =
        Entry(
            asset = DcpAsset(
                versionId = UUID.nameUUIDFromBytes(bytes).toString(),
                hash = digest(bytes),
                name = builtinName ?: profile.profileName,
                cameraModel = checkNotNull(profile.cameraModel),
            ),
            matrixMix = DcpDualIlluminant.defaultMix(profile),
            matrixMixReason = DcpDualIlluminant.defaultReason(profile),
            builtin = builtinName != null,
        )

    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
