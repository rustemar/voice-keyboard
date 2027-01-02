package com.tyraen.voicekeyboard.feature.recognition

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecognitionSheetStateTest {
    private val sampleDraft = "مرحبا هذا اختبار"

    @Test
    fun initialStateOffersStartAndSettings() {
        val state = RecognitionSheetState()
        assertEquals(RecognitionPhase.IDLE, state.phase)
        assertEquals(RecognitionPrimaryControl.START, state.primaryControl)
        assertTrue(state.showsSettings)
        assertFalse(state.isActive)
        assertFalse(state.canStop)
        assertFalse(state.acceptResult())
    }

    @Test
    fun checkingIsActiveAndHidesSettings() {
        val state = RecognitionSheetState()
        assertTrue(state.start())
        assertEquals(RecognitionPhase.CHECKING, state.phase)
        assertEquals(RecognitionPrimaryControl.CHECKING, state.primaryControl)
        assertTrue(state.isActive)
        assertFalse(state.showsSettings)
        assertFalse(state.canStop)
        // A second start while checking must not open another request.
        assertFalse(state.start())
        assertFalse(state.stop())
    }

    @Test
    fun recordingEnablesSingleStop() {
        val state = RecognitionSheetState()
        assertTrue(state.start())
        assertTrue(state.ready())
        assertEquals(RecognitionPhase.RECORDING, state.phase)
        assertEquals(RecognitionPrimaryControl.STOP, state.primaryControl)
        assertTrue(state.canStop)
        assertTrue(state.isActive)
        assertFalse(state.showsSettings)
        assertFalse(state.ready())

        assertTrue(state.stop())
        assertEquals(RecognitionPhase.TRANSCRIBING, state.phase)
        assertEquals(RecognitionPrimaryControl.TRANSCRIBING, state.primaryControl)
        assertFalse(state.canStop)
        assertTrue(state.isActive)
        assertFalse(state.showsSettings)
        // Double-stop is rejected by the state machine.
        assertFalse(state.stop())
        assertFalse(state.endOfSpeech())
        assertEquals(RecognitionPhase.TRANSCRIBING, state.phase)
    }

    @Test
    fun endOfSpeechMovesRecordingToTranscribingOnce() {
        val state = RecognitionSheetState()
        assertTrue(state.start())
        assertTrue(state.ready())
        assertTrue(state.endOfSpeech())
        assertEquals(RecognitionPhase.TRANSCRIBING, state.phase)
        assertFalse(state.canStop)
        assertFalse(state.endOfSpeech())
        assertFalse(state.stop())
    }

    @Test
    fun resultAcceptedOncePerRequest() {
        val state = RecognitionSheetState()
        assertFalse(state.acceptResult())
        assertTrue(state.start())
        assertTrue(state.acceptResult())
        assertFalse(state.acceptResult())
        assertFalse(state.acceptResult())

        state.reset()
        assertEquals(RecognitionPhase.IDLE, state.phase)
        assertTrue(state.start())
        assertTrue(state.ready())
        assertTrue(state.stop())
        assertTrue(state.acceptResult())
        assertFalse(state.acceptResult())
    }

    @Test
    fun errorReturnsToIdleControls() {
        for (active in listOf(false, true)) {
            val state = RecognitionSheetState()
            assertTrue(state.start())
            if (active) {
                assertTrue(state.ready())
                assertTrue(state.stop())
            }
            assertTrue(state.error())
            assertEquals(RecognitionPhase.ERROR, state.phase)
            assertEquals(RecognitionPrimaryControl.START, state.primaryControl)
            assertTrue(state.showsSettings)
            assertFalse(state.isActive)
            assertFalse(state.canStop)
            assertFalse(state.acceptResult())
            // Retrying from an error starts a fresh request.
            assertTrue(state.start())
            assertEquals(RecognitionPhase.CHECKING, state.phase)
        }
    }

    @Test
    fun rejectedRequestIsTerminalAndHidesSettings() {
        val state = RecognitionSheetState()
        assertTrue(state.start())
        assertTrue(state.reject())
        assertEquals(RecognitionPhase.REJECTED, state.phase)
        assertEquals(RecognitionPrimaryControl.HIDDEN, state.primaryControl)
        assertFalse(state.showsSettings)
        assertFalse(state.isActive)
        assertFalse(state.start())
        assertFalse(state.reject())
        assertFalse(state.error())
        assertEquals(RecognitionPhase.REJECTED, state.phase)
    }

    @Test
    fun consentOffersSettingsAndOneTimeAllow() {
        val state = RecognitionSheetState()
        assertTrue(state.start())
        assertTrue(state.needsConsent())
        assertEquals(RecognitionPhase.CONSENT, state.phase)
        assertEquals(RecognitionPrimaryControl.HIDDEN, state.primaryControl)
        assertTrue(state.showsSettings)
        assertFalse(state.isActive)
        assertFalse(state.start())
        assertFalse(state.ready())
        assertFalse(state.needsConsent())

        assertTrue(state.allowOnce())
        assertEquals(RecognitionPhase.CHECKING, state.phase)
        assertFalse(state.showsSettings)
        assertFalse(state.allowOnce())
    }

    @Test
    fun draftAppearsOnlyForActivePhases() {
        val draft = RecognitionDraftBuffer()
        assertNull(draft.text)
        assertFalse(draft.accept(sampleDraft, RecognitionPhase.IDLE))
        assertFalse(draft.accept(sampleDraft, RecognitionPhase.ERROR))
        assertFalse(draft.accept(sampleDraft, RecognitionPhase.CONSENT))
        assertFalse(draft.accept(sampleDraft, RecognitionPhase.REJECTED))
        assertNull(draft.text)

        assertTrue(draft.accept(sampleDraft, RecognitionPhase.CHECKING))
        assertEquals(sampleDraft, draft.text)
        assertFalse(draft.accept(sampleDraft, RecognitionPhase.RECORDING))
        assertTrue(draft.accept("مرحبا", RecognitionPhase.RECORDING))
        assertEquals("مرحبا", draft.text)
        // Clearing (e.g. stop or an aborted stream) hides the card while recording.
        assertTrue(draft.accept(null, RecognitionPhase.RECORDING))
        assertNull(draft.text)
        assertFalse(draft.accept("", RecognitionPhase.CHECKING))
    }

    @Test
    fun draftStaysFrozenWhileTranscribing() {
        val draft = RecognitionDraftBuffer()
        assertTrue(draft.accept(sampleDraft, RecognitionPhase.RECORDING))
        // The service clears its draft when the recording stops; keep the last words visible.
        assertFalse(draft.accept(null, RecognitionPhase.TRANSCRIBING))
        assertEquals(sampleDraft, draft.text)
        assertFalse(draft.accept("", RecognitionPhase.TRANSCRIBING))
        assertEquals(sampleDraft, draft.text)
        assertTrue(draft.accept("مرحبا هذا اختبار أخير", RecognitionPhase.TRANSCRIBING))
        assertEquals("مرحبا هذا اختبار أخير", draft.text)

        // Leaving the active states drops the frozen draft.
        assertTrue(draft.accept(null, RecognitionPhase.ERROR))
        assertNull(draft.text)
        assertFalse(draft.accept(null, RecognitionPhase.ERROR))
    }

    @Test
    fun clearReportsWhetherDraftWasVisible() {
        val draft = RecognitionDraftBuffer()
        assertFalse(draft.clear())
        assertTrue(draft.accept("text", RecognitionPhase.RECORDING))
        assertTrue(draft.clear())
        assertNull(draft.text)
        assertFalse(draft.clear())
    }

    @Test
    fun resultPayloadRejectsEmptyResults() {
        assertNull(recognitionResultPayload(null))
        assertNull(recognitionResultPayload(emptyList()))

        val source = mutableListOf("نص واحد", "second")
        val payload = recognitionResultPayload(source)
        assertNotNull(payload)
        assertEquals(listOf("نص واحد", "second"), payload)
        // The delivered list is independent of the recognizer bundle.
        source.clear()
        assertEquals(2, payload!!.size)
        assertEquals("نص واحد", payload[0])
    }
}
