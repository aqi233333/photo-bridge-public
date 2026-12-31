package com.photobridge.app.prototype.ui

import com.photobridge.app.prototype.domain.Action
import com.photobridge.app.prototype.domain.AppState
import com.photobridge.app.prototype.domain.Page
import com.photobridge.app.prototype.domain.Photo
import com.photobridge.app.prototype.domain.Recipe
import com.photobridge.app.prototype.domain.Reducer
import com.photobridge.core.model.ToneCurve
import com.photobridge.core.model.ToneCurvePoint
import org.junit.Assert.assertEquals
import org.junit.Test

class CurveDragTest {
    @Test
    fun directDragUpdatesEveryChannelWithoutChangingPreviousFrames() {
        for (channel in -1..2) {
            val photo = Photo("a", "p", "a.jpg", "a", createdAt = 1)
            val initial = AppState(page = Page.EDITOR, projectId = "p", photoId = "a", photos = listOf(photo))
            fun apply(state: AppState, points: List<ToneCurvePoint>) = Reducer.reduce(
                state, if (channel < 0) Action.SetToneCurve(points) else Action.SetChannelCurve(channel, points),
            )
            fun curve(state: AppState) = state.photos.single().recipe.let {
                if (channel < 0) it.toneCurve else it.channelCurve(channel)
            }
            val inserted = ToneCurve.IDENTITY.toMutableList().apply { add(1, ToneCurvePoint(0.5, 0.5)) }
            val start = apply(initial, inserted)
            val first = apply(start, moveCurvePoint(inserted, 1, 0.5f, 0.75f))
            val second = apply(first, moveCurvePoint(curve(first), 1, 0.5f, 0.25f))
            assertEquals(0.5f, ToneCurve.sample(curve(start))[64], 0.001f)
            assertEquals(0.75f, ToneCurve.sample(curve(first))[64], 0.001f)
            assertEquals(0.25f, ToneCurve.sample(curve(second))[64], 0.001f)
            val committed = Reducer.reduce(second, Action.CommitAdjust(photo.recipe))
            assertEquals(listOf(Recipe()), committed.photos.single().past)
            assertEquals(photo.recipe, Reducer.reduce(committed, Action.Undo).photos.single().recipe)
            val existing = moveCurvePoint(curve(committed), 1, 0.625f, 0.875f)
            assertEquals(0.875f, ToneCurve.sample(curve(apply(committed, existing)))[80], 0.001f)
        }
    }
}
