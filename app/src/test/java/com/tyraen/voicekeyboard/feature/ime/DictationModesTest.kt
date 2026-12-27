package com.tyraen.voicekeyboard.feature.ime

import com.tyraen.voicekeyboard.feature.ime.DictationModes.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class DictationModesTest {
    private val phone = DictationModes(local = true, model = "GigaAM v4", server = "Groq", loading = false)
    private val remote = phone.copy(local = false)

    @Test fun popupMarksOnlyAnAvailableActiveDestination() {
        assertEquals(0, phone.selectedIndex)
        assertEquals(1, remote.selectedIndex)
        assertEquals(-1, phone.copy(model = null).selectedIndex)
        assertEquals(-1, remote.copy(server = null).selectedIndex)
        assertEquals(-1, remote.copy(loading = true).selectedIndex)
    }

    @Test fun onlyTheOtherReadyDestinationSwitchesTheMode() {
        assertEquals(Action.SWITCH, phone.action(false, phone, recording = false))
        assertEquals(Action.SWITCH, remote.action(true, remote, recording = false))
        assertEquals(Action.IGNORE, phone.action(true, phone, recording = false))
        assertEquals(Action.IGNORE, remote.action(false, remote, recording = false))
    }

    @Test fun missingDestinationsOfferSetupEvenWhenAlreadySelected() {
        for (current in listOf(phone, remote)) {
            val noModel = current.copy(model = null)
            val noServer = current.copy(server = null)
            assertEquals(Action.SETUP, noModel.action(true, noModel, recording = false))
            assertEquals(Action.SETUP, noServer.action(false, noServer, recording = false))
        }
    }

    @Test fun pendingStartOrRecordingCannotSwitchOrLaunchSetup() {
        for (current in listOf(phone, remote, phone.copy(server = null), remote.copy(model = null))) {
            val loading = current.copy(loading = true)
            assertEquals(Action.IGNORE, current.action(!current.local, current, recording = true))
            assertEquals(Action.IGNORE, loading.action(!current.local, current, recording = false))
            assertEquals(Action.IGNORE, current.action(!current.local, loading, recording = false))
        }
    }

    @Test fun aDelayedClickCannotEnableAnotherProviderOrModel() {
        assertEquals(Action.IGNORE, phone.copy(server = "other.test").action(false, phone, recording = false))
        assertEquals(Action.IGNORE, phone.action(false, phone.copy(server = null), recording = false))
        assertEquals(Action.IGNORE, remote.copy(model = "Whisper").action(true, remote, recording = false))
        assertEquals(Action.IGNORE, remote.action(true, phone, recording = false))
    }
}
