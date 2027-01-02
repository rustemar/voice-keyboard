package com.tyraen.voicekeyboard.feature.ime

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardHistoryStoreTest {
    @Test fun `source matching survives edits and deletes without hiding a fresh copy`() {
        val previous = ClipboardHistorySource(byteArrayOf(1, 2), 42L)
        assertTrue(ClipboardHistorySource(byteArrayOf(1, 2), 42L).matches(previous))
        assertFalse(ClipboardHistorySource(byteArrayOf(1, 2), 43L).matches(previous))
        assertFalse(ClipboardHistorySource(byteArrayOf(2, 1), 42L).matches(previous))
    }

    @Test fun `legacy source matching uses content until a new observation replaces it`() {
        val previous = ClipboardHistorySource(byteArrayOf(1), null)
        assertTrue(ClipboardHistorySource(byteArrayOf(1), null).matches(previous))
        assertFalse(ClipboardHistorySource(byteArrayOf(2), null).matches(previous))
        assertFalse(ClipboardHistorySource(byteArrayOf(1), null).matches(null))
    }

    @Test fun `storage permits whitespace and rejects oversized text without truncation`() {
        val largest = "x".repeat(ClipboardHistoryStore.MAX_CHARS)
        assertTrue(ClipboardHistoryStore.canStore("\n\t "))
        assertTrue(ClipboardHistoryStore.canStore(largest))
        assertFalse(ClipboardHistoryStore.canStore(largest + "x"))
        assertFalse(ClipboardHistoryStore.canStore(""))
    }
}
