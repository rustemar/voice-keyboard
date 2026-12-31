package com.tyraen.voicekeyboard.feature.ime

import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.feature.ime.DictationModes.Action
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DictationModesTest {
    private val phone = DictationModes(
        local = true, model = "GigaAM v4", server = "Groq", loading = false, provider = "Groq", canSwitch = true
    )
    private val remote = phone.copy(local = false)

    @Test fun queuedModeChoiceCannotStartSendingTextElsewhere() {
        val shown = remote.copy(textRecipient = "Custom server", recipientDetail = "a.test", editingGrant = "one")
        assertEquals(Action.SWITCH, shown.action(true, shown, false))
        assertEquals(Action.IGNORE, shown.copy(editingGrant = "two").action(true, shown, false))
        assertEquals(Action.IGNORE, remote.action(true, shown, false))
        assertEquals(Action.IGNORE, shown.action(true, remote, false))
    }

    private fun label(id: Int) = when (id) {
        R.string.guide_device -> "On this phone"
        R.string.local_edit_target -> "Text → %1\$s"
        R.string.guide_remote -> "On a server"
        R.string.status_custom_server -> "Custom server"
        R.string.status_idle -> "Tap or hold the mic"
        R.string.local_idle -> "Offline · Tap or hold the mic"
        else -> error("Unexpected label")
    }

    @Test fun idleLabelFollowsTheModelAndPrimaryProvider() {
        assertEquals("On this phone · GigaAM v4", phone.idleLabel(::label))
        assertEquals("On this phone · Whisper Base", phone.copy(model = "Whisper Base").idleLabel(::label))
        val backup = remote.copy(server = "Groq → OpenAI")
        assertEquals("On a server · Groq", backup.idleLabel(::label))
        assertEquals("On a server · OpenAI", backup.copy(server = "OpenAI", provider = "OpenAI").idleLabel(::label))
    }

    @Test fun localTextDeliveryOnlyAppearsForAConfiguredPhoneWithConsent() {
        val configured = phone.copy(model = "TinyASR · RU", textRecipient = "OpenAI", editingGrant = "one")
        assertEquals("On this phone · TinyASR · RU → OpenAI", configured.idleLabel(::label))
        assertEquals("On this phone · TinyASR · RU", configured.copy(editingGrant = null).idleLabel(::label))
        assertNull(configured.copy(editingGrant = "").localRecipient)
        assertEquals(label(R.string.local_idle), configured.copy(model = null).idleLabel(::label))
        assertEquals("On a server · Groq", configured.copy(local = false).idleLabel(::label))
    }

    @Test fun narrowStatusKeepsTheTextDestinationAndNeverRevealsACustomHost() {
        val edit = phone.copy(model = "TinyASR · RU", textRecipient = "Custom server",
            recipientDetail = "private.example", editingGrant = "one")
        assertEquals("TinyASR · RU → Custom server", edit.idleLabel(::label) { it.length <= 30 })
        assertEquals("TinyASR → Custom server", edit.idleLabel(::label) { it.length <= 24 })
        assertEquals("→ Custom server", edit.idleLabel(::label) { it.length <= 16 })
        assertEquals("Text → Custom server", edit.idleLabel(::label) { false })
        assertEquals("TinyASR · RU", edit.copy(textRecipient = null).idleLabel(::label) { false })
        assertEquals("Groq", remote.idleLabel(::label) { false })
    }

    @Test fun rightToLeftLayoutPointsFromPhoneToRecipient() {
        val edit = phone.copy(textRecipient = "OpenAI", editingGrant = "granted")
        assertEquals("On this phone · GigaAM v4 ← OpenAI", edit.idleLabel(::label, rtl = true))
        assertEquals("\u200FGigaAM v4 ← OpenAI", edit.idleLabel(::label, rtl = true) { it.length <= 22 })
    }

    @Test fun privateHostsAndUnavailableProvidersStayOffTheIdlePanel() {
        val custom = remote.copy(server = "home.example → Groq", provider = null)
        assertEquals("Custom server", custom.idleLabel(::label))
        assertEquals(label(R.string.status_idle), remote.copy(loading = true).idleLabel(::label))
        assertEquals(label(R.string.status_idle), remote.copy(server = null).idleLabel(::label))
        assertEquals(label(R.string.local_idle), phone.copy(model = null).idleLabel(::label))
    }

    @Test fun serverOnlyDevicesStillIdentifyTheProvider() {
        val serverOnly = remote.copy(model = null, canSwitch = false)
        assertEquals("On a server · Groq", serverOnly.idleLabel(::label))
        assertEquals(Action.IGNORE, serverOnly.action(true, serverOnly, recording = false))
    }

    @Test fun shortLabelKeepsOnlyTheAvailableModelOrPrimaryProvider() {
        assertEquals("GigaAM v4", phone.idleName)
        assertEquals("Groq", remote.copy(server = "Groq → OpenAI").idleName)
        assertNull(phone.copy(model = null).idleName)
        assertNull(remote.copy(loading = true).idleName)
        assertNull(remote.copy(server = null).idleName)
        assertNull(remote.copy(server = "home.example", provider = null).idleName)
    }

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

    @Test fun aDelayedClickCannotEnableAnotherPackWithTheSameLabel() {
        val shown = remote.copy(model = "Telegram TinyASR · EN", route = Route("tinyasr", "en"))
        val changed = shown.copy(route = Route("tinyasr-en-fa", "en"))
        assertEquals(Action.IGNORE, changed.action(true, shown, recording = false))
        assertEquals(Action.SWITCH, shown.action(true, shown, recording = false))
    }

    @Test fun aDelayedClickCannotEnableAnotherProviderOrModel() {
        assertEquals(Action.IGNORE, phone.copy(server = "other.test").action(false, phone, recording = false))
        assertEquals(Action.IGNORE, phone.action(false, phone.copy(server = null), recording = false))
        assertEquals(Action.IGNORE, remote.copy(model = "Whisper").action(true, remote, recording = false))
        assertEquals(Action.IGNORE, remote.action(true, phone, recording = false))
    }
}
