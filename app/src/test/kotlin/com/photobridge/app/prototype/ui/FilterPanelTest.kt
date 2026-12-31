package com.photobridge.app.prototype.ui

import com.photobridge.app.prototype.domain.Tool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FilterPanelTest {
    @Test fun opensBuiltinsAndAllowsSwitchingOrCollapsing() {
        val sections = SectionAccordionState(firstSectionOf(Tool.STYLE, "skin"))
        assertEquals("内置滤镜", sections.selected)
        sections.toggle("用户 LUT")
        assertEquals("用户 LUT", sections.selected)
        sections.toggle("用户 LUT")
        assertNull(sections.selected)
        assertEquals("内置滤镜", firstSectionOf(Tool.STYLE, "shape"))
    }
}
