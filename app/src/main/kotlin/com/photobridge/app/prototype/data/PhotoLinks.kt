package com.photobridge.app.prototype.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import com.photobridge.app.prototype.domain.Photo
import com.photobridge.app.prototype.domain.Project
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

object PhotoLinks {

    private const val SCHEMA = 1

    private data class Entry(val uri: String, val name: String, val addedAt: Long)

    internal fun entriesFor(context: Context, project: Project): List<ProjectPhotoEntry> =
        read(context, project.name).map { ProjectPhotoEntry(it.uri, it.name, it.addedAt, linked = true) }

    @Synchronized
    fun add(context: Context, projectName: String, uris: List<Uri>): Int {
        val list = checkNotNull(readFile(fileOf(context, projectName))).toMutableList()
        val existing = list.map { it.uri }.toMutableSet()
        val added = uris.distinctBy { it.toString() }.filterNot { it.toString() in existing }
        if (added.isEmpty()) return 0
        val acquired = mutableSetOf<String>()
        val resolver = context.contentResolver
        val granted = resolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri }.toSet()
        try {
            added.forEach { uri ->
                if (uri !in granted) runCatching {
                    resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    acquired.add(uri.toString())
                }
                list += Entry(uri.toString(), displayName(context, uri), System.currentTimeMillis())
            }
            write(context, projectName, list)
        } catch (failure: Exception) {
            releaseUnused(context, acquired)
            throw failure
        }
        return added.size
    }

    @Synchronized
    fun remove(context: Context, projectName: String, uri: String): Boolean {
        val entries = readFile(fileOf(context, projectName)) ?: return false
        if (entries.none { it.uri == uri }) return false
        if (runCatching { write(context, projectName, entries.filterNot { it.uri == uri }) }.isFailure) return false
        releaseUnused(context, setOf(uri))
        return true
    }

    @Synchronized
    fun removeProject(context: Context, projectName: String): Boolean {
        val file = fileOf(context, projectName)
        if (!file.exists()) return true
        val entries = readFile(file) ?: return false
        if (!file.delete()) return false
        releaseUnused(context, entries.map { it.uri }.toSet())
        return true
    }

    internal fun unusedUris(directory: File, removed: Set<String>): Set<String> {
        val unused = removed.toMutableSet()
        val files = directory.listFiles() ?: return emptySet()
        for (file in files) {
            if (file.extension != "json") continue
            val entries = readFile(file) ?: return emptySet()
            entries.forEach { unused.remove(it.uri) }
            if (unused.isEmpty()) break
        }
        return unused
    }

    private fun releaseUnused(context: Context, removed: Set<String>) {
        if (removed.isEmpty()) return
        val unused = unusedUris(File(context.filesDir, "links"), removed)
        if (unused.isEmpty()) return
        val keys = unused.map(::hash).toSet()
        File(context.cacheDir, "linked").listFiles()?.forEach { file ->
            if (file.isFile && file.name.substringBefore('.') in keys) file.delete()
        }
        unused.forEach { raw ->
            runCatching {
                context.contentResolver.releasePersistableUriPermission(Uri.parse(raw), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    fun materialize(context: Context, photo: Photo): File? {
        if (!photo.linked) return File(photo.src).takeIf { it.isFile }
        cached(context, photo)?.let { return it }
        val dir = File(context.cacheDir, "linked").apply { mkdirs() }
        val target = File(dir, cacheName(photo))
        val temp = File.createTempFile("linked-", ".tmp", dir)
        return try {
            val copied = runCatching {
                context.contentResolver.openInputStream(Uri.parse(photo.src))?.use { input ->
                    temp.outputStream().use { output -> input.copyTo(output) }
                } != null && temp.length() > 0
            }.getOrDefault(false)
            if (copied && temp.renameTo(target)) target else cached(context, photo)
        } finally {
            temp.delete()
        }
    }

    fun cached(context: Context, photo: Photo): File? {
        if (!photo.linked) return File(photo.src).takeIf { it.isFile }
        return File(File(context.cacheDir, "linked"), cacheName(photo)).takeIf { it.isFile && it.length() > 0 }
    }

    private fun cacheName(photo: Photo): String {
        val ext = photo.name.substringAfterLast('.', "").lowercase()
            .takeIf { it.matches(Regex("[a-z0-9]{1,10}")) } ?: "jpg"
        return hash(photo.src) + "." + ext
    }

    private fun read(context: Context, projectName: String): List<Entry> =
        readFile(fileOf(context, projectName)).orEmpty()

    private fun readFile(file: File): List<Entry>? = runCatching {
        if (!file.exists()) return emptyList()
        val root = JSONObject(file.readText())
        if (root.optInt("schema") != SCHEMA) return null
        val array = root.getJSONArray("links")
        buildList {
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                val uri = item.optString("uri")
                if (uri.isBlank()) continue
                add(Entry(uri, item.optString("name").ifBlank { "本机照片" }, item.optLong("addedAt")))
            }
        }
    }.getOrNull()

    private fun write(context: Context, projectName: String, entries: List<Entry>) {
        val links = JSONArray(entries.map {
            JSONObject().put("uri", it.uri).put("name", it.name).put("addedAt", it.addedAt)
        })
        val root = JSONObject().put("schema", SCHEMA).put("links", links)
        replaceLocalFile(fileOf(context, projectName), root.toString())
    }

    private fun displayName(context: Context, uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: (uri.lastPathSegment ?: "本机照片")

    private fun fileOf(context: Context, projectName: String): File =
        File(File(context.filesDir, "links"), hash(projectName) + ".json")

    private fun hash(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
