package com.photobridge.app.prototype.data

import android.content.Context
import com.photobridge.app.prototype.domain.Photo
import com.photobridge.app.prototype.domain.Recipe
import com.photobridge.app.prototype.domain.FrameTemplate
import com.photobridge.app.prototype.domain.Watermark
import com.photobridge.core.model.RecipeDocument
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

internal class ProjectSyncPending(cause: Throwable? = null) :
    java.io.IOException("配方已保存到本机，项目同步待重试", cause)

internal interface RecipeStorage {
    val available: Boolean
    val configured: Boolean get() = available
    fun read(photo: Photo): String?
    fun write(photo: Photo, json: String): Boolean
    fun writeIfAbsent(photo: Photo, json: String): Boolean
    fun delete(photo: Photo)
}

internal fun replaceLocalFile(target: File, text: String) {
    val parent = requireNotNull(target.parentFile)
    parent.mkdirs()
    val temp = File.createTempFile("save-", ".tmp", parent)
    try {
        temp.outputStream().use {
            it.write(text.toByteArray())
            it.fd.sync()
        }
        java.nio.file.Files.move(temp.toPath(), target.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
            java.nio.file.StandardCopyOption.REPLACE_EXISTING)
    } finally {
        temp.delete()
    }
}

class RecipeRepository internal constructor(
    private val dir: File,
    private val projectEdits: RecipeStorage? = null,
) {
    constructor(context: Context, projectEdits: ProjectEdits? = null) :
        this(File(context.filesDir, "recipes"), projectEdits)

    @Synchronized
    fun load(photo: Photo): Recipe? {
        val pending = pendingFile(photo)
        if (pending.isFile) runCatching { parse(pending.readText()) }.getOrNull()?.let { return it }
        projectEdits?.read(photo)?.let { text ->
            parse(text)?.let { return it }
        }
        val file = fileOf(photo)
        if (!file.isFile) return null
        return runCatching { parse(file.readText()) }.getOrNull()
    }

    @Synchronized
    fun rebuild(photo: Photo) {
        val json = encode(photo, Recipe(), RecipeDocument.empty())
        persist(photo, json)
    }

    @Synchronized
    fun save(photo: Photo, recipe: Recipe) {
        persist(photo, encode(photo, recipe))
    }

    private fun persist(photo: Photo, json: String) {
        val pending = pendingFile(photo)
        val edits = projectEdits
        if (edits?.configured != true && !pending.exists()) {
            replaceLocalFile(fileOf(photo), json)
            return
        }
        replaceLocalFile(pending, json)
        if (edits?.available == true) {
            val synced = try {
                syncPending(photo, pending, edits, json)
            } catch (failure: Exception) {
                throw ProjectSyncPending(failure)
            }
            if (!synced) throw ProjectSyncPending()
        }
    }

    private fun syncPending(photo: Photo, pending: File, edits: RecipeStorage, encoded: String? = null): Boolean {
        val json = encoded ?: pending.readText()
        if (encoded == null && parse(json) == null) return false
        if (!edits.write(photo, json)) return false
        java.nio.file.Files.move(pending.toPath(), fileOf(photo).toPath(),
            java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        return true
    }

    @Synchronized
    fun delete(photo: Photo) {
        pendingFile(photo).delete()
        fileOf(photo).delete()
        projectEdits?.delete(photo)
    }

    @Synchronized
    fun syncToProject(photos: List<Photo>): Int {
        val edits = projectEdits?.takeIf { it.available } ?: return 0
        return photos.count { photo ->
            val pending = pendingFile(photo)
            if (pending.isFile) return@count runCatching { syncPending(photo, pending, edits) }.getOrDefault(false)
            val file = fileOf(photo)
            file.isFile && runCatching { edits.writeIfAbsent(photo, file.readText()) }.getOrDefault(false)
        }
    }

    private fun encode(
        photo: Photo,
        recipe: Recipe,
        document: RecipeDocument = RecipeCodec.toDocument(recipe),
    ): String =
        JSONObject()
            .put("schema", 1)
            .put(
                "photo",
                JSONObject()
                    .put("name", photo.name)
                    .put("size", photo.sizeBytes)
                    .put("mtime", photo.createdAt),
            )
            .put("recipe", JSONObject(document.canonicalJson))
            .put(
                "app",
                JSONObject().put(
                    "watermark",
                    JSONObject()
                        .put("enabled", recipe.watermark.enabled)
                        .put("text", recipe.watermark.text)
                        .put("template", recipe.watermark.template?.name)
                        .put("adjustments", JSONObject().apply {
                            recipe.watermark.adjustments.forEach { (template, settings) ->
                                put(template.name, JSONObject().apply {
                                    template.controls.forEach { put(it.name, settings.value(it)) }
                                })
                            }
                        }),
                ),
            )
            .put("updatedAt", System.currentTimeMillis())
            .toString()

    private fun parse(text: String): Recipe? = runCatching {
        val root = JSONObject(text)
        if (root.optInt("schema") != 1) return@runCatching null
        val document = RecipeDocument.parse(root.getJSONObject("recipe").toString())
        val watermark = parseStoredWatermark(root.optJSONObject("app")?.optJSONObject("watermark"))
        if (watermark == Watermark() && document.canonicalJson == RecipeDocument.empty().canonicalJson) {
            Recipe()
        } else {
            RecipeCodec.fromDocument(document, watermark)
        }
    }.getOrNull()

    private fun pendingFile(photo: Photo) = File(dir, key(photo) + ".pending")

    private fun fileOf(photo: Photo): File = File(dir, key(photo) + ".json")

    private fun key(photo: Photo): String {
        val raw = "${photo.src}\n${photo.sizeBytes}\n${photo.createdAt}"
        return MessageDigest.getInstance("SHA-256")
            .digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }
}

internal fun parseStoredWatermark(watermarkJson: JSONObject?): Watermark {
    val storedTemplate = watermarkJson?.optString("template")?.takeIf { it.isNotBlank() && it != "null" }
    val template = FrameTemplate.entries.firstOrNull { it.name == storedTemplate }
    val removedTemplate = storedTemplate != null && template == null
    return Watermark(
        enabled = (watermarkJson?.optBoolean("enabled") ?: false) && !removedTemplate,
        text = watermarkJson?.optString("text", Watermark().text) ?: Watermark().text,
        template = template,
        adjustments = buildMap {
            val stored = watermarkJson?.optJSONObject("adjustments")
            for (entry in FrameTemplate.entries) {
                val values = stored?.optJSONObject(entry.name) ?: continue
                put(entry, entry.controls.fold(entry.defaults) { settings, control ->
                    settings.with(control, values.optInt(control.name, settings.value(control)))
                })
            }
        },
    )
}
