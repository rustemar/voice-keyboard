package com.tyraen.voicekeyboard.feature.ime

import android.view.inputmethod.InputConnection
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class LiveFieldDraftTest {
    private val position = DictationPosition().apply { reset(2, 2) }
    private val anchor = position.capture(DictationTarget.EDITOR)
    private var connected = true
    private var text = "Hi"
    private var writes = 0
    private val editor = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(InputConnection::class.java)) { _, method, args ->
        when (method.name) {
            "getTextBeforeCursor" -> text.takeLast(args[0] as Int)
            "getTextAfterCursor" -> ""
            "getSelectedText" -> null
            "setComposingText", "commitText" -> {
                writes++
                text = "Hi" + args[0]
                true
            }
            "finishComposingText" -> true
            else -> error(method.name)
        }
    } as InputConnection
    private val draft = LiveFieldDraft("recording", editor, position, 2) { connected }

    private fun start() {
        assertTrue(draft.show("one"))
        assertEquals("Hi one", text)
        assertTrue(draft.selection(6, 6, 2, 6))
    }

    @Test fun revisesAndCommitsOnce() {
        start()
        assertTrue(draft.show("two"))
        assertTrue(draft.show("two words"))
        assertTrue(draft.selection(12, 12, 2, 12))
        assertEquals(true, draft.finish("Two.", true))
        assertEquals("Hi Two. ", text)
        assertNull(draft.finish("Two.", true))
        assertEquals(4, writes) // Three hypotheses and exactly one final commit.
        position.selection(12, 12, 8, 8)
        assertTrue(anchor.valid)
    }

    @Test fun cancelOnlyReplacesTheOwnedRange() {
        start()
        assertEquals(true, draft.finish("", false))
        assertEquals("Hi", text)
    }

    @Test fun manualWhitespaceSurvivesRevisionsAndFinalCommit() {
        start()
        assertTrue(draft.insertManual(" "))
        assertEquals("Hi one ", text)
        assertTrue(draft.selection(7, 7, 2, 7))
        assertTrue(draft.insertManual("\n"))
        assertEquals("Hi one \n", text)
        assertTrue(draft.selection(8, 8, 2, 8))
        assertTrue(draft.show("one two"))
        assertEquals("Hi one \ntwo", text)
        assertTrue(draft.selection(text.length, text.length, 2, text.length))
        assertEquals(true, draft.finish("one two.", false))
        assertEquals("Hi one \ntwo.", text)
    }

    @Test fun manualPunctuationAndWordsSurviveSpeechCorrections() {
        start()
        assertTrue(draft.insertManual(","))
        assertTrue(draft.selection(text.length, text.length, 2, text.length))
        assertTrue(draft.insertManual(" typed"))
        assertEquals("Hi one, typed", text)
        assertTrue(draft.selection(text.length, text.length, 2, text.length))
        assertTrue(draft.show("one more"))
        assertEquals("Hi one, typed more", text)
    }

    @Test fun manualInsertionRejectsLostEditor() {
        start()
        connected = false
        assertFalse(draft.insertManual(" "))
        assertEquals("Hi one", text)
        assertEquals(1, writes)
    }

    @Test fun changedEditorOrTextPreventsReplacement() {
        start()
        text = "Hi new"
        assertEquals(false, draft.finish("Two.", true))
        assertEquals("Hi new", text)
        assertFalse(anchor.valid)
    }

    @Test fun lostConnectionPreventsUpdates() {
        start()
        connected = false
        assertFalse(draft.show("two"))
        assertEquals(false, draft.finish("Two.", true))
        assertEquals(1, writes)
    }

    @Test fun lostCompositionOrMovedCursorRevokesDelivery() {
        start()
        assertFalse(draft.selection(3, 3, -1, -1))
        assertFalse(anchor.valid)
        assertFalse(draft.show("two"))
        assertEquals(1, writes)
    }

    @Test fun missingAcknowledgementNeverAppends() {
        assertTrue(draft.show("one"))
        assertTrue(draft.show("two"))
        assertEquals(false, draft.finish("Two.", false))
        assertEquals(1, writes)
    }

    @Test fun existingComposingRangeIsNeverReplaced() {
        position.selection(2, 2, 2, 2, 0, 2)
        position.capture(DictationTarget.EDITOR)
        assertNull(position.draftOffset)
        val next = LiveFieldDraft("next", editor, position, 2) { true }
        assertFalse(next.show("one"))
        assertEquals(0, writes)
        position.selection(2, 2, 2, 2)
        assertEquals(2, position.draftOffset)
    }

    @Test fun decoderCanWithdrawAProvisionalResult() {
        start()
        assertFalse(draft.show(""))
        assertEquals("Hi", text)
        assertNull(draft.finish("Done", true))
    }

    @Test fun requiresCollapsedSelectionAndNoPendingCommit() {
        position.reset(1, 2)
        position.capture(DictationTarget.EDITOR)
        assertNull(position.draftOffset)
        position.reset(2, 2)
        position.capture(DictationTarget.EDITOR)
        assertEquals(2, position.draftOffset)
        position.commit(4) { true }
        assertNull(position.draftOffset)
    }
}
