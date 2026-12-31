package com.photobridge.core.editor

import com.photobridge.core.model.PortraitCodec
import com.photobridge.core.model.PortraitShapeCodec
import com.photobridge.core.model.PortraitShapeSpec
import com.photobridge.core.model.PortraitSkinSpec
import com.photobridge.core.model.RawDevelopCodec
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.RecipeHead
import com.photobridge.core.model.RecipeValidator
import com.photobridge.core.model.SaveResult
import com.photobridge.core.model.ToneCodec
import java.util.ArrayDeque

data class DraftSnapshot(
    val document: RecipeDocument,
    val sequence: Long,
    val canUndo: Boolean,
    val canRedo: Boolean,
    val gestureActive: Boolean,
)

class EditorDraft(
    initial: RecipeHead,
    private val historyLimit: Int = 100,
) {
    private var document = initial.document
    private var sequence = initial.savedSequence
    private var gestureStart: RecipeDocument? = null
    private val undo = ArrayDeque<RecipeDocument>()
    private val redo = ArrayDeque<RecipeDocument>()

    init {
        require(historyLimit in 1..1000)
    }

    fun snapshot() = DraftSnapshot(document, sequence, undo.isNotEmpty(), redo.isNotEmpty(), gestureStart != null)

    fun beginGesture() {
        check(gestureStart == null)
        mutable()
        gestureStart = document
    }

    fun replace(next: RecipeDocument) {
        check(gestureStart == null)
        mutable()
        check(!next.readOnly)
        valid(next)
        commit(next)
    }

    fun updateTone(
        key: String,
        value: Double,
    ) = edit { ToneCodec.update(it, key, value) }

    fun updateHsl(values: List<Double>) = edit { ToneCodec.updateHsl(it, values) }

    fun updateRaw(
        key: String,
        value: Double,
    ) = edit { RawDevelopCodec.update(it, key, value) }


    fun updatePortrait(spec: PortraitSkinSpec?) = edit { PortraitCodec.update(it, spec) }

    fun updatePortraitCombined(
        skin: PortraitSkinSpec?,
        shape: PortraitShapeSpec?,
    ) = edit { PortraitShapeCodec.update(PortraitCodec.update(it, skin), shape) }






    fun endGesture(apply: Boolean) {
        val start = checkNotNull(gestureStart)
        gestureStart = null
        val next = document
        document = start
        if (apply) commit(next)
    }

    fun undo() {
        check(gestureStart == null)
        if (undo.isEmpty()) return
        redo.addLast(document)
        document = undo.removeLast()
        advance()
    }

    fun redo() {
        check(gestureStart == null)
        if (redo.isEmpty()) return
        undo.addLast(document)
        document = redo.removeLast()
        advance()
    }

    fun acceptCheckpoint(head: RecipeHead) {
        sequence = maxOf(sequence, head.savedSequence)
    }

    private fun mutable() = document.also { check(!it.readOnly) }

    private inline fun edit(mutate: (RecipeDocument) -> RecipeDocument) {
        val next = mutate(mutable())
        if (gestureStart == null) commit(next) else document = next
    }

    private fun valid(next: RecipeDocument) =
        next.also {
            RecipeValidator.firstIssue(it)?.let { issue -> check(false) { "${issue.code}: ${issue.message}" } }
        }

    private fun commit(next: RecipeDocument) {
        if (document.hash == next.hash) return
        undo.addLast(document)
        while (undo.size > historyLimit) undo.removeFirst()
        redo.clear()
        document = next
        advance()
    }

    private fun advance() {
        check(sequence < Long.MAX_VALUE)
        sequence++
    }
}

class SaveSession(
    initial: RecipeHead,
    private val write: (RecipeHead, Long, RecipeDocument) -> SaveResult,
) {
    private var head = initial
    private var conflicted = false

    @Synchronized fun save(draft: DraftSnapshot): SaveResult {
        check(!draft.gestureActive && !conflicted)
        if (draft.sequence <=
            head.savedSequence
        ) {
            return if (draft.document.hash == head.document.hash) SaveResult.Saved(head) else SaveResult.Stale(head)
        }
        val result = write(head, draft.sequence, draft.document)
        when (result) {
            is SaveResult.Saved -> head = result.head
            is SaveResult.Conflict -> conflicted = true
            is SaveResult.Stale -> Unit
        }
        return result
    }
}
