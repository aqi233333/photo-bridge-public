package com.photobridge.app.prototype.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import com.photobridge.app.prototype.domain.Photo

internal fun verifiedRecipeWrite(previous: String?, json: String, read: () -> String?, write: (String) -> Unit): Boolean {
    if (runCatching { write(json); read() == json }.getOrDefault(false)) return true
    if (previous != null) runCatching { write(previous) }
    return false
}

internal fun projectRootMatches(authority: String?, id: String) =
    authority == "com.android.externalstorage.documents" && id == "primary:${PhotoLibrary.displayPath()}"

internal fun projectTargetMatches(id: String, name: String, documentId: String?) =
    name.isNotBlank() && name != "." && name != ".." && '/' !in name && '\\' !in name &&
        id == "fs:$name" && documentId == "primary:${PhotoLibrary.displayPath()}/$name"

class ProjectEdits(context: Context) : RecipeStorage {

    private val resolver = context.applicationContext.contentResolver
    private val prefs =
        context.applicationContext.getSharedPreferences("project_edits", Context.MODE_PRIVATE)

    var treeUri: Uri? = persistedTree()
        private set

    override val available: Boolean get() = treeUri != null
    override val configured: Boolean get() = available || prefs.contains(KEY_TREE)

    private fun validTree(uri: Uri): Boolean = runCatching {
        uri.scheme == "content" && uri.pathSegments.size == 2 &&
            projectRootMatches(uri.authority, DocumentsContract.getTreeDocumentId(uri))
    }.getOrDefault(false)

    @Synchronized
    fun attach(uri: Uri): Boolean {
        if (!validTree(uri)) return false
        val flags =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { resolver.takePersistableUriPermission(uri, flags) }
        val granted = resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission && it.isWritePermission }
        if (granted) {
            treeUri = uri
            prefs.edit().putString(KEY_TREE, uri.toString()).apply()
        }
        return granted
    }

    @Synchronized
    override fun read(photo: Photo): String? = runCatching {
        val dir = editsDir(photo, create = false) ?: return@runCatching null
        val file = locate(dir, sidecarName(photo)) ?: return@runCatching null
        resolver.openInputStream(file)?.bufferedReader()?.use { it.readText() }
    }.onFailure { Log.w(TAG, "read failed: ${it.javaClass.simpleName}") }.getOrNull()

    @Synchronized
    override fun write(photo: Photo, json: String): Boolean {
        val dir = editsDir(photo, create = true) ?: return logFail("edits dir")
        val existing = locate(dir, sidecarName(photo))
        fun contents(uri: Uri) = resolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        val previous = existing?.let { runCatching { contents(it) }.getOrNull() ?: return false }
        if (previous == json) return true
        val target = existing ?: runCatching {
            DocumentsContract.createDocument(resolver, dir, "application/json", sidecarName(photo))
        }.getOrNull() ?: return logFail("createDocument")
        val ok = verifiedRecipeWrite(previous, json, { contents(target) }) { text ->
            checkNotNull(resolver.openOutputStream(target, "wt")).bufferedWriter().use { it.write(text) }
        }
        if (!ok && existing == null) runCatching { DocumentsContract.deleteDocument(resolver, target) }
        return ok
    }

    @Synchronized
    override fun writeIfAbsent(photo: Photo, json: String): Boolean {
        val dir = editsDir(photo, create = true) ?: return false
        if (locate(dir, sidecarName(photo)) != null) return false
        return write(photo, json)
    }

    @Synchronized
    override fun delete(photo: Photo) {
        val dir = runCatching { editsDir(photo, create = false) }.getOrNull() ?: return
        val file = locate(dir, sidecarName(photo)) ?: return
        runCatching { DocumentsContract.deleteDocument(resolver, file) }
    }

    @Synchronized
    fun deleteProject(projectId: String, projectName: String): Boolean {
        val tree = treeUri ?: return false
        if (tree != persistedTree() || !validTree(tree)) return false
        val dir = findChild(tree, projectName)
            ?: childUri(tree, projectName)?.takeIf { docExists(it) }
            ?: return false
        if (!projectTargetMatches(projectId, projectName, docIdOf(dir))) return false
        return deleteTree(dir)
    }

    private fun deleteTree(uri: Uri): Boolean {
        val tree = treeUri ?: return false
        val docId = docIdOf(uri) ?: return false
        val children = runCatching {
            resolver.query(
                DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId),
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_MIME_TYPE,
                ),
                null,
                null,
                null,
            )?.use { c ->
                buildList {
                    while (c.moveToNext()) add(c.getString(0) to c.getString(1))
                }
            } ?: emptyList()
        }.getOrElse { emptyList() }
        var ok = true
        children.forEach { (id, mime) ->
            val segment = id.substringAfterLast('/')
            if (id.substringBeforeLast('/') != docId || segment.isEmpty() || segment == "." || segment == "..") return false
            val child = DocumentsContract.buildDocumentUriUsingTree(tree, id)
            val removed =
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) deleteTree(child)
                else runCatching { DocumentsContract.deleteDocument(resolver, child) }.getOrDefault(false)
            ok = removed && ok
        }
        childUri(uri, HIDDEN_DIR)?.takeIf { docExists(it) }?.let { hidden ->
            ok = deleteTree(hidden) && ok
        }
        return runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrDefault(false) && ok
    }

    private fun editsDir(photo: Photo, create: Boolean): Uri? {
        val tree = treeUri ?: return null
        val projectName = photo.projectId.removePrefix("fs:")
        var dir: Uri =
            findChild(tree, projectName)
                ?: childUri(tree, projectName)
                ?: return logNull("project not found")
        dir = if (create) ensureDir(dir, HIDDEN_DIR) ?: return null else directDir(dir, HIDDEN_DIR) ?: return null
        return if (create) ensureDir(dir, EDITS_DIR) else directDir(dir, EDITS_DIR)
    }

    private fun locate(parent: Uri, name: String): Uri? =
        childUri(parent, name)?.takeIf { docExists(it) } ?: findChild(parent, name)

    private fun directDir(parent: Uri, name: String): Uri? = childUri(parent, name)?.takeIf { docExists(it) }

    private fun ensureDir(parent: Uri, name: String): Uri? =
        directDir(parent, name)
            ?: findChild(parent, name)
            ?: runCatching {
                DocumentsContract.createDocument(
                    resolver,
                    parent,
                    DocumentsContract.Document.MIME_TYPE_DIR,
                    name,
                )
            }.onFailure { Log.w(TAG, "createDirectory failed", it) }.getOrNull()

    private fun childUri(parent: Uri, name: String): Uri? {
        val tree = treeUri ?: return null
        val parentId = docIdOf(parent) ?: return null
        return runCatching {
            DocumentsContract.buildDocumentUriUsingTree(tree, "$parentId/$name")
        }.getOrNull()
    }

    private fun docIdOf(uri: Uri): String? {
        val segments = uri.pathSegments
        return when {
            segments.size >= 4 && segments[0] == "tree" && segments[2] == "document" ->
                DocumentsContract.getDocumentId(uri)
            segments.size >= 2 && segments[0] == "tree" ->
                DocumentsContract.getTreeDocumentId(uri)
            else ->
                runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
        }
    }

    private fun docExists(uri: Uri): Boolean = runCatching {
        resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
            ?.use { it.moveToFirst() } == true
    }.getOrDefault(false)

    private fun findChild(parent: Uri, name: String): Uri? {
        val tree = treeUri ?: return null
        val parentDocId = docIdOf(parent) ?: return null
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDocId)
        return runCatching {
            resolver.query(
                children,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                ),
                null,
                null,
                null,
            )?.use { c ->
                while (c.moveToNext()) {
                    if (c.getString(1) == name) {
                        return DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                    }
                }
                null
            }
        }.getOrNull()
    }

    private fun logFail(stage: String): Boolean {
        Log.w(TAG, "write failed at $stage")
        return false
    }

    private fun logNull(message: String): Uri? {
        Log.w(TAG, message)
        return null
    }

    private fun sidecarName(photo: Photo): String = photo.name + ".json"

    private fun persistedTree(): Uri? {
        val raw = prefs.getString(KEY_TREE, null) ?: return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        val granted = resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission && it.isWritePermission }
        return uri.takeIf { granted && validTree(it) }
    }

    private companion object {
        const val TAG = "ProjectEdits"
        const val KEY_TREE = "tree_uri"
        const val HIDDEN_DIR = ".photobridge"
        const val EDITS_DIR = "edits"
    }
}
