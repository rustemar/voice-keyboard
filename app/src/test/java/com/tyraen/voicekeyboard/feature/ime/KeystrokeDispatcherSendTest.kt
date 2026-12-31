package com.tyraen.voicekeyboard.feature.ime

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeystrokeDispatcherSendTest {

    @Test fun `a disconnected editor rejects one insertion without disabling the next host`() {
        for (stage in listOf("getTextBeforeCursor", "getTextAfterCursor", "commitText")) {
            val first = mutableListOf<String>()
            var editor = host { method ->
                first += method
                if (method == stage) error("Disconnected")
                ""
            }
            val dispatcher = KeystrokeDispatcher { editor }
            assertFalse(dispatcher.insertDictation("keep me", false))
            assertEquals(stage, first.last())
            val next = mutableListOf<String>()
            editor = host { method ->
                next += method
                if (method == "commitText") true else ""
            }
            assertTrue(dispatcher.insertDictation("new", false))
            assertEquals(listOf("getTextBeforeCursor", "getTextAfterCursor", "commitText"), next)
        }
    }

    @Test fun `a refused punctuation read closes the batch without deleting any text`() {
        val calls = mutableListOf<String>()
        val connection = host { method ->
            calls += method
            if (method == "getTextBeforeCursor") error("Disconnected")
            true
        }
        KeystrokeDispatcher { connection }.insertPunctuation("?")
        assertEquals(listOf("beginBatchEdit", "getTextBeforeCursor", "endBatchEdit"), calls)
    }

    @Test fun `replacing an editor during punctuation context reads does not delete a space in either field`() {
        val calls = mutableListOf<String>()
        val replacement = host { throw AssertionError("Unexpected call in replacement editor") }
        lateinit var active: InputConnection
        active = host { method ->
            calls += method
            if (method == "getTextBeforeCursor") {
                active = replacement
                " "
            } else true
        }
        KeystrokeDispatcher { active }.insertPunctuation(".")
        assertEquals(listOf("beginBatchEdit", "getTextBeforeCursor", "endBatchEdit"), calls)
    }

    @Test fun `an editor exception on manual send never triggers a second dispatch`() {
        val calls = mutableListOf<String>()
        val connection = host { method -> calls += method; error("Disconnected") }
        val dispatcher = KeystrokeDispatcher { connection }
        assertFalse(dispatcher.pressSend(EditorField.Enter.Action(42, "Post")))
        assertEquals(listOf("performEditorAction"), calls)
    }

    private fun host(invoke: (String) -> Any?) = Proxy.newProxyInstance(
        InputConnection::class.java.classLoader,
        arrayOf(InputConnection::class.java)
    ) { _, method, _ -> invoke(method.name) } as InputConnection

    @Test fun `an accepted Send action is dispatched once to the captured connection`() {
        val calls = mutableListOf<Pair<String, List<Any?>>>()
        val connection = connection(calls, actionAccepted = true)
        var connectionReads = 0
        val dispatcher = KeystrokeDispatcher {
            connectionReads++
            connection
        }

        assertTrue(dispatcher.pressSend(EditorField.Enter.Action(EditorInfo.IME_ACTION_SEND, null)))

        assertEquals(1, connectionReads)
        assertEquals(listOf("performEditorAction" to listOf(EditorInfo.IME_ACTION_SEND)), calls)
    }

    @Test fun `a rejected custom Send action is not retried or followed by key events`() {
        val calls = mutableListOf<Pair<String, List<Any?>>>()
        val dispatcher = KeystrokeDispatcher { connection(calls, actionAccepted = false) }

        assertFalse(dispatcher.pressSend(EditorField.Enter.Action(42, "Post")))

        assertEquals(listOf("performEditorAction" to listOf(42)), calls)
    }

    @Test fun `Send cannot dispatch without an input connection`() {
        val dispatcher = KeystrokeDispatcher { null }

        assertFalse(dispatcher.pressSend(EditorField.Enter.Action(EditorInfo.IME_ACTION_SEND, null)))
        assertFalse(dispatcher.pressSend(null))
    }

    private fun connection(
        calls: MutableList<Pair<String, List<Any?>>>,
        actionAccepted: Boolean
    ): InputConnection = Proxy.newProxyInstance(
        InputConnection::class.java.classLoader,
        arrayOf(InputConnection::class.java)
    ) { _, method, arguments ->
        calls += method.name to arguments.orEmpty().toList()
        check(method.name == "performEditorAction") { "Unexpected editor call: ${method.name}" }
        actionAccepted
    } as InputConnection
}
