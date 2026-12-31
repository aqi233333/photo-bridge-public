package com.photobridge.core.plan

import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.ViewportSpec
import com.photobridge.core.render.RenderLimit
import com.photobridge.core.render.RenderPurpose
import com.photobridge.core.render.RenderRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File

class ViewportPlannerTest {
    @Test
    fun cropIsAppliedAfterPreviewAndOutputScaleIsChosen() {
        val crop = ViewportSpec(left = 0.25, top = 0.25, right = 0.75, bottom = 0.75)
        val preview = ViewportPlanner.plan(crop, 6000, 4000, 2560, RenderPurpose.PREVIEW)
        assertEquals(ViewportGeometry(6000, 4000, 2560, 1707, 1280, 853), preview)
        val full = ViewportPlanner.plan(crop, 6000, 4000, 0, RenderPurpose.FIXED_OUTPUT)
        assertEquals(ViewportGeometry(6000, 4000, 6000, 4000, 3000, 2000), full)
        val output = ViewportPlanner.plan(crop, 6000, 4000, 1920, RenderPurpose.FIXED_OUTPUT)
        assertEquals(ViewportGeometry(6000, 4000, 3840, 2560, 1920, 1280), output)
        val rotated = ViewportPlanner.plan(crop.rotateClockwise(), 6000, 4000, 2560, RenderPurpose.PREVIEW)
        assertEquals(preview.copy(width = preview.height, height = preview.width), rotated)
    }

    @Test
    fun scalesDecodeAndOutputToMaxSide() {
        val plan = ViewportPlanner.plan(ViewportSpec(), 4000, 3000, 2000)
        assertEquals(4000, plan.sourceWidth)
        assertEquals(3000, plan.sourceHeight)
        assertEquals(2000, plan.decodeWidth)
        assertEquals(1500, plan.decodeHeight)
        assertEquals(2000, plan.width)
        assertEquals(1500, plan.height)
    }

    @Test
    fun zeroMaxSideKeepsSourceSize() {
        val plan = ViewportPlanner.plan(ViewportSpec(), 640, 480, 0)
        assertEquals(640, plan.decodeWidth)
        assertEquals(480, plan.decodeHeight)
        assertEquals(640, plan.width)
        assertEquals(480, plan.height)
    }

    @Test
    fun budgetRejectsWhenScratchExceedsRequest() {
        val request =
            RenderRequest(
                source = File("unused.jpg"),
                sourceRevision = "revision",
                recipe = RecipeDocument.empty(),
                maxSide = 0,
                purpose = RenderPurpose.PREVIEW,
            )
        val geometry = ViewportGeometry(4000, 3000, 4000, 3000, 4000, 3000)
        val failure =
            assertThrows(RenderLimit::class.java) {
                RenderBudget.plan(
                    request = request,
                    geometry = geometry,
                    baseScratchBytes = 0,
                    warpPlannedBytes = null,
                    lutBytes = 0,
                    effectBytes = 0,
                    effectBudget = 64L * 1024 * 1024,
                    scratchBytesPerPixel = 0,
                )
            }
        assertEquals("MEMORY_BUDGET_EXCEEDED", failure.code)
    }
}
