package com.tyraen.voicekeyboard.feature.ime

import com.tyraen.voicekeyboard.feature.ime.ProcessingQueue.ProcessingPhase.POST_PROCESSING
import com.tyraen.voicekeyboard.feature.ime.ProcessingQueue.ProcessingPhase.TRANSCRIBING
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechRouteStatusTest {
    private val status = SpeechRouteStatus()
    private val primary = SpeechRoute(isBackup = false)
    private val backup = SpeechRoute(isBackup = true)

    @Test fun `empty dictation feedback belongs only to its original visible idle editor`() {
        fun show(editor: Long? = 1L, visible: Boolean = true, allowed: Boolean = true,
                 phase: InputPhase = InputPhase.Ready) =
            canShowEmptyDictation(1L, editor, visible, allowed, phase)
        assertTrue(show())
        assertFalse(show(editor = 2L))
        assertFalse(show(editor = null))
        assertFalse(show(visible = false))
        assertFalse(show(allowed = false))
        assertFalse(show(phase = InputPhase.Capturing(0)))
        assertFalse(show(phase = InputPhase.Failed(1)))
    }

    @Test fun `a single profile leaves the normal status alone`() {
        assertNull(status.onQueueCountChanged(1))
        assertNull(status.attempt(TRANSCRIBING, false))
        assertNull(status.onQueueCountChanged(0))
    }

    @Test fun `fallback replaces the primary marker until post-processing and shows one final result`() {
        status.route = primary
        assertEquals(primary, status.attempt(TRANSCRIBING, false))
        status.route = backup
        assertEquals(backup, status.attempt(TRANSCRIBING, false))
        assertNull(status.attempt(POST_PROCESSING, false))
        val result = backup.copy(completed = true)
        status.route = result
        assertNull(status.attempt(TRANSCRIBING, false))
        assertEquals(result, status.onQueueCountChanged(0))
        assertNull(status.onQueueCountChanged(0))
    }

    @Test fun `queued work keeps the active attempt but suppresses its completion notice`() {
        status.route = backup
        assertNull(status.onQueueCountChanged(2))
        assertEquals(backup, status.attempt(TRANSCRIBING, false))
        status.route = backup.copy(completed = true)
        assertNull(status.onQueueCountChanged(1))
        assertNull(status.attempt(TRANSCRIBING, false))
        val result = primary.copy(completed = true)
        status.route = result
        assertEquals(result, status.onQueueCountChanged(0))
    }

    @Test fun `cancellation or failure cannot become a successful result`() {
        status.route = primary
        assertNull(status.onQueueCountChanged(0))
        assertNull(status.attempt(TRANSCRIBING, false))
        status.route = backup
        status.route = null
        assertNull(status.onQueueCountChanged(0))
    }

    @Test fun `a different field cannot inherit a completed hint and passwords hide the attempt`() {
        status.route = backup
        assertNull(status.attempt(TRANSCRIBING, true))
        status.clearResult()
        assertEquals(backup, status.attempt(TRANSCRIBING, false))
        status.route = backup.copy(completed = true)
        status.clearResult()
        assertNull(status.onQueueCountChanged(0))
    }
}
