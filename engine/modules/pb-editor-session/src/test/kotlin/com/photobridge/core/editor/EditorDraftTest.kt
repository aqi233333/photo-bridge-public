package com.photobridge.core.editor

import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.RecipeHead
import com.photobridge.core.model.ToneCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorDraftTest {
    private fun draft(historyLimit: Int = 100): EditorDraft =
        EditorDraft(RecipeHead("photo", "revision", 1, 0, RecipeDocument.empty()), historyLimit)

    private fun exposure(draft: EditorDraft): Double = ToneCodec.read(draft.snapshot().document).value("exposure")

    @Test
    fun parameterEditCreatesOneUndoStep() {
        val draft = draft()
        draft.updateTone("exposure", 0.5)
        assertTrue(draft.snapshot().canUndo)
        draft.undo()
        assertEquals(0.0, exposure(draft), 1e-9)
        assertFalse(draft.snapshot().canUndo)
    }

    @Test
    fun gestureCollapsesIntoOneEntry() {
        val draft = draft()
        draft.beginGesture()
        repeat(4) { draft.updateTone("exposure", 0.1 * (it + 1)) }
        draft.endGesture(true)
        draft.undo()
        assertEquals(0.0, exposure(draft), 1e-9)
        assertFalse(draft.snapshot().canUndo)
    }

    @Test
    fun cancelledGestureRestoresStart() {
        val draft = draft()
        draft.updateTone("exposure", 0.3)
        draft.beginGesture()
        draft.updateTone("exposure", 0.9)
        draft.endGesture(false)
        assertEquals(0.3, exposure(draft), 1e-9)
        assertFalse(draft.snapshot().gestureActive)
    }

    @Test
    fun historyIsBounded() {
        val draft = draft(historyLimit = 2)
        repeat(3) { draft.updateTone("exposure", 0.1 * (it + 1)) }
        draft.undo()
        draft.undo()
        assertFalse(draft.snapshot().canUndo)
    }

    @Test
    fun newEditClearsRedo() {
        val draft = draft()
        draft.updateTone("exposure", 0.5)
        draft.undo()
        assertTrue(draft.snapshot().canRedo)
        draft.updateTone("contrast", 5.0)
        assertFalse(draft.snapshot().canRedo)
    }

    @Test
    fun immutableDocumentRejectsEditingButKeepsItsHash() {
        val document = RecipeDocument.empty().asReadOnly()
        val draft = EditorDraft(RecipeHead("photo", "revision", 1, 0, document))
        assertThrows(IllegalStateException::class.java) { draft.beginGesture() }
        assertThrows(IllegalStateException::class.java) { draft.updateTone("exposure", 1.0) }
        assertEquals(document.hash, draft.snapshot().document.hash)
    }
}
