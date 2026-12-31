package com.photobridge.app.prototype.data

import com.photobridge.app.prototype.domain.AppState
import com.photobridge.app.prototype.domain.Page
import com.photobridge.app.prototype.domain.Photo
import com.photobridge.app.prototype.domain.Recipe
import com.photobridge.app.prototype.domain.Watermark
import com.photobridge.core.model.LutAsset
import com.photobridge.core.model.LutCodec
import com.photobridge.core.model.PortraitAnalysisAsset
import com.photobridge.core.model.PortraitCodec
import com.photobridge.core.model.PortraitShapeBinding
import com.photobridge.core.model.PortraitShapeCodec
import com.photobridge.core.model.PortraitShapeParameters
import com.photobridge.core.model.PortraitShapeSource
import com.photobridge.core.model.PortraitShapeSpec
import com.photobridge.core.model.PortraitSkinBinding
import com.photobridge.core.model.PortraitSkinParameters
import com.photobridge.core.model.PortraitSkinSpec
import com.photobridge.core.model.PresetDocument
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.ToneCurvePoint
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveLookTest {
    private val builtin = LutAsset(
        versionId = UUID.randomUUID().toString(),
        name = "Studio",
        contentHash = "a".repeat(64),
        size = 100,
    )
    private val user = LutAsset(
        versionId = UUID.randomUUID().toString(),
        name = "My Look.cube",
        contentHash = "b".repeat(64),
        size = 100,
    )

    @Test
    fun editorCapturesLeaveSkinAndFaceShapeOnTheOriginalPhoto() {
        val hash = "a".repeat(64)
        val asset = PortraitAnalysisAsset(UUID.randomUUID().toString(), "portrait", hash)
        val person = UUID.randomUUID().toString()
        val face = UUID.randomUUID().toString()
        val skin = PortraitSkinBinding(person, face, PortraitSkinParameters(smooth = 0.7, whiten = 0.5))
        val shape = PortraitShapeBinding(person, face, PortraitShapeParameters(smallFace = 0.4))
        val source = PortraitShapeSource(hash, hash, "jpeg", 6000, 4000)
        val graded = RecipeCodec.toDocument(Recipe(exposure = 1f))
        val withSkin = PortraitCodec.update(graded, PortraitSkinSpec(asset, listOf(skin)))
        val previous = PortraitShapeCodec.update(
            withSkin, PortraitShapeSpec(asset, source, listOf(shape), legacySkin = true, algorithmVersion = 12),
        )
        assertEquals(true, PortraitCodec.enabled(previous))
        assertEquals(true, PortraitShapeCodec.enabled(previous))
        val portrait = RecipeCodec.fromDocument(previous)
        assertEquals(6000, RecipeCodec.exportLongEdge(portrait, 6000, 4000))

        val capture = applyEditorStyle(Recipe(), previous)
        val result = RecipeCodec.toDocument(capture)
        assertEquals(1f, capture.exposure, 0.001f)
        assertEquals(null, PortraitCodec.read(result))
        assertEquals(null, PortraitShapeCodec.read(result))
    }

    @Test
    fun onlyEditorCapturesUseTheSelectedPhotoFromTheCurrentProject() {
        val previous = Photo("a", "project", "a.jpg", "a", createdAt = 1, recipe = Recipe(exposure = 1f))
        val selected = previous.copy(id = "b", recipe = Recipe(exposure = 2f))
        val state = AppState(page = Page.EDITOR, projectId = "project", photoId = "b", photos = listOf(previous, selected))
        assertEquals(selected.recipe, editorCaptureStyle(state))
        assertEquals(null, editorCaptureStyle(state.copy(page = Page.LIVE)))
        assertEquals(null, editorCaptureStyle(state.copy(projectId = "other")))
        assertEquals(null, editorCaptureStyle(state.copy(photoId = null)))
    }

    @Test
    fun editorCapturesInheritAppliedPresetOnceAndKeepTheirOwnGeometry() {
        val look = LiveLook(builtin, filterId = "f1", amount = 0.8f, source = LiveLookSource.BUILTIN_FILTER)
        val graded = Recipe(exposure = 2f, contrast = 15f, hsl = List(24) { 5f },
            toneCurve = listOf(ToneCurvePoint(0.0, 0.0), ToneCurvePoint(0.5, 0.6), ToneCurvePoint(1.0, 1.0)))
        val preset = PresetDocument.capture(RecipeCodec.toDocument(applyLiveLook(graded, look)), listOf(builtin))
        val previous = RecipeCodec.fromDocument(preset.apply(RecipeDocument.empty(), 0.5))
            .copy(rotation = 90, watermark = Watermark(enabled = true), temperature = 12f)
        val first = applyEditorStyle(Recipe(), RecipeCodec.toDocument(previous))
        val second = applyEditorStyle(Recipe(rotation = 180), RecipeCodec.toDocument(first))
        for (capture in listOf(first, second)) {
            assertEquals(1f, capture.exposure, 0.001f)
            assertEquals(12f, capture.temperature, 0.001f)
            assertEquals(previous.contrast, capture.contrast, 0.001f)
            assertEquals(previous.hsl, capture.hsl)
            assertEquals(previous.toneCurve, capture.toneCurve)
            assertEquals(Watermark(), capture.watermark)
            val saved = RecipeCodec.toDocument(capture)
            assertEquals("f1", LutCodec.selectedBuiltinId(saved))
            assertEquals(0.4, LutCodec.instances(saved).single().amount, 0.00001)
        }
        assertEquals(0, first.rotation)
        assertEquals(180, second.rotation)
    }

    @Test
    fun builtinLookUsesBuiltinSlotWithFilterIdAndAmount() {
        val look = LiveLook(builtin, filterId = "f1", amount = 0.75f, source = LiveLookSource.BUILTIN_FILTER)
        val result = applyLiveLook(RecipeDocument.empty(), look)
        assertEquals("f1", LutCodec.selectedBuiltinId(result))
        val instance = LutCodec.instances(result).single()
        assertEquals(LutCodec.BUILTIN_INSTANCE, instance.instanceId)
        assertEquals(builtin.versionId, instance.versionId)
        assertEquals(0.75, instance.amount, 0.0)
    }

    @Test
    fun userLookUsesUserSlotAndPreservesBuiltin() {
        val withBuiltin = applyLiveLook(
            RecipeDocument.empty(),
            LiveLook(builtin, filterId = "f1", amount = 0.75f, source = LiveLookSource.BUILTIN_FILTER),
        )
        val withUser = applyLiveLook(
            withBuiltin,
            LiveLook(user, amount = 0.4f, source = LiveLookSource.USER_LUT),
        )
        assertEquals("f1", LutCodec.selectedBuiltinId(withUser))
        val instances = LutCodec.instances(withUser)
        assertEquals(2, instances.size)
        val userInstance = instances.single { it.instanceId == LutCodec.USER_INSTANCE }
        assertEquals(user.versionId, userInstance.versionId)
        assertEquals(0.4, userInstance.amount, 1e-6)
    }

    @Test
    fun userLookReplacesExistingUserSlot() {
        val first = applyLiveLook(
            RecipeDocument.empty(),
            LiveLook(user, amount = 0.4f, source = LiveLookSource.USER_LUT),
        )
        val other = user.copy(versionId = UUID.randomUUID().toString(), contentHash = "c".repeat(64))
        val second = applyLiveLook(
            first,
            LiveLook(other, amount = 0.8f, source = LiveLookSource.USER_LUT),
        )
        val userInstances = LutCodec.instances(second).filter { it.instanceId == LutCodec.USER_INSTANCE }
        assertEquals(1, userInstances.size)
        assertEquals(other.versionId, userInstances.single().versionId)
        assertEquals(0.8, userInstances.single().amount, 1e-6)
    }

    @Test
    fun independentLutIsPreserved() {
        val extra = LutAsset(
            versionId = UUID.randomUUID().toString(),
            name = "Extra.cube",
            contentHash = "d".repeat(64),
            size = 100,
        )
        val doc = LutCodec.add(RecipeDocument.empty(), extra)
        val result = applyLiveLook(
            doc,
            LiveLook(builtin, filterId = "f1", amount = 0.5f, source = LiveLookSource.BUILTIN_FILTER),
        )
        val instances = LutCodec.instances(result)
        assertEquals(2, instances.size)
        assertTrue(instances.any { it.versionId == extra.versionId })
    }

    @Test
    fun amountIsClampedAndBuiltinRequiresFilterId() {
        val clampedHigh = applyLiveLook(
            RecipeDocument.empty(),
            LiveLook(builtin, filterId = "f1", amount = 2f, source = LiveLookSource.BUILTIN_FILTER),
        )
        assertEquals(1.0, LutCodec.instances(clampedHigh).single().amount, 0.0)

        val clampedLow = applyLiveLook(
            RecipeDocument.empty(),
            LiveLook(user, amount = -1f, source = LiveLookSource.USER_LUT),
        )
        assertEquals(0.0, LutCodec.instances(clampedLow).single().amount, 0.0)

        assertThrows(IllegalArgumentException::class.java) {
            applyLiveLook(
                RecipeDocument.empty(),
                LiveLook(builtin, filterId = null, source = LiveLookSource.BUILTIN_FILTER),
            )
        }
    }

    @Test
    fun recipeLookPersistsSelectedFilterWithExistingToneAndWatermark() {
        val base = Recipe(
            exposure = 0.5f,
            contrast = 12f,
            watermark = Watermark(enabled = true, text = "FIELD"),
        )
        val recipe = applyLiveLook(
            base,
            LiveLook(builtin, filterId = "f1", amount = 0.6f, source = LiveLookSource.BUILTIN_FILTER),
        )
        assertEquals(0.5f, recipe.exposure)
        assertEquals(12f, recipe.contrast)
        assertEquals("FIELD", recipe.watermark.text)
        val document = RecipeCodec.toDocument(recipe)
        assertEquals("f1", LutCodec.selectedBuiltinId(document))
        val instance = LutCodec.instances(document).single()
        assertEquals(builtin.versionId, instance.versionId)
        assertEquals(0.6, instance.amount, 1e-6)
    }

    @Test
    fun userRecipeLookPersistsUserLutAndAmount() {
        val recipe = applyLiveLook(
            Recipe(),
            LiveLook(user, amount = 0.35f, source = LiveLookSource.USER_LUT),
        )
        val document = RecipeCodec.toDocument(recipe)
        val instance = LutCodec.instances(document).single()
        assertEquals(LutCodec.USER_INSTANCE, instance.instanceId)
        assertEquals(user.versionId, instance.versionId)
        assertEquals(0.35, instance.amount, 1e-6)
    }
}
