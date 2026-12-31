package com.photobridge.app.prototype.data

import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import com.photobridge.app.prototype.domain.Photo
import com.photobridge.app.prototype.domain.Project
import com.photobridge.app.prototype.domain.ProjectCover
import com.photobridge.engine.raw.NativeRaw
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

internal data class ProjectPhotoEntry(
    val src: String,
    val name: String,
    val createdAt: Long,
    val linked: Boolean = false,
    val exported: Boolean = false,
) {
    val id get() = if (linked) "link:$src" else src

    fun cover() = ProjectCover(name, src)

    fun toPhoto(projectId: String): Photo = Photo(
        id = id,
        projectId = projectId,
        name = name,
        src = src,
        createdAt = createdAt,
        sizeBytes = if (linked) 0L else File(src).length(),
        linked = linked,
    )
}

object PhotoLibrary {
    internal fun completeCapture(source: File, publish: () -> Int, discard: () -> Unit): Boolean {
        if (runCatching { publish() }.getOrNull() != 1) {
            runCatching { discard() }
            return false
        }
        source.delete()
        return true
    }

    const val PUBLIC_FOLDER = "PhotoBridge"
    const val PROJECTS_FOLDER = "Projects"
    const val ORIGINALS_FOLDER = "原片"
    const val EXPORTS_FOLDER = "成片"

    private val RAW_EXTENSIONS = setOf("arw", "cr2", "cr3", "nef", "nrw", "raf", "dng", "orf", "rw2")
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "heic", "heif") + RAW_EXTENSIONS

    fun projectsRoot(context: Context): File = File(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES),
        "$PUBLIC_FOLDER/$PROJECTS_FOLDER",
    )

    fun displayPath(): String = "Pictures/$PUBLIC_FOLDER/$PROJECTS_FOLDER"

    fun isValidProjectName(name: String): Boolean =
        name.isNotBlank() && name == name.trim() && !name.startsWith(".") && !name.endsWith(".") &&
            name.none { it.isISOControl() || it in "/\\:*?\"<>|" }

    fun createProject(context: Context, base: String): String {
        require(isValidProjectName(base))
        val root = projectsRoot(context)
        check(root.isDirectory || root.mkdirs() || root.isDirectory) { "无法创建项目目录" }
        for (index in 1..9999) {
            val dir = File(root, if (index == 1) base else "$base ($index)")
            if (!dir.mkdir()) {
                if (dir.exists()) continue
                error("无法写入项目目录")
            }
            if (!File(dir, ORIGINALS_FOLDER).mkdir()) {
                dir.delete()
                error("无法创建原片目录")
            }
            return dir.name
        }
        error("同名项目序号已用完")
    }

    fun scanProjects(context: Context): List<Project> = scanProjects(projectsRoot(context))

    internal fun scanProjects(root: File): List<Project> =
        root.listFiles()
            .orEmpty()
            .filter(File::isDirectory)
            .map { dir -> Project(projectIdOf(dir), dir.name, dir.lastModified()) }
            .sortedByDescending(Project::createdAt)

    private fun entries(context: Context, project: Project): Sequence<ProjectPhotoEntry> =
        localEntries(projectsRoot(context).resolve(project.name)) + PhotoLinks.entriesFor(context, project)

    internal fun localEntries(dir: File): Sequence<ProjectPhotoEntry> = sequence {
        for (folder in photoFolders(dir)) {
            val exported = folder != dir && folder.name == EXPORTS_FOLDER
            for (file in folder.listFiles().orEmpty()) {
                if (isImage(file)) yield(ProjectPhotoEntry(file.absolutePath, file.name, file.lastModified(), exported = exported))
            }
        }
    }

    internal suspend fun firstPhoto(context: Context, project: Project): ProjectCover? =
        newestCover(entries(context, project))

    internal suspend fun newestCover(entries: Sequence<ProjectPhotoEntry>): ProjectCover? {
        val job = currentCoroutineContext()
        return entries.onEach { job.ensureActive() }
            .maxByOrNull(ProjectPhotoEntry::createdAt)?.cover()
    }

    internal fun scanProject(context: Context, project: Project): List<ProjectPhotoEntry> =
        entries(context, project).toMutableList().apply { sortByDescending(ProjectPhotoEntry::createdAt) }

    internal fun initialPhoto(
        indexed: List<ProjectPhotoEntry>,
        pending: String?,
        selected: String?,
    ): ProjectPhotoEntry? =
        pending?.let { id -> indexed.firstOrNull { it.id == id } }
            ?: selected?.let { id -> indexed.firstOrNull { it.id == id } }
            ?: indexed.firstOrNull()

    internal suspend fun latestFocalLengthMm(
        indexed: List<ProjectPhotoEntry>,
        read: (File) -> Double? = { ExifInterface(it).getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0) },
    ): Int? {
        for (entry in indexed) {
            currentCoroutineContext().ensureActive()
            if (entry.linked || entry.exported) continue
            val file = File(entry.src)
            val focal = runCatching {
                read(file)
            }.getOrNull() ?: continue
            if (focal.isFinite() && focal > 0.0) return focal.roundToInt().takeIf { it in 1..2000 }
        }
        return null
    }

    data class ImportedCapture(
        val sourceName: String,
        val displayName: String,
        val photoId: String,
    )

    fun importCapturedPhotos(context: Context, projectName: String, files: List<File>): List<ImportedCapture> {
        if (!isValidProjectName(projectName)) return emptyList()
        val relativeDir =
            "${Environment.DIRECTORY_PICTURES}/$PUBLIC_FOLDER/$PROJECTS_FOLDER/$projectName/$ORIGINALS_FOLDER"
        val imported = mutableListOf<ImportedCapture>()
        files.filter { it.isFile }.forEach { file ->
            if (Build.VERSION.SDK_INT >= 29) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, file.name)
                    put(MediaStore.Images.Media.MIME_TYPE, mimeOf(file.name))
                    put(MediaStore.Images.Media.RELATIVE_PATH, relativeDir)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = runCatching {
                    resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                }.getOrNull() ?: return@forEach
                val copied = runCatching {
                    resolver.openOutputStream(uri)!!.use { out ->
                        file.inputStream().use { it.copyTo(out) }
                    }
                }.isSuccess
                if (copied) {
                    val actualName = runCatching {
                        resolver.query(uri, arrayOf(MediaStore.Images.Media.DISPLAY_NAME), null, null, null)?.use { cursor ->
                            if (cursor.moveToFirst()) cursor.getString(0) else null
                        }
                    }.getOrNull()?.takeIf { it.isNotBlank() } ?: file.name
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    val published = completeCapture(file,
                        publish = { resolver.update(uri, values, null, null) },
                        discard = { resolver.delete(uri, null, null) },
                    )
                    if (!published) return@forEach
                    imported += ImportedCapture(
                        sourceName = file.name,
                        displayName = actualName,
                        photoId = File(projectsRoot(context), "$projectName/$ORIGINALS_FOLDER/$actualName").absolutePath,
                    )
                } else {
                    runCatching { resolver.delete(uri, null, null) }
                }
            } else {
                val dir = File(projectsRoot(context), "$projectName/$ORIGINALS_FOLDER").apply { mkdirs() }
                val target = uniqueTarget(dir, file.name)
                val copied = runCatching {
                    file.inputStream().use { input -> target.outputStream().use { input.copyTo(it) } }
                }.isSuccess
                if (copied) {
                    imported += ImportedCapture(file.name, target.name, target.absolutePath)
                    file.delete()
                } else {
                    target.delete()
                }
            }
        }
        return imported
    }

    fun publishExport(
        context: Context,
        projectName: String,
        source: File,
        displayName: String,
        mime: String,
    ): Boolean {
        if (!isValidProjectName(projectName) || displayName.isBlank() || displayName != File(displayName).name ||
            displayName in setOf(".", "..") || '\\' in displayName) return false
        val relativeDir =
            "${Environment.DIRECTORY_PICTURES}/$PUBLIC_FOLDER/$PROJECTS_FOLDER/$projectName/$EXPORTS_FOLDER"
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                put(MediaStore.Images.Media.RELATIVE_PATH, relativeDir)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = runCatching {
                resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            }.getOrNull() ?: return false
            val copied = runCatching {
                resolver.openOutputStream(uri)!!.use { out ->
                    source.inputStream().use { it.copyTo(out) }
                }
            }.isSuccess
            val published = copied && runCatching {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null) == 1
            }.getOrDefault(false)
            if (!published) runCatching { resolver.delete(uri, null, null) }
            return published
        }
        val dir = File(projectsRoot(context), "$projectName/$EXPORTS_FOLDER").apply { mkdirs() }
        val target = uniqueTarget(dir, displayName)
        return runCatching {
            source.inputStream().use { input -> target.outputStream().use { input.copyTo(it) } }
        }.onFailure { target.delete() }.isSuccess
    }

    private fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase(Locale.US)) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        "nrw" -> "image/x-nikon-nrw"
        "heif" -> "image/heif"
        "heic" -> "image/heic"
        "arw" -> "image/x-sony-arw"
        "nef" -> "image/x-nikon-nef"
        "cr2" -> "image/x-canon-cr2"
        "cr3" -> "image/x-canon-cr3"
        "dng" -> "image/x-adobe-dng"
        "raf" -> "image/x-fuji-raf"
        "orf" -> "image/x-olympus-orf"
        "rw2" -> "image/x-panasonic-rw2"
        else -> "image/jpeg"
    }

    private fun uniqueTarget(dir: File, name: String): File {
        var target = File(dir, name)
        if (!target.exists()) return target
        val base = target.nameWithoutExtension
        val ext = target.extension
        var i = 1
        while (true) {
            target = File(dir, if (ext.isBlank()) "$base ($i)" else "$base ($i).$ext")
            if (!target.exists()) return target
            i++
        }
    }

    private fun projectIdOf(dir: File): String = "fs:${dir.name}"

    private fun photoFolders(projectDir: File): List<File> =
        listOf(projectDir.resolve(ORIGINALS_FOLDER), projectDir, projectDir.resolve(EXPORTS_FOLDER))
            .filter(File::isDirectory)

    private fun isImage(file: File): Boolean =
        file.extension.lowercase(Locale.US) in IMAGE_EXTENSIONS && file.isFile && file.canRead()

    internal fun dimensionsOf(file: File, raw: Boolean = false): Pair<Int, Int>? {
        if (raw || file.extension.lowercase(Locale.US) in RAW_EXTENSIONS) {
            return NativeRaw.probe(file)?.let { it.width to it.height }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        val orientation = runCatching { ExifInterface(file).rotationDegrees }.getOrDefault(0)
        return if (orientation == 90 || orientation == 270) h to w else w to h
    }
}
