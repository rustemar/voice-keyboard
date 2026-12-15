package com.tyraen.voicekeyboard.feature.ime

import org.junit.Assert.*
import org.junit.Test

class TerminalInputTest {
    @Test fun `known terminals always require review and command mode covers unknown clients`() {
        for (name in listOf("com.termux", EditorField.TERMIUS_PACKAGE, "org.connectbot",
            "com.sonelli.juicessh", "jackpal.androidterm")) {
            assertTrue(TerminalInput.requiresReview(name, terminalMode = false))
        }
        assertTrue(TerminalInput.requiresReview(null, terminalMode = true))
        assertTrue(TerminalInput.requiresReview("example.editor", terminalMode = true))
        assertFalse(TerminalInput.requiresReview("example.editor", terminalMode = false))
    }

    @Test fun `terminal insertion rejects line breaks controls bidi overrides and unpaired surrogates`() {
        for (character in listOf('\n', '\r', '\u0000', '\t', '\u001b', '\u007f', '\u0085',
            '\u2028', '\u2029', '\u202e', '\u2066', '\ud800', '\udfff')) {
            assertFalse(TerminalInput.canInsert("a${character}b"))
            assertFalse(TerminalInput.canInsert("a$character"))
        }
        assertFalse(TerminalInput.canInsert("first\r\nsecond"))
        assertTrue(TerminalInput.canInsert("folder/файл 😀"))
    }
}
