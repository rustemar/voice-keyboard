package com.tyraen.voicekeyboard.feature.ime

import org.junit.Assert.*
import org.junit.Test

class DictationPositionTest {
    private val cursor = DictationPosition()
    private fun capture() = cursor.capture(DictationTarget.EDITOR)

    @Test fun `unknown editor offsets never authorize delivery but the next capture can use a real callback`() {
        val unknown = capture()
        cursor.selection(-1, -1, 4, 4)
        assertFalse(unknown.valid)
        val known = capture()
        assertTrue(known.valid)
        cursor.selection(4, 4, -1, 4)
        assertFalse(known.valid)
        assertFalse(capture().valid)
    }

    @Test fun directTerminalWithoutSelectionRetainsManualOptInOnlyUntilAnEditOrSessionChange() {
        assertFalse(cursor.capture(DictationTarget.TERMINAL_REVIEW).valid)
        val first = cursor.capture(DictationTarget.TERMINAL_DIRECT)
        assertTrue(first.valid)
        cursor.edited()
        assertFalse(first.valid)
        val second = cursor.capture(DictationTarget.TERMINAL_DIRECT)
        cursor.reset()
        assertFalse(second.valid)
        val third = cursor.capture(DictationTarget.TERMINAL_DIRECT)
        cursor.selection(-1, -1, 2, 2)
        assertFalse(third.valid)
        cursor.reset(-1, 3)
        assertFalse(cursor.capture(DictationTarget.TERMINAL_DIRECT).valid)
    }

    @Test fun `moving away and back invalidates every earlier capture`() {
        cursor.reset(3, 3)
        val first = capture()
        val second = capture()
        cursor.selection(3, 3, 4, 4)
        val third = capture()
        cursor.selection(4, 4, 3, 3)
        assertFalse(first.valid)
        assertFalse(second.valid)
        assertFalse(third.valid)
        assertTrue(capture().valid)
    }

    @Test fun `a newly selected range or a changed direction revokes the original position`() {
        cursor.reset(5, 5)
        val first = capture()
        cursor.selection(5, 5, 2, 5)
        val second = capture()
        cursor.selection(2, 5, 5, 2)
        assertFalse(first.valid)
        assertFalse(second.valid)
    }

    @Test fun `an unchanged original selection can be replaced by an earlier queued result`() {
        cursor.reset(9, 3)
        val anchor = capture()
        cursor.selection(9, 3, 9, 3)
        val padded = " 🦉 "
        cursor.commit(padded.length) { true }
        cursor.selection(9, 3, 7, 7)
        assertTrue(anchor.valid)
        cursor.selection(7, 7, 8, 8)
        assertFalse(anchor.valid)
    }

    @Test fun `coalesced and separate callbacks acknowledge only outstanding dictation commits`() {
        for (coalesced in listOf(false, true)) {
            cursor.reset(1, 1)
            cursor.commit(3) { true }
            val anchor = capture()
            cursor.commit(4) { true }
            if (!coalesced) cursor.selection(1, 1, 4, 4)
            val old = if (coalesced) 1 else 4
            cursor.selection(old, old, 8, 8)
            assertTrue(anchor.valid)
            cursor.selection(8, 8, 4, 4)
            assertFalse(anchor.valid)
        }
    }

    @Test fun `wrong old position or a composing region cannot impersonate an expected offset`() {
        cursor.reset(1, 1)
        val first = capture()
        cursor.commit(4) { true }
        cursor.selection(2, 2, 5, 5)
        assertFalse(first.valid)
        val second = capture()
        cursor.commit(3) { true }
        cursor.selection(5, 5, 8, 8, 5, 8)
        assertFalse(second.valid)
    }

    @Test fun `manual typing or a glide immediately revokes the anchor without waiting for the host`() {
        cursor.reset(3, 3)
        val first = capture()
        cursor.edited()
        assertFalse(first.valid)
        val second = capture()
        cursor.reset(3, 3)
        assertFalse(second.valid)
    }

    @Test fun `moving the cursor during a remote spacing read cancels insertion in the same editor`() {
        cursor.reset(3, 3)
        val anchor = capture()
        val inserted = DictationInsertion.insert("ready", true,
            readBefore = { "a" },
            readAfter = { cursor.selection(3, 3, 2, 2); "" },
            canCommit = { anchor.valid },
            commit = { error("must retain the text instead") })
        assertFalse(inserted)
    }

    @Test fun `an unconfirmed commit cannot leave a guessed offset valid after refusal or exception`() {
        cursor.reset(2, 2)
        val first = capture()
        assertFalse(cursor.commit(3) { false })
        assertFalse(first.valid)
        cursor.selection(2, 2, 5, 5)
        val second = capture()
        assertThrows(IllegalStateException::class.java) { cursor.commit(1) { error("disconnected") } }
        assertFalse(second.valid)
    }
}
