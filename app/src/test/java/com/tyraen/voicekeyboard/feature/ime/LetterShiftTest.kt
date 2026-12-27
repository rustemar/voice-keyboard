package com.tyraen.voicekeyboard.feature.ime

import org.junit.Assert.*
import org.junit.Test

class LetterShiftTest {
    private val shift = LetterShift()

    @Test fun sentenceCaseCanBeSuppressedForExactlyOneWord() {
        shift.sentenceStart = true
        assertTrue(shift.uppercase)
        assertFalse(shift.forcedUpper)
        shift.tap()
        assertFalse(shift.uppercase)
        assertFalse(shift.automatic)
        shift.consume()
        assertTrue(shift.automatic)
        assertFalse(shift.uppercase)
        shift.sentenceStart = true
        assertTrue(shift.uppercase)
    }

    @Test fun explicitShiftAndLockWinOverEditorUpdates() {
        shift.tap()
        assertTrue(shift.forcedUpper)
        shift.consume()
        assertFalse(shift.uppercase)
        shift.hold()
        repeat(2) { shift.consume() }
        assertTrue(shift.locked)
        shift.sentenceStart = true
        shift.tap()
        assertFalse(shift.uppercase)
        assertFalse(shift.locked)
        shift.hold()
        shift.reset()
        assertFalse(shift.locked)
        assertTrue(shift.automatic)
    }
}
