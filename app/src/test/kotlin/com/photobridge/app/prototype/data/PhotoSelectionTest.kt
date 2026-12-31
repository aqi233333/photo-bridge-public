package com.photobridge.app.prototype.data

import com.photobridge.app.prototype.domain.Action
import com.photobridge.app.prototype.domain.AppState
import com.photobridge.app.prototype.domain.Page
import com.photobridge.app.prototype.domain.Photo
import com.photobridge.app.prototype.domain.Project
import com.photobridge.app.prototype.domain.Reducer
import com.photobridge.app.prototype.domain.Selectors
import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoSelectionTest {
    @Test
    fun selectPhotoKeepsLivePageAndChoosesNewestImported() {
        val project = Project("fs:shoot", "shoot", 1L)
        val older = Photo(id = "old", projectId = project.id, name = "old.jpg", src = "old", createdAt = 10L)
        val imported = Photo(id = "new", projectId = project.id, name = "new.jpg", src = "new", createdAt = 20L)
        val state = AppState(
            page = Page.LIVE,
            projectId = project.id,
            photoId = older.id,
            projects = listOf(project),
            photos = listOf(older, imported),
        )

        val next = Reducer.reduce(state, Action.SelectPhoto(project.id, imported.id))

        assertEquals(Page.LIVE, next.page)
        assertEquals(imported.id, next.photoId)
        assertEquals(imported.id, Selectors.photosOf(next, project.id).first().id)
    }

    @Test
    fun selectPhotoIgnoresOtherProject() {
        val project = Project("fs:shoot", "shoot", 1L)
        val older = Photo(id = "old", projectId = project.id, name = "old.jpg", src = "old", createdAt = 10L)
        val state = AppState(
            page = Page.LIVE,
            projectId = project.id,
            photoId = older.id,
            projects = listOf(project),
            photos = listOf(older),
        )

        val next = Reducer.reduce(state, Action.SelectPhoto("fs:other", "new"))

        assertEquals(state, next)
    }
}
