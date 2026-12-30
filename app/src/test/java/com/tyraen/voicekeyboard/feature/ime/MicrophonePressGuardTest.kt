package com.tyraen.voicekeyboard.feature.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MicrophonePressGuardTest {
    private val guard = MicrophonePressGuard()
    private val capture = InputPhase.Capturing(100)

    @Test fun `letter mic shortens standard holds without delaying faster gestures`() {
        assertEquals(280L, letterMicHoldDelayMs(400))
        assertEquals(280L, letterMicHoldDelayMs(500))
        assertEquals(200L, letterMicHoldDelayMs(200))
    }

    @Test fun `letter mic respects extended touch and hold settings`() {
        assertEquals(600L, letterMicHoldDelayMs(600))
        assertEquals(1000L, letterMicHoldDelayMs(1000))
        assertEquals(1500L, letterMicHoldDelayMs(1500))
    }

    @Test fun `short tap from idle latches capture and re-enables silence detection`() {
        guard.press(InputPhase.Ready, capture)

        assertTrue(guard.holds(capture))
        assertFalse(guard.shouldFinish(capture, longPress = false))
        assertFalse(guard.holds(capture))
    }

    @Test fun `held press from idle finishes once on release`() {
        guard.press(InputPhase.Ready, capture)

        assertTrue(guard.holds(capture))
        assertTrue(guard.shouldFinish(capture, longPress = true))
        assertFalse(guard.holds(capture))
        assertFalse(guard.shouldFinish(capture, longPress = true))
    }

    @Test fun `tapping or holding a capture already running stops the same capture`() {
        for (longPress in listOf(false, true)) {
            guard.press(capture, capture)
            assertTrue(guard.shouldFinish(capture, longPress))
        }
    }

    @Test fun `cancelling a touch discards only a capture started on that touch`() {
        guard.press(capture, capture)
        assertFalse(guard.shouldDiscard(capture))
        assertFalse(guard.holds(capture))

        guard.press(InputPhase.Ready, capture)
        assertTrue(guard.shouldDiscard(capture))
        assertFalse(guard.shouldFinish(capture, longPress = true))
    }

    @Test fun `release or cancel after another stop cannot affect the next recording`() {
        val replacement = InputPhase.Capturing(capture.startTimeMs)
        for (before in listOf(InputPhase.Ready, capture)) {
            guard.press(before, capture)
            assertFalse(guard.holds(replacement))
            assertFalse(guard.shouldFinish(replacement, longPress = true))
            guard.press(before, capture)
            assertFalse(guard.shouldDiscard(replacement))
            guard.press(before, capture)
            assertFalse(guard.shouldFinish(InputPhase.Ready, longPress = false))
        }
    }

    @Test fun `a blocked or failed start cannot acquire a later capture`() {
        for (after in listOf(InputPhase.Ready, InputPhase.Failed(1))) {
            guard.press(InputPhase.Ready, after)
            assertFalse(guard.holds(capture))
            assertFalse(guard.shouldFinish(capture, longPress = true))
        }
    }
}
