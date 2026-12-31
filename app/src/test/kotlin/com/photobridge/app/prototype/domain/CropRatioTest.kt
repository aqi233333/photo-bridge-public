package com.photobridge.app.prototype.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CropRatioTest {
    private fun editor(width: Int, height: Int, rotation: Int = 0): AppState {
        val photo = Photo(
            id = "photo",
            projectId = "project",
            name = "photo.jpg",
            src = "",
            width = width,
            height = height,
            createdAt = 0L,
            recipe = Recipe(rotation = rotation),
        )
        return Reducer.reduce(
            AppState(page = Page.EDITOR, photoId = photo.id, photos = listOf(photo)),
            Action.SetTool(Tool.CROP),
        )
    }

    @Test
    fun ratioFollowsDisplayedPhotoOrientation() {
        val landscape = Reducer.reduce(editor(4000, 2000), Action.CropRatio("16:9"))
        val portrait = Reducer.reduce(editor(2000, 4000), Action.CropRatio("16:9"))
        val rotated = Reducer.reduce(editor(4000, 2000, 90), Action.CropRatio("16:9"))

        assertEquals(16f / 9f, checkNotNull(landscape.ui.crop.rect).let { 2f * it.w / it.h }, 0.001f)
        assertEquals(9f / 16f, checkNotNull(portrait.ui.crop.rect).let { 0.5f * it.w / it.h }, 0.001f)
        assertEquals(portrait.ui.crop.rect, rotated.ui.crop.rect)
    }

    @Test
    fun rotatingFrameFitsImageAndApplySavesThePreview() {
        val selected = Reducer.reduce(editor(4000, 2000), Action.CropRatio("16:9"))
        val rotated = Reducer.reduce(selected, Action.CropRotateFrame)
        val rect = checkNotNull(rotated.ui.crop.rect)

        assertEquals("16:9", rotated.ui.crop.ratio)
        assertEquals(selected.photos.single().recipe, rotated.photos.single().recipe)
        assertEquals(9f / 16f, 2f * rect.w / rect.h, 0.001f)
        assertTrue(rect.x >= 0f && rect.y >= 0f && rect.x + rect.w <= 1f && rect.y + rect.h <= 1f)
        assertEquals(rect, Reducer.reduce(rotated, Action.CropApply).photos.single().recipe.crop)
    }

    @Test
    fun rotationIsUnavailableWithoutANonSquarePreset() {
        for (ratio in listOf("none", "free", "1:1")) {
            val selected = Reducer.reduce(editor(4000, 2000), Action.CropRatio(ratio))
            assertFalse(selected.ui.crop.canRotateFrame)
            assertEquals(selected, Reducer.reduce(selected, Action.CropRotateFrame))
        }
    }
}
