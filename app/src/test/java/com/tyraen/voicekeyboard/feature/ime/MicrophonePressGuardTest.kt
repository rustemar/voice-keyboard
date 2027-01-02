package com.tyraen.voicekeyboard.feature.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MicrophonePressGuardTest {
    private val guard = MicrophonePressGuard()
    private val capture = InputPhase.Capturing(100)

    @Test fun `a draft moving the microphone cannot turn a steady hold into a drag away`() {
        val area = MicrophoneTouchBounds(8)
        area.down(124f, 408f, 24f, 8f, 48, 42)
        // The layout moves the key down 34 pixels, so y is now negative in the view.
        assertTrue(area.contains(124f, 408f))
        assertTrue(area.containsTranslated(124f, 408f, 24f, -26f, 24f, -26f))
        assertFalse(area.contains(124f, 460f))
        assertFalse(area.contains(91f, 408f))
    }

    @Test fun `the tracked pointer can change index on an older Android device`() {
        val area = MicrophoneTouchBounds(8)
        area.down(124f, 408f, 24f, 8f, 48, 42)
        // Pointer 0 is now over another key. Index 1 is still at the original screen point.
        assertTrue(area.containsTranslated(330f, 500f, 230f, 66f, 24f, -26f))
        assertFalse(area.containsTranslated(330f, 500f, 230f, 66f, 56f, -26f))
        assertFalse(area.containsTranslated(330f, 500f, 230f, 66f, 24f, -43f))
    }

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

    @Test fun `a release after the hold deadline never starts hands-free dictation`() {
        val timeout = letterMicHoldDelayMs(500)
        assertTrue(isLetterMicTap(1000, 1100, timeout))
        assertTrue(isLetterMicTap(1000, 1279, timeout))
        assertFalse(isLetterMicTap(1000, 1280, timeout))
        assertFalse(isLetterMicTap(1000, 1500, timeout))
        assertFalse(isLetterMicTap(1000, 999, timeout))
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
