package com.tyraen.voicekeyboard.feature.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualSendPolicyTest {
    @Test fun allowsSendingOnlyAfterRecordingAndPendingWorkAreFinished() {
        assertFalse(ManualSendPolicy.isBusy(capturing = false, pendingCount = 0))
        assertTrue(ManualSendPolicy.isBusy(capturing = true, pendingCount = 0))
        assertTrue(ManualSendPolicy.isBusy(capturing = false, pendingCount = 1))
        assertTrue(ManualSendPolicy.isBusy(capturing = true, pendingCount = 2))
    }

    @Test fun blocksDeclaredSendIncludingAnAppSpecificAction() {
        val send = EditorInfo.IME_ACTION_SEND
        assertTrue(ManualSendPolicy.sends(EditorField.enter(send, 0, null), send))
        assertTrue(ManualSendPolicy.sends(EditorField.enter(send, 73, "Send"), send))
    }

    @Test fun preservesLineBreaksAndOtherEditorActions() {
        val newline = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_ENTER_ACTION
        val search = EditorInfo.IME_ACTION_SEARCH
        assertFalse(ManualSendPolicy.sends(EditorField.enter(newline, 0, null), newline))
        assertFalse(ManualSendPolicy.sends(EditorField.enter(search, 0, null), search))
        assertFalse(ManualSendPolicy.sends(EditorField.enter(search, 73, "Find"), search))
    }

    @Test fun busySendCanBecomeANewlineOnlyInAMultilineField() {
        val send = EditorInfo.IME_ACTION_SEND
        val singleLine = InputType.TYPE_CLASS_TEXT
        val multiLine = singleLine or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        for (enter in listOf(EditorField.enter(send, 0, null), EditorField.enter(send, 73, "Send"))) {
            assertNull(ManualSendPolicy.enterDuringDictation(enter, send, singleLine))
            assertEquals(EditorField.Enter.NewLine, ManualSendPolicy.enterDuringDictation(enter, send, multiLine))
        }
        val search = EditorInfo.IME_ACTION_SEARCH
        val enter = EditorField.enter(search, 0, null)
        assertEquals(enter, ManualSendPolicy.enterDuringDictation(enter, search, multiLine))
    }
}
