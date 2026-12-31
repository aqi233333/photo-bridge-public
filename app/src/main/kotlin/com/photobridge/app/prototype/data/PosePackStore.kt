package com.photobridge.app.prototype.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.AtomicFile
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.util.UUID

internal fun poseDirectory(root: File, id: String): File? {
    if (id.isBlank() || id == "." || id == ".." || '/' in id || '\\' in id || '\u0000' in id) return null
    return runCatching {
        val parent = root.canonicalFile
        File(parent, id).takeIf { it.canonicalFile == it && it.parentFile == parent && it.isDirectory }
    }.getOrNull()
}

internal fun File.containsPose(path: String): Boolean = runCatching {
    val file = File(path)
    file.isAbsolute && file.parentFile?.canonicalFile == this &&
        file.canonicalFile == File(this, file.name) && file.isFile
}.getOrDefault(false)

class PosePackStore(private val context: Context) {
    private val rootDir = File(context.filesDir, "poses")
    private val indexFile = File(rootDir, "index.json")
    @Synchronized
    fun packs(): List<PosePack> = loadCustom()

    suspend fun importImages(
        uris: List<Uri>,
        onImageSaved: (Int) -> Unit,
    ): Result<InstallResult> = withContext(Dispatchers.IO) {
        runCatching { synchronized(this@PosePackStore) { importImagesInternal(uris, onImageSaved) } }
    }

    suspend fun importZppose(uri: Uri, name: String): Result<InstallResult> = withContext(Dispatchers.IO) {
        runCatching { synchronized(this@PosePackStore) { importZpposeInternal(uri, name) } }
    }

    @Synchronized
    fun delete(packId: String): Boolean {
        val custom = loadCustom()
        if (custom.none { it.id == packId }) return false
        val directory = poseDirectory(rootDir, packId) ?: return false
        saveCustom(custom.filterNot { it.id == packId })
        return directory.deleteRecursively()
    }

    @Synchronized
    fun deleteView(packId: String, viewId: String): Boolean {
        val custom = loadCustom()
        val pack = custom.firstOrNull { it.id == packId } ?: return false
        val view = pack.views.firstOrNull { it.id == viewId } ?: return false
        if (pack.views.size == 1) return delete(packId)
        saveCustom(custom.map { if (it.id == packId) it.copy(views = it.views.filterNot { v -> v.id == viewId }) else it })
        val image = view.artwork as? PoseArtwork.ImageFile
        if (image != null) {
            val file = File(image.absolutePath)
            val directory = poseDirectory(rootDir, packId) ?: return false
            if (file.canonicalFile.parentFile == directory) file.delete()
        }
        return true
    }

    data class InstallResult(val pack: PosePack, val alreadyInstalled: Boolean = false)

    private fun importImagesInternal(uris: List<Uri>, onImageSaved: (Int) -> Unit): InstallResult {
        if (uris.isEmpty()) error("未选择图片")
        require(uris.size <= MAX_IMAGES) { "一次最多导入 $MAX_IMAGES 张姿势图片" }
        val resolver = context.contentResolver
        val names = uris.mapIndexed { index, uri ->
            resolver.resourceDisplayName(uri).ifBlank { "image_${index + 1}" }
        }
        val plan = planPoseImport(names)
        val packId = UUID.randomUUID().toString()
        val dir = File(rootDir, packId)
        if (!dir.mkdirs()) error("无法创建姿势包目录")
        try {
            var totalBytes = 0
            val views = plan.views.mapIndexed { index, planned ->
                val bytes = resolver.readResourceBytes(uris[planned.sourceIndex], MAX_IMAGE_BYTES)
                totalBytes += bytes.size
                require(totalBytes <= MAX_BATCH_BYTES) { "所选图片合计超过 128 MiB" }
                val dest = writePoseImage(bytes, dir, "pose_${index + 1}", names[planned.sourceIndex], MAX_IMAGE_EDGE)
                onImageSaved(index + 1)
                PoseView(
                    id = "v${index + 1}",
                    label = planned.label,
                    artwork = PoseArtwork.ImageFile(dest.absolutePath),
                )
            }
            val pack = PosePack(
                id = packId,
                name = plan.packName.take(60).ifBlank { "导入的姿势" },
                views = views,
                builtin = false,
            )
            saveCustom(loadCustom() + pack)
            return InstallResult(pack)
        } catch (error: Exception) {
            dir.deleteRecursively()
            throw error
        }
    }

    private fun importZpposeInternal(uri: Uri, name: String): InstallResult {
        val bytes = context.contentResolver.readResourceBytes(uri, Zppose.MAX_BYTES)
        val bundle = Zppose.parse(bytes) ?: error("不是有效的 .zppose 姿势包（格式或校验失败）")
        val custom = loadCustom()
        val existing = custom.firstOrNull { pack ->
            val artwork = pack.views.firstOrNull()?.artwork as? PoseArtwork.ZpposeEntry
                ?: return@firstOrNull false
            val file = File(artwork.bundlePath)
            file.isFile && file.length() == bytes.size.toLong() &&
                try {
                    file.inputStream().buffered().use { input ->
                        bytes.all { input.read() == (it.toInt() and 0xff) } && input.read() == -1
                    }
                } catch (_: java.io.IOException) {
                    false
                }
        }
        if (existing != null) return InstallResult(existing, alreadyInstalled = true)
        val packId = UUID.randomUUID().toString()
        val dir = File(rootDir, packId)
        if (!dir.mkdirs()) error("无法创建姿势包目录")
        try {
            val bundleFile = File(dir, "bundle.zppose")
            bundleFile.writeBytes(bytes)
            val views = bundle.entries.map { entry ->
                PoseView(
                    id = "z${entry.index}",
                    label = poseDisplayName(entry.name).ifBlank { "姿势 ${entry.index + 1}" },
                    artwork = PoseArtwork.ZpposeEntry(bundleFile.absolutePath, entry.index),
                )
            }
            val pack = PosePack(
                id = packId,
                name = stripZpposeExtension(name).take(60).ifBlank { "导入的姿势包" },
                views = views,
                builtin = false,
            )
            saveCustom(custom + pack)
            return InstallResult(pack)
        } catch (error: Exception) {
            dir.deleteRecursively()
            throw error
        }
    }

    private fun writePoseImage(bytes: ByteArray, dir: File, stem: String, sourceName: String, maxEdge: Int): File {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val isPng = when (bounds.outMimeType) {
            "image/png" -> true
            "image/jpeg" -> false
            else -> error("只支持有效的 PNG/JPG 图片：$sourceName")
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) error("图片无法解码：$sourceName")
        val dest = File(dir, "$stem.${if (isPng) "png" else "jpg"}")
        val orientation = if (isPng) {
            ExifInterface.ORIENTATION_NORMAL
        } else {
            readExifOrientation(bytes)
        }
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (longest / sample > maxEdge) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: error("图片无法解码：${dest.name}")
        var bitmap = decoded
        try {
            if (longest <= maxEdge && orientation == ExifInterface.ORIENTATION_NORMAL) {
                dest.writeBytes(bytes)
                return dest
            }
            bitmap = applyExifOrientation(decoded, orientation)
            val format = if (isPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            val quality = if (isPng) 100 else 92
            dest.outputStream().use { output ->
                if (!bitmap.compress(format, quality, output)) error("图片保存失败：${dest.name}")
            }
            return dest
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
            if (bitmap !== decoded && !decoded.isRecycled) decoded.recycle()
        }
    }

    private fun readExifOrientation(bytes: ByteArray): Int = runCatching {
        ExifInterface(ByteArrayInputStream(bytes))
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun loadCustom(): List<PosePack> {
        if (!indexFile.isFile) return emptyList()
        return runCatching {
            val root = JSONObject(AtomicFile(indexFile).readFully().toString(Charsets.UTF_8))
            if (root.optInt("version") != INDEX_VERSION) return emptyList()
            val array = root.optJSONArray("packs") ?: return emptyList()
            val result = ArrayList<PosePack>()
            for (i in 0 until array.length()) {
                val packObject = array.optJSONObject(i) ?: continue
                val id = packObject.optString("id")
                val directory = poseDirectory(rootDir, id) ?: continue
                val name = packObject.optString("name").ifBlank { "导入的姿势" }
                val viewArray = packObject.optJSONArray("views") ?: JSONArray()
                val views = ArrayList<PoseView>()
                for (j in 0 until viewArray.length()) {
                    val viewObject = viewArray.optJSONObject(j) ?: continue
                    val viewId = viewObject.optString("id").ifBlank { "v${j + 1}" }
                    val label = viewObject.optString("label").ifBlank { "视角 ${j + 1}" }
                    when (viewObject.optString("type")) {
                        "image" -> {
                            val path = viewObject.optString("path")
                            if (path.isNotBlank() && directory.containsPose(path)) {
                                views += PoseView(viewId, label, PoseArtwork.ImageFile(path))
                            }
                        }
                        "zppose" -> {
                            val path = viewObject.optString("bundle")
                            val viewIndex = viewObject.optInt("index", -1)
                            if (path.isNotBlank() && viewIndex >= 0 && directory.containsPose(path)) {
                                views += PoseView(viewId, label, PoseArtwork.ZpposeEntry(path, viewIndex))
                            }
                        }
                    }
                }
                if (views.isNotEmpty()) result += PosePack(id, name, views, builtin = false)
            }
            result
        }.getOrDefault(emptyList())
    }

    private fun saveCustom(packs: List<PosePack>) {
        val root = JSONObject()
        root.put("version", INDEX_VERSION)
        val packArray = JSONArray()
        packs.filterNot { it.builtin }.forEach { pack ->
            val packObject = JSONObject()
            packObject.put("id", pack.id)
            packObject.put("name", pack.name)
            val viewArray = JSONArray()
            pack.views.forEach { view ->
                val viewObject = JSONObject()
                viewObject.put("id", view.id)
                viewObject.put("label", view.label)
                when (val artwork = view.artwork) {
                    is PoseArtwork.ImageFile -> {
                        viewObject.put("type", "image")
                        viewObject.put("path", artwork.absolutePath)
                    }
                    is PoseArtwork.ZpposeEntry -> {
                        viewObject.put("type", "zppose")
                        viewObject.put("bundle", artwork.bundlePath)
                        viewObject.put("index", artwork.index)
                    }
                }
                viewArray.put(viewObject)
            }
            packObject.put("views", viewArray)
            packArray.put(packObject)
        }
        root.put("packs", packArray)
        if (!rootDir.exists() && !rootDir.mkdirs()) error("无法创建姿势目录")
        val atomic = AtomicFile(indexFile)
        val output = atomic.startWrite()
        try {
            output.write(root.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(output)
        } catch (error: Exception) {
            atomic.failWrite(output)
            throw error
        }
    }

    private fun stripZpposeExtension(name: String): String =
        if (name.lowercase().endsWith(".zppose")) name.dropLast(7).trim()
        else name.substringBeforeLast('.').trim()

    companion object {
        private const val INDEX_VERSION = 1
        private const val MAX_IMAGES = 32
        private const val MAX_BATCH_BYTES = 128 * 1024 * 1024
        private const val MAX_IMAGE_EDGE = 1600
        private const val MAX_IMAGE_BYTES = 24 * 1024 * 1024
    }
}
