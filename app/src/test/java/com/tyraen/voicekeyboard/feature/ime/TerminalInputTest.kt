package com.tyraen.voicekeyboard.feature.ime

import android.view.inputmethod.InputConnection
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class TerminalInputTest {
    @Test fun `review setting only changes ordinary dictation in known terminals`() {
        for (name in listOf("com.termux", EditorField.TERMIUS_PACKAGE, "org.connectbot",
            "com.sonelli.juicessh", "jackpal.androidterm")) {
            assertEquals(DictationTarget.TERMINAL_REVIEW, TerminalInput.target(name, false, true))
            assertEquals(DictationTarget.TERMINAL_DIRECT, TerminalInput.target(name, false, false))
            assertEquals(DictationTarget.TERMINAL_REVIEW, TerminalInput.target(name, true, false))
        }
        for (name in listOf(null, "example.editor", "com.termux.other")) {
            for (review in listOf(true, false)) {
                assertEquals(DictationTarget.TERMINAL_REVIEW, TerminalInput.target(name, true, review))
                assertEquals(DictationTarget.EDITOR, TerminalInput.target(name, false, review))
            }
        }
    }

    @Test fun `terminal commits once without cursor reads padding or key events and tolerates disconnects`() {
        val calls = mutableListOf<String>()
        val connection = Proxy.newProxyInstance(
            InputConnection::class.java.classLoader, arrayOf(InputConnection::class.java)
        ) { _, method, args ->
            assertEquals("commitText", method.name)
            assertEquals(1, args[1])
            calls += args[0].toString()
            if (calls.size == 1) throw IllegalStateException("Disconnected")
            true
        } as InputConnection
        val dispatcher = KeystrokeDispatcher { connection }
        assertFalse(dispatcher.insertTerminalText("first"))
        assertFalse(dispatcher.insertTerminalText("two\nlines"))
        assertTrue(dispatcher.insertTerminalText("one line"))
        assertEquals(listOf("first", "one line"), calls)
        assertFalse(KeystrokeDispatcher { null }.insertTerminalText("offline"))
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
