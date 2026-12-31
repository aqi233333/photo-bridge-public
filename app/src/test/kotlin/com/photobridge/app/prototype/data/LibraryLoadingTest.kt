package com.photobridge.app.prototype.data

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class LibraryLoadingTest {
    private val newest = ProjectPhotoEntry("/p/latest.jpg", "latest.jpg", 90)
    private val current = ProjectPhotoEntry("/p/current.jpg", "current.jpg", 80)
    private val capture = ProjectPhotoEntry("/p/capture.jpg", "capture.jpg", 70)
    private val entries = listOf(newest, current, capture)

    @Test fun loadingPrioritizesCaptureThenSelectionThenNewest() {
        assertSame(capture, PhotoLibrary.initialPhoto(entries, capture.id, current.id))
        assertSame(current, PhotoLibrary.initialPhoto(entries, "removed", current.id))
        assertSame(newest, PhotoLibrary.initialPhoto(entries, null, "removed"))
        assertNull(PhotoLibrary.initialPhoto(emptyList(), null, null))
    }

    @Test fun coversUseNewestIncludingLinksAndKeepStableTies() = runBlocking {
        val link = ProjectPhotoEntry("content://sample", "linked", 100, linked = true)
        assertEquals(link.cover(), PhotoLibrary.newestCover(entries.asSequence() + link))
        assertEquals(newest.cover(), PhotoLibrary.newestCover(entries.asSequence() + link.copy(createdAt = 90)))
        assertNull(PhotoLibrary.newestCover(emptySequence()))
    }

    @Test fun focalLengthSkipsExportsAndLinksAndStopsAtFirstValidOriginal() = runBlocking {
        val indexed = listOf(newest.copy(exported = true), newest.copy(linked = true)) + entries
        val reads = mutableListOf<String>()
        val focal = PhotoLibrary.latestFocalLengthMm(indexed) {
            reads += it.name
            if (it.name == newest.name) error("bad EXIF")
            49.8
        }
        assertEquals(50, focal)
        assertEquals(listOf(newest.name, current.name), reads)
        assertNull(PhotoLibrary.latestFocalLengthMm(emptyList()))
    }

    @Test fun projectListingDefersCoversAndIncludesAllLocalPhotoFolders() {
        val root = Files.createTempDirectory("pb-library-test").toFile()
        try {
            root.resolve("empty").mkdir()
            val project = root.resolve("test").apply { mkdir() }
            root.resolve("not-a-project.jpg").createNewFile()
            project.resolve("root.jpg").createNewFile()
            project.resolve("skip.txt").createNewFile()
            project.resolve("原片").apply { mkdir() }.resolve("capture.ARW").createNewFile()
            project.resolve("成片").apply { mkdir() }.resolve("export.png").createNewFile()
            val projects = PhotoLibrary.scanProjects(root)
            assertEquals(setOf("test", "empty"), projects.map { it.name }.toSet())
            projects.forEach { assertNull(it.cover) }
            val files = PhotoLibrary.localEntries(project).toList()
            assertEquals(setOf("root.jpg", "capture.ARW", "export.png"), files.map { it.name }.toSet())
            assertEquals("export.png", files.single { it.exported }.name)
        } finally {
            root.deleteRecursively()
        }
    }
}
