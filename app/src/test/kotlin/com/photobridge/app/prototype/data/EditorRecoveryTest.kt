package com.photobridge.app.prototype.data

import com.photobridge.app.prototype.domain.Action
import com.photobridge.app.prototype.domain.AppState
import com.photobridge.app.prototype.domain.Page
import com.photobridge.app.prototype.domain.Photo
import com.photobridge.app.prototype.domain.Recipe
import com.photobridge.app.prototype.domain.Reducer
import com.photobridge.app.prototype.domain.SaveStatus
import com.photobridge.app.prototype.domain.UiState
import com.photobridge.core.model.ViewportSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test

class EditorRecoveryTest {
    @Test fun projectDeletionRequiresPrimaryRootAndExactChild() {
        val authority = "com.android.externalstorage.documents"
        val root = "primary:Pictures/PhotoBridge/Projects"
        assertEquals(true, projectRootMatches(authority, root))
        assertFalse(projectRootMatches(authority, "primary:Pictures/Other/Projects"))
        assertFalse(projectRootMatches(authority, "1234:Pictures/PhotoBridge/Projects"))
        assertFalse(projectRootMatches("other.provider", root))
        assertEquals(true, projectTargetMatches("fs:旅行", "旅行", "$root/旅行"))
        assertFalse(projectTargetMatches("fs:旅行", "旅行", "$root/其他"))
        assertFalse(projectTargetMatches("fs:其他", "旅行", "$root/旅行"))
        assertFalse(projectTargetMatches("fs:..", "..", "$root/.."))
    }

    @Test fun poseDirectoryRequiresDirectChild() {
        val root = java.nio.file.Files.createTempDirectory("pose-test").toFile()
        try {
            val pack = root.resolve("valid").apply { mkdir() }
            assertEquals(pack.canonicalFile, poseDirectory(root, "valid"))
            for (id in listOf(".", "..", "", "../other", "valid/..", "valid/sub")) {
                assertEquals(null, poseDirectory(root, id))
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun poseFileAllowsParentAliasButRejectsOtherPacks() {
        val root = java.nio.file.Files.createTempDirectory("pose-parent").toFile()
        try {
            val pack = root.resolve("valid").apply { mkdir() }.canonicalFile
            val other = root.resolve("other").apply { mkdir() }
            val bundle = pack.resolve("bundle.zppose").apply { createNewFile() }
            val outside = other.resolve(bundle.name).apply { createNewFile() }
            assertEquals(true, pack.containsPose(bundle.absolutePath))
            assertEquals(true, pack.containsPose(root.resolve("other/../valid/bundle.zppose").absolutePath))
            assertFalse(pack.containsPose(outside.absolutePath))
            assertFalse(pack.containsPose(pack.resolve("../other/bundle.zppose").absolutePath))
            assertFalse(pack.containsPose(pack.resolve("missing.png").absolutePath))
            assertFalse(pack.containsPose(bundle.name))
        } finally {
            root.deleteRecursively()
        }
    }

    private class Project : RecipeStorage {
        override var available = true
        override var configured = true
        var writable = true
        var json: String? = null
        override fun read(photo: Photo) = json
        override fun write(photo: Photo, json: String): Boolean {
            if (writable) this.json = json
            return writable
        }
        override fun writeIfAbsent(photo: Photo, json: String) = this.json == null && write(photo, json)
        override fun delete(photo: Photo) { json = null }
    }

    @Test
    fun failedSyncSurvivesReopenAndRetriesOnlyTheLatestEdit() {
        val dir = java.nio.file.Files.createTempDirectory("recipe-sync").toFile()
        try {
            val photo = Photo("a", "fs:p", "a.jpg", "a", createdAt = 1)
            val project = Project()
            val repo = RecipeRepository(dir, project)
            repo.save(photo, Recipe(exposure = 1f))
            val old = project.json
            project.writable = false
            assertEquals(true, runCatching { repo.save(photo, Recipe(exposure = 2f)) }.exceptionOrNull() is ProjectSyncPending)
            val reopened = RecipeRepository(dir, project)
            assertEquals(2f, reopened.load(photo)!!.exposure, 0.001f)
            assertEquals(0, reopened.syncToProject(listOf(photo)))
            project.available = false
            reopened.save(photo, Recipe(exposure = 3f))
            project.available = true
            project.writable = true
            assertEquals(1, reopened.syncToProject(listOf(photo)))
            assertEquals(3f, reopened.load(photo)!!.exposure, 0.001f)
            assertEquals(0, reopened.syncToProject(listOf(photo)))
            project.json = old
            assertEquals(1f, reopened.load(photo)!!.exposure, 0.001f)
            project.writable = false
            assertFalse(runCatching { reopened.rebuild(photo) }.isSuccess)
            assertEquals(Recipe(), RecipeRepository(dir, project).load(photo))
            reopened.delete(photo)
            assertEquals(null, reopened.load(photo))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun editsDuringPermissionLossAreRetriedAfterReauthorization() {
        val dir = java.nio.file.Files.createTempDirectory("recipe-local").toFile()
        try {
            val project = Project()
            val photo = Photo("a", "fs:p", "a.jpg", "a", createdAt = 1)
            val repo = RecipeRepository(dir, project)
            repo.save(photo, Recipe(exposure = 1f))
            project.available = false
            repo.save(photo, Recipe(exposure = 2f))
            project.available = true
            val reopened = RecipeRepository(dir, project)
            assertEquals(2f, reopened.load(photo)!!.exposure, 0.001f)
            assertEquals(1, reopened.syncToProject(listOf(photo)))
            assertEquals(2f, reopened.load(photo)!!.exposure, 0.001f)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun interruptedProjectWriteRestoresPreviousText() {
        var text = "old"
        val ok = verifiedRecipeWrite(text, "new", { text }) {
            text = if (it == "new") "n" else it
        }
        assertFalse(ok)
        assertEquals("old", text)
        assertFalse(verifiedRecipeWrite(text, "new", { text }) {
            text = it
            if (it == "new") throw java.io.IOException()
        })
        assertEquals("old", text)
    }

    @Test
    fun publicationFailureRetainsOriginal() {
        val file = java.io.File.createTempFile("capture", ".jpg")
        try {
            file.writeText("photo")
            var discarded = 0
            assertFalse(PhotoLibrary.completeCapture(file, { 0 }, { discarded++ }))
            assertFalse(PhotoLibrary.completeCapture(file, { throw java.io.IOException() }, { discarded++ }))
            assertEquals("photo", file.readText())
            assertEquals(true, PhotoLibrary.completeCapture(file, { 1 }, { discarded++ }))
            assertFalse(file.exists())
            assertEquals(2, discarded)
        } finally {
            file.delete()
        }
    }

    @Test
    fun sharedLinksAndUnreadableIndexesPreventEarlyCleanup() {
        val dir = java.nio.file.Files.createTempDirectory("links").toFile()
        try {
            val index = java.io.File(dir, "p.json")
            val removed = setOf("content://one", "content://two")
            replaceLocalFile(index, """{"schema":1,"links":[{"uri":"content://one"}]}""")
            assertEquals(setOf("content://two"), PhotoLinks.unusedUris(dir, removed))
            replaceLocalFile(index, "{")
            assertEquals(emptySet<String>(), PhotoLinks.unusedUris(dir, removed))
            index.delete()
            assertEquals(removed, PhotoLinks.unusedUris(dir, removed))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun customPreviewBoundDoesNotChangeExportLimit() {
        for (n in listOf("0", "-1", "8193", "32768", "")) assertEquals(null, UiState(previewCustom = n).previewCustomEdge)
        assertEquals(8192, UiState(previewCustom = "8192").previewCustomEdge)
        assertEquals(32768, UiState(exportSize = "custom", exportCustom = "32768").exportEdge)
    }

    @Test
    fun customAndOriginalSizesDoNotUsePreviewLimit() {
        assertEquals(0, UiState(exportSize = "full").exportEdge)
        assertEquals(3840, UiState(exportSize = "3840").exportEdge)
        val custom = UiState(exportSize = "custom")
        assertEquals(null, custom.exportEdge)
        assertEquals(null, custom.copy(exportCustom = "0").exportEdge)
        assertEquals(null, custom.copy(exportCustom = "32769").exportEdge)
        assertEquals(4200, custom.copy(exportCustom = "4200").exportEdge)
    }

    @Test
    fun clearingCropAlsoClearsTheViewportStoredInTheRecipe() {
        val photo = Recipe(crop = com.photobridge.app.prototype.domain.CropRect(0f, 0f, 0.5f, 0.5f))
        val reopened = RecipeCodec.fromDocument(RecipeCodec.toDocument(photo))
        assertEquals(3000, RecipeCodec.exportLongEdge(reopened, 6000, 4000))
        assertEquals(6000, RecipeCodec.exportLongEdge(reopened.copy(crop = null), 6000, 4000))
    }

    @Test
    fun rebuildReplacesDamagedRecipeAndKeepsOtherPhotoAfterReopening() {
        val dir = java.nio.file.Files.createTempDirectory("recipe-reset").toFile()
        try {
            val a = Photo("a", "p", "a.jpg", "a", createdAt = 10)
            val b = a.copy(id = "b", src = "b", name = "b.jpg")
            val repo = RecipeRepository(dir)
            repo.save(a, Recipe(exposure = 2f))
            val damaged = dir.listFiles()!!.single()
            repo.save(b, Recipe(exposure = 3f))
            damaged.writeText("{")
            repo.rebuild(a)
            val reopened = RecipeRepository(dir)
            assertEquals(Recipe(), reopened.load(a))
            assertEquals(3f, reopened.load(b)!!.exposure, 0.001f)
            assertEquals(2, dir.listFiles()!!.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun analysisUsesOrientedSourceEvenWhenPreviewIsDownsampled() {
        assertEquals(PortraitInput(6000, 4000, 2560, 1707), portraitInput(ViewportSpec(), 6000, 4000))
        assertEquals(PortraitInput(4000, 6000, 1707, 2560), portraitInput(ViewportSpec(), 4000, 6000))
        assertEquals(PortraitInput(900, 600, 900, 600), portraitInput(ViewportSpec(), 900, 600))
        val crop = portraitInput(ViewportSpec(right = 0.75, bottom = 0.75), 6000, 4000)
        assertEquals(2560, crop.decodeWidth)
        assertEquals(1707, crop.decodeHeight)
        assertEquals(6000, crop.baseWidth)
        assertEquals(4000, crop.baseHeight)
    }

    @Test
    fun resetDropsOnlyCurrentPhotoEditsAndHistoryEvenIfAlreadyAtDefault() {
        val old = Recipe(exposure = 1.5f, rotation = 90)
        for (recipe in listOf(old, Recipe())) {
            val current = Photo("a", "p", "a.jpg", "a", createdAt = 9, recipe = recipe,
                past = listOf(old), future = listOf(old), draft = true)
            val other = current.copy(id = "b")
            val state = AppState(page = Page.EDITOR, projectId = "p", photoId = "a", photos = listOf(current, other),
                ui = UiState(compare = true, presetStrength = 35, portraitFace = 2, portraitTab = "shape"))
            val reset = Reducer.reduce(state, Action.ResetAll)
            assertEquals(current.copy(recipe = Recipe(), past = emptyList(), future = emptyList(),
                draft = false, save = SaveStatus.SAVING), reset.photos.first())
            assertSame(other, reset.photos.last())
            assertFalse(reset.ui.compare)
            assertEquals(100, reset.ui.presetStrength)
            assertEquals(0, reset.ui.portraitFace)
            assertEquals(reset, Reducer.reduce(reset, Action.Undo))
            assertEquals(reset, Reducer.reduce(reset, Action.Redo))
        }
    }
}
