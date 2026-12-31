package com.photobridge.app.prototype.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PoseModelsTest {
    @Test
    fun parsesAngleSuffixesCaseInsensitively() {
        assertEquals(PoseNameInfo("studio", PoseAngle.FRONT), parsePoseFileName("studio_front.JPG"))
        assertEquals(PoseNameInfo("my-set", PoseAngle.DIAG), parsePoseFileName("my-set_three_quarter.png"))
        assertEquals(PoseNameInfo("pose", PoseAngle.SIDE), parsePoseFileName("pose-Profile.jpeg"))
        assertEquals(PoseNameInfo("pose", PoseAngle.BACK), parsePoseFileName("pose_rear.png"))
        assertEquals(PoseNameInfo("pose", PoseAngle.BACK), parsePoseFileName("pose_back.png"))
        assertEquals(PoseNameInfo("pose", PoseAngle.DIAG), parsePoseFileName("pose_3q.png"))
        assertEquals(PoseNameInfo("pose", PoseAngle.HIGH), parsePoseFileName("pose_top.png"))
        assertEquals(PoseNameInfo("pose", PoseAngle.HIGH), parsePoseFileName("pose_above.png"))
        assertEquals(PoseNameInfo("pose", PoseAngle.LOW), parsePoseFileName("pose_bottom.png"))
        assertEquals(PoseNameInfo("pose", PoseAngle.LOW), parsePoseFileName("pose_below.png"))
        assertEquals(PoseNameInfo("pose", PoseAngle.HIGH), parsePoseFileName("pose_high.png"))
        assertEquals(PoseNameInfo("pose", PoseAngle.DIAG), parsePoseFileName("pose_diag.png"))
        assertEquals(PoseNameInfo("pose", PoseAngle.SIDE), parsePoseFileName("pose_side.png"))

        assertEquals(PoseNameInfo("front", PoseAngle.NONE), parsePoseFileName("front.png"))
        assertEquals(PoseNameInfo("pose_front_extra", PoseAngle.NONE), parsePoseFileName("pose_front_extra.png"))
        assertEquals(PoseNameInfo("a_b", PoseAngle.NONE), parsePoseFileName("a_b.png"))
        assertEquals(PoseNameInfo("PIC", PoseAngle.NONE), parsePoseFileName("PIC.PNG"))
        assertEquals(PoseNameInfo("empty", PoseAngle.FRONT), parsePoseFileName("empty_front"))
        assertEquals(PoseNameInfo(".png", PoseAngle.NONE), parsePoseFileName(".png"))
    }

    @Test
    fun planSortsSameGroupByAngleAndLabelsViews() {
        val plan = planPoseImport(listOf("set_back.png", "set_front.png", "set_side.png"))
        assertEquals("set", plan.packName)
        assertEquals(listOf("正面", "侧面", "背面"), plan.views.map { it.label })
        assertEquals(listOf(1, 2, 0), plan.views.map { it.sourceIndex })
        assertEquals(listOf(PoseAngle.FRONT, PoseAngle.SIDE, PoseAngle.BACK), plan.views.map { it.angle })
    }

    @Test
    fun planDisambiguatesRepeatedAnglesAndUnlabeledFiles() {
        val repeats = planPoseImport(listOf("set_front.png", "set_front.jpg"))
        assertEquals("set", repeats.packName)
        assertEquals(listOf("正面", "正面 2"), repeats.views.map { it.label })

        val distinctGroups = planPoseImport(listOf("alpha.png", "beta.png"))
        assertEquals("alpha", distinctGroups.packName)
        assertEquals(listOf("视角 1", "视角 2"), distinctGroups.views.map { it.label })
        assertEquals(listOf(0, 1), distinctGroups.views.map { it.sourceIndex })

        val sameGroupNoAngle = planPoseImport(listOf("dup.png", "dup.jpg"))
        assertEquals("dup", sameGroupNoAngle.packName)
        assertEquals(listOf("视角 1", "视角 2"), sameGroupNoAngle.views.map { it.label })
        assertEquals(listOf(0, 1), sameGroupNoAngle.views.map { it.sourceIndex })

        val mixed = planPoseImport(listOf("a_front.png", "b_side.png"))
        assertEquals("a", mixed.packName)
        assertEquals(listOf("正面", "侧面"), mixed.views.map { it.label })
        assertEquals(listOf(0, 1), mixed.views.map { it.sourceIndex })

        val empty = planPoseImport(emptyList())
        assertEquals("导入的姿势", empty.packName)
        assertTrue(empty.views.isEmpty())
    }

    @Test
    fun overlaySettingsSanitizeAlphaRotationAndIds() {
        val clampedLow = PoseOverlaySettings(alpha = 0.05f).sanitized()
        assertEquals(0.25f, clampedLow.alpha, 1e-5f)
        val clampedHigh = PoseOverlaySettings(alpha = 2f).sanitized()
        assertEquals(0.85f, clampedHigh.alpha, 1e-5f)
        val nanAlpha = PoseOverlaySettings(alpha = Float.NaN).sanitized()
        assertEquals(0.6f, nanAlpha.alpha, 1e-5f)

        assertEquals(90f, PoseOverlaySettings(rotationDeg = 450f).sanitized().rotationDeg, 1e-5f)
        assertEquals(270f, PoseOverlaySettings(rotationDeg = -90f).sanitized().rotationDeg, 1e-5f)
        assertEquals(90f, PoseOverlaySettings(rotationDeg = 46f).sanitized().rotationDeg, 1e-5f)
        assertEquals(0f, PoseOverlaySettings(rotationDeg = 44f).sanitized().rotationDeg, 1e-5f)
        assertEquals(0f, PoseOverlaySettings(rotationDeg = Float.NaN).sanitized().rotationDeg, 1e-5f)

        val onlyPack = PoseOverlaySettings(packId = "p", viewId = null).sanitized()
        assertNull(onlyPack.packId)
        assertNull(onlyPack.viewId)
        assertFalse(onlyPack.active)

        val blank = PoseOverlaySettings(packId = " ", viewId = "v").sanitized()
        assertFalse(blank.active)

        val active = PoseOverlaySettings(packId = "p", viewId = "v").sanitized()
        assertTrue(active.active)
        assertEquals("p", active.packId)
        assertEquals("v", active.viewId)
    }

    @Test
    fun overlaySettingsSanitizeGestureTransformBounds() {
        val clamped = PoseOverlaySettings(
            packId = "p",
            viewId = "v",
            scale = 9f,
            offsetX = -3f,
            offsetY = 4f,
        ).sanitized()
        assertEquals(POSE_SCALE_MAX, clamped.scale, 1e-5f)
        assertEquals(-POSE_OFFSET_LIMIT, clamped.offsetX, 1e-5f)
        assertEquals(POSE_OFFSET_LIMIT, clamped.offsetY, 1e-5f)

        val low = PoseOverlaySettings(packId = "p", viewId = "v", scale = 0.01f).sanitized()
        assertEquals(POSE_SCALE_MIN, low.scale, 1e-5f)

        val nan = PoseOverlaySettings(
            packId = "p",
            viewId = "v",
            scale = Float.NaN,
            offsetX = Float.NaN,
            offsetY = Float.POSITIVE_INFINITY,
        ).sanitized()
        assertEquals(POSE_SCALE_DEFAULT, nan.scale, 1e-5f)
        assertEquals(0f, nan.offsetX, 1e-5f)
        assertEquals(0f, nan.offsetY, 1e-5f)

        val inactive = PoseOverlaySettings(scale = 2f, offsetX = 0.2f, offsetY = -0.3f).sanitized()
        assertEquals(POSE_SCALE_DEFAULT, inactive.scale, 1e-5f)
        assertEquals(0f, inactive.offsetX, 1e-5f)
        assertEquals(0f, inactive.offsetY, 1e-5f)
    }

    @Test
    fun withPoseResetsGestureTransformAndResetRestoresCenter() {
        val placed = PoseOverlaySettings(
            packId = "p",
            viewId = "v",
            alpha = 0.4f,
            mirror = true,
            rotationDeg = 90f,
            color = PoseColor.CYAN,
            scale = 2f,
            offsetX = 0.2f,
            offsetY = -0.1f,
        )
        assertTrue(placed.transformed)
        assertEquals(placed, placed.withPose("p", "v"))

        val switched = placed.withPose("p", "v2")
        assertEquals("v2", switched.viewId)
        assertEquals(POSE_SCALE_DEFAULT, switched.scale, 1e-5f)
        assertEquals(0f, switched.offsetX, 1e-5f)
        assertEquals(0f, switched.offsetY, 1e-5f)
        assertEquals(0.4f, switched.alpha, 1e-5f)
        assertTrue(switched.mirror)
        assertEquals(90f, switched.rotationDeg, 1e-5f)
        assertEquals(PoseColor.CYAN, switched.color)
        assertFalse(switched.transformed)

        val cleared = placed.withPose(null, null)
        assertFalse(cleared.active)
        assertFalse(cleared.transformed)

        val reset = placed.resetTransform()
        assertEquals(POSE_SCALE_DEFAULT, reset.scale, 1e-5f)
        assertEquals(0f, reset.offsetX, 1e-5f)
        assertEquals(0f, reset.offsetY, 1e-5f)
        assertTrue(reset.active)
        assertFalse(reset.transformed)
    }

    @Test
    fun gestureTransformPansAndZoomsAroundCentroid() {
        val base = PoseOverlaySettings(packId = "p", viewId = "v")

        val panned = base.transformedByGesture(
            viewWidth = 1000f,
            viewHeight = 500f,
            centroidX = 300f,
            centroidY = 200f,
            panX = 100f,
            panY = 50f,
            zoom = 1f,
        )
        assertEquals(1f, panned.scale, 1e-5f)
        assertEquals(0.1f, panned.offsetX, 1e-5f)
        assertEquals(0.1f, panned.offsetY, 1e-5f)

        val centeredZoom = base.transformedByGesture(1000f, 500f, 500f, 250f, 0f, 0f, 2f)
        assertEquals(2f, centeredZoom.scale, 1e-5f)
        assertEquals(0f, centeredZoom.offsetX, 1e-5f)
        assertEquals(0f, centeredZoom.offsetY, 1e-5f)

        val cornerZoom = base.transformedByGesture(1000f, 500f, 700f, 350f, 0f, 0f, 2f)
        assertEquals(2f, cornerZoom.scale, 1e-5f)
        assertEquals(-0.2f, cornerZoom.offsetX, 1e-5f)
        assertEquals(-0.2f, cornerZoom.offsetY, 1e-5f)

        val clamped = base.transformedByGesture(1000f, 500f, 300f, 200f, 5000f, -5000f, 100f)
        assertEquals(POSE_SCALE_MAX, clamped.scale, 1e-5f)
        assertEquals(POSE_OFFSET_LIMIT, clamped.offsetX, 1e-5f)
        assertEquals(-POSE_OFFSET_LIMIT, clamped.offsetY, 1e-5f)

        val minScale = base.transformedByGesture(1000f, 500f, 500f, 250f, 0f, 0f, 0.01f)
        assertEquals(POSE_SCALE_MIN, minScale.scale, 1e-5f)

        assertEquals(base, base.transformedByGesture(0f, 500f, 500f, 250f, 10f, 10f, 2f))
    }

    @Test
    fun alphaLevelsFollowReferenceQuantization() {
        assertEquals(PoseAlphaLevel.A25, PoseAlphaLevel.forAlpha(0.25f))
        assertEquals(PoseAlphaLevel.A40, PoseAlphaLevel.forAlpha(0.4f))
        assertEquals(PoseAlphaLevel.A60, PoseAlphaLevel.forAlpha(0.6f))
        assertEquals(PoseAlphaLevel.A85, PoseAlphaLevel.forAlpha(0.85f))
        assertEquals(PoseAlphaLevel.A60, PoseAlphaLevel.forAlpha(Float.NaN))
        assertEquals(PoseAlphaLevel.A25, PoseAlphaLevel.forAlpha(0.1f))
        assertEquals(PoseAlphaLevel.A85, PoseAlphaLevel.forAlpha(2f))
        assertEquals(PoseAlphaLevel.A40, PoseAlphaLevel.forAlpha(0.5f))
        assertEquals(0x44, PoseAlphaLevel.A25.mainAlpha)
        assertEquals(0x33, PoseAlphaLevel.A25.outlineAlpha)
        assertEquals(0x11, PoseAlphaLevel.A25.detailAlpha)
        assertEquals(0x99, PoseAlphaLevel.A60.mainAlpha)
        assertEquals(0x66, PoseAlphaLevel.A60.outlineAlpha)
        assertEquals(0x44, PoseAlphaLevel.A60.detailAlpha)
    }

    @Test
    fun poseDisplayNameTrimsWhitespace() {
        assertEquals("spring-01", poseDisplayName("  spring-01  "))
        assertEquals("custom-pose", poseDisplayName("custom-pose"))
        assertEquals("站姿", poseDisplayName("站姿"))
        assertEquals("", poseDisplayName("   "))
    }
}
