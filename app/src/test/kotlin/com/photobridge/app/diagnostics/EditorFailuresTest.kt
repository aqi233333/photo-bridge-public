package com.photobridge.app.diagnostics

import com.photobridge.core.render.RenderLimit
import java.io.File
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorFailuresTest {
    @Test
    fun deduplicatesFailuresAndOmitsPathsAndCancelledWork() {
        val gate = EditorFailures()
        val error = RenderLimit("WARP_GEOMETRY_MISMATCH", "/private/image.jpg")
        val text = requireNotNull(gate.describe("preview", error, 0L, "grid=2560x1707"))
        assertTrue(text.contains(error.code))
        assertTrue(text.contains("grid=2560x1707"))
        assertFalse(text.contains("image.jpg"))
        assertNull(gate.describe("preview", error, 59_999L))
        assertNotNull(gate.describe("export", error, 59_999L))
        assertNotNull(gate.describe("preview", RenderLimit("PORTRAIT_ANALYSIS_STALE", ""), 59_999L))
        assertNotNull(gate.describe("preview", error, 60_000L))
        assertNull(gate.describe("preview", IllegalStateException(CancellationException()), 60_001L))
    }

    @Test
    fun reportIsLocalUntilApprovedAndCanBeMatchedToUpload() {
        val report = File.createTempFile("editor-123-", ".txt")
        try {
            val local = DiagnosticReportIndex.entries(listOf(report), emptySet()).single()
            assertEquals(DiagnosticReportKind.EDITOR, local.kind)
            assertEquals(DiagnosticReportStatus.LOCAL, local.status)
            val approved = File(DiagnosticReportIndex.approvedName(report, "a".repeat(64)))
            assertEquals(local.id, DiagnosticReportIndex.idOf(approved))
        } finally {
            report.delete()
        }
    }
}
