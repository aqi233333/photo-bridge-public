package com.photobridge.app.diagnostics

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiagnosticReportIndexTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun groupsReviewedCrashWithItsOriginalApprovedArchive() {
        val source = temp.newFile("crash-reviewed-1000-report.txt")
        val approved = temp.newFile("cloud-approved-crash-pending-1000-report.zip")
        assertEquals(approved.name, DiagnosticReportIndex.approvedName(source))
        val indexed = DiagnosticReportIndex.entries(listOf(source, approved), setOf(approved.name)).single()
        assertEquals(DiagnosticReportStatus.UPLOADED, indexed.status)
        assertEquals(source, indexed.source)
        assertEquals(approved, indexed.approved)
        assertEquals(1000L, indexed.timestamp)
    }

    @Test
    fun retainsDeclinedAndQueuedReportsWithoutExposingUnrelatedFiles() {
        val local = temp.newFile("crash-reviewed-1000-a.txt")
        val ptp = temp.newFile("ptp-2000-b.txt")
        val queue = temp.newFile("cloud-approved-ptp-2000-b.zip")
        val orphan = temp.newFile("cloud-approved-crash-pending-3000-c.zip")
        val unrelated = temp.newFile("current.log")
        val entries = DiagnosticReportIndex.entries(listOf(local, ptp, queue, orphan, unrelated), emptySet())
        assertEquals(3, entries.size)
        assertEquals(DiagnosticReportStatus.QUEUED, entries[0].status)
        assertNull(entries[0].source)
        assertEquals(DiagnosticReportKind.PTP, entries[1].kind)
        assertEquals(DiagnosticReportStatus.QUEUED, entries[1].status)
        assertEquals(DiagnosticReportStatus.LOCAL, entries[2].status)
    }
    @Test
    fun feedbackAppearsAsItsOwnReportType() {
        val source = temp.newFile("feedback-4000-report.txt")
        val endpointId = "a".repeat(64)
        val archive = temp.newFile("cloud-approved-$endpointId-feedback-4000-report.zip")
        val entry = DiagnosticReportIndex.entries(listOf(source, archive), emptySet()).single()
        assertEquals(DiagnosticReportKind.FEEDBACK, entry.kind)
        assertEquals(DiagnosticReportStatus.QUEUED, entry.status)
        assertEquals(archive.name, DiagnosticReportIndex.approvedName(source, endpointId))
    }
}
