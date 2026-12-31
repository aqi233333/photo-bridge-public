package com.photobridge.app.prototype.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourceBatchImportTest {
    @Test
    fun failedFileDoesNotStopRemainingFiles() = runBlocking {
        val summary = importResourceBatch(listOf("bad", "new", "duplicate", "archived"), { it }) { _, name ->
            when (name) {
                "bad" -> error("invalid")
                "new" -> ResourceInstall.INSTALLED
                "duplicate" -> ResourceInstall.DUPLICATE
                else -> ResourceInstall.RESTORED
            }
        }
        assertEquals(1, summary.installed)
        assertEquals(1, summary.restored)
        assertEquals(1, summary.duplicates)
        assertEquals(1, summary.failed)
        assertEquals(listOf("bad：invalid"), summary.errors)
    }

    @Test
    fun cancellationStopsBatch() = runBlocking {
        val attempted = mutableListOf<Int>()
        val result = runCatching {
            importResourceBatch(listOf(1, 2, 3), { it.toString() }) { item, _ ->
                attempted += item
                if (item == 2) throw CancellationException()
                ResourceInstall.INSTALLED
            }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(listOf(1, 2), attempted)
    }

    @Test
    fun pngRecognitionRequiresFullSignature() {
        val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        assertTrue(LutPng.isPng(signature))
        assertFalse(LutPng.isPng(signature.copyOf(4)))
        assertFalse(LutPng.isPng(signature.copyOf().apply { this[7] = 0 }))
    }
}
