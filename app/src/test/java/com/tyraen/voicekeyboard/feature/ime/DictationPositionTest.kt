package com.tyraen.voicekeyboard.feature.ime

import org.junit.Assert.*
import org.junit.Test

class DictationPositionTest {
    private val cursor = DictationPosition()
    private fun capture() = cursor.capture(DictationTarget.EDITOR)

    @Test fun `unchanged unknown offsets allow ordinary entry but never automatic send`() {
        for (target in listOf(DictationTarget.EDITOR, DictationTarget.TERMINAL_DIRECT)) {
            cursor.reset()
            val token = cursor.capture(target, requireSelection = target == DictationTarget.TERMINAL_DIRECT)
            repeat(3) { cursor.selection(-1, -1, -1, -1) }
            assertTrue(token.valid)
            assertFalse(cursor.canAutoSend)
            cursor.selection(-1, -1, -1, -1, candidatesStart = 0, candidatesEnd = 1)
            assertFalse(token.valid)
        }
    }

    @Test fun `automatic send requires a live ordinary editor and known coordinates`() {
        cursor.reset(4, 4)
        assertFalse(cursor.canAutoSend)
        cursor.capture(DictationTarget.TERMINAL_DIRECT)
        assertFalse(cursor.canAutoSend)
        val token = cursor.capture(DictationTarget.EDITOR, requireSelection = false)
        assertTrue(cursor.canAutoSend)
        cursor.selection(4, 4, -1, -1)
        cursor.selection(-1, -1, -1, -1)
        assertFalse(cursor.canAutoSend)
        cursor.selection(-1, -1, 4, 4)
        assertFalse(token.valid)
        assertFalse(cursor.canAutoSend)
    }

    @Test fun `large multilingual chunks acknowledge the full padded UTF16 length in one update`() {
        cursor.reset(10, 5)
        val ordinary = cursor.capture(DictationTarget.EDITOR, requireSelection = false)
        val preview = capture()
        val chunk = "كتابٌ، فارسی می‌روم، नमस्ते 🦉 你好，世界。 🇰🇿 café é Ελληνικά Привет! ".repeat(512)
        repeat(3) { cursor.commit(chunk.length) { true } }
        val expected = 5 + 3 * chunk.length
        cursor.selection(10, 5, expected, expected)
        assertTrue(ordinary.valid)
        assertTrue(preview.valid)
        assertTrue(cursor.canAutoSend)
        cursor.edited()
        assertFalse(cursor.canAutoSend)
    }

    @Test fun `ordinary dictation can use an editor without offsets until a manual edit or callback`() {
        fun ordinary() = cursor.capture(DictationTarget.EDITOR, requireSelection = false)
        val first = ordinary()
        assertTrue(first.valid)
        assertFalse(capture().valid) // A preview cannot borrow a less restrictive anchor.
        cursor.edited()
        assertFalse(first.valid)
        val second = ordinary()
        cursor.selection(-1, -1, 0, 3)
        assertFalse(second.valid)
        val third = ordinary()
        assertTrue(third.valid)
        cursor.selection(0, 3, 0, -1)
        assertFalse(third.valid)
        assertFalse(ordinary().valid)
    }

    @Test fun `a late acknowledgement cannot revive the anchor after a manual edit`() {
        cursor.reset(3, 3)
        val before = cursor.capture(DictationTarget.EDITOR, requireSelection = false)
        cursor.commit(3) { true }
        cursor.edited()
        val later = capture()
        cursor.selection(3, 3, 6, 6)
        assertFalse(before.valid)
        assertFalse(later.valid)
        assertTrue(capture().valid)
    }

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
