package com.tyraen.voicekeyboard.feature.ime

import android.app.Activity
import com.tyraen.voicekeyboard.core.config.AudioUploadFormat
import com.tyraen.voicekeyboard.core.config.EndpointProfile
import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences
import com.tyraen.voicekeyboard.core.config.SpeechAuthMode
import com.tyraen.voicekeyboard.core.config.UserPreferences
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureDestinationTest {
    private class Device : OnDeviceSpeech {
        override var localEnabled = true
        var route: OnDeviceSpeech.Route? = OnDeviceSpeech.Route("tinyasr", "ru")
        override val localModelTitle get() = route?.model
        override val settingsActivity: Class<out Activity> get() = error("No UI expected")
        override fun selectedRoute(): OnDeviceSpeech.Route? {
            check(localEnabled)
            return route
        }
        override suspend fun transcribe(audioFile: File, config: TranscriptionConfig): Result<String> =
            error("Capture selection must not transcribe")
        override suspend fun validateCredentials(config: TranscriptionConfig, cacheDir: File): Result<String> =
            error("Capture selection must not validate")
    }

    private val device = Device()
    private val server = UserPreferences(
        apiKey = "primary-key", endpoint = "https://primary.test/v1/audio/transcriptions",
        model = "server-model", languages = "en", activeLanguage = "en", autoRecord = false,
        addTrailingSpace = true, prompt = "phrase", endpointProfileId = "primary",
        backupProfile = EndpointProfile(
            "backup", "Backup", "backup-key", "https://backup.test/v1/audio/transcriptions",
            "other-model", AudioUploadFormat.WAV
        )
    )
    private val postProcessing = PostProcessingPreferences(enabled = true, apiKey = "pp-key")

    @Test fun localEditingRequiresAVisibleGrantWhenTheMicrophoneOpens() {
        val prefs = postProcessing.copy(enabled = false, localConsent = "grant")
        assertNull(CaptureDestination.pin(device, null, displayedEditing = prefs)!!.localEditing)
        assertNull(CaptureDestination.pin(device, server, displayedEditing = postProcessing)!!.localEditing)
        val plain = CaptureDestination.pin(device, server)!!
        assertNull(plain.postProcessing(prefs))
        assertNull(plain.localEditing)
        val authorized = CaptureDestination.pin(device, server, displayedEditing = prefs)!!
        assertSame(prefs, authorized.localEditing)
        assertNull(authorized.postProcessing(postProcessing))
        device.localEnabled = false
        assertNull(CaptureDestination.pin(device, server, displayedEditing = prefs)!!.localEditing)
    }

    @Test fun serverSwitchRevalidatesBothDestinationsEvenWhenTheLabelsMatch() {
        val backup = checkNotNull(server.backupProfile)
        for (changed in listOf(
            server.copy(endpointProfileId = "other"),
            server.copy(endpoint = server.endpoint + "/different-path"),
            server.copy(apiKey = "different-key"),
            server.copy(model = "other-model"),
            server.copy(authMode = SpeechAuthMode.NONE),
            server.copy(backupProfile = null),
            server.copy(backupProfile = backup.copy(id = "changed-backup")),
            server.copy(backupProfile = backup.copy(endpoint = backup.endpoint + "/different-path"))
        )) {
            assertFalse(CaptureDestination.sameServer(server, changed))
        }
        assertTrue(CaptureDestination.sameServer(server, server.copy(autoRecord = true)))
    }

    @Test fun absentModuleDoesNotEnableServerInCombinedKeyboard() {
        assertNull(CaptureDestination.pin(null, server, combined = true))
    }

    @Test fun combinedKeyboardOnServerOnlyDevicesWaitsForSettingsThenPinsBothRecipients() {
        assertNull(CaptureDestination.pin(null, null, combined = true, expectsLocalEngine = false))
        val pinned = checkNotNull(CaptureDestination.pin(null, server, combined = true, expectsLocalEngine = false))
        assertNull(pinned.local)
        assertEquals(server, pinned.preferencesAtStop(server.copy(endpointProfileId = "other", backupProfile = null)))
    }

    @Test fun missingModelDoesNotAllowAConfiguredPrimaryOrBackup() {
        device.route = null
        assertNull(CaptureDestination.pin(device, server))
        assertNull(CaptureDestination.pin(device, null))
    }

    @Test fun localCaptureStaysLocalEvenIfTheUserRemovesTheModelAndEnablesServerProcessing() {
        val pinned = checkNotNull(CaptureDestination.pin(device, server))
        device.route = null
        device.localEnabled = false
        val stopped = pinned.preferencesAtStop(server.copy(model = "new-model"))
        assertEquals(OnDeviceSpeech.Route("tinyasr", "ru"), pinned.local)
        assertEquals(OnDeviceSpeech.ENDPOINT, stopped.endpoint)
        assertEquals("tinyasr", stopped.model)
        assertEquals("", stopped.apiKey)
        assertEquals("", stopped.prompt)
        assertNull(stopped.backupProfile)
        assertNull(stopped.privateCa)
        assertNull(pinned.postProcessing(postProcessing))
        assertEquals(AudioUploadFormat.WAV, stopped.keyboardAudioUploadFormat)
    }

    @Test fun localChoiceIsPinnedEvenWhileServerSettingsAreLoading() {
        val pinned = checkNotNull(CaptureDestination.pin(device, null))
        device.route = OnDeviceSpeech.Route("other", "auto")
        assertEquals(OnDeviceSpeech.Route("tinyasr", "ru"), pinned.local)
        assertEquals(AudioUploadFormat.WAV, pinned.preferencesAtStop(server.copy(backupProfile = null)).keyboardAudioUploadFormat)
    }

    @Test fun providerUsesOriginalConnectionAndBackupFormatAfterChangingMode() {
        device.localEnabled = false
        assertNull(CaptureDestination.pin(device, null))
        val pinned = checkNotNull(CaptureDestination.pin(device, server))
        device.localEnabled = true
        val stopped = pinned.preferencesAtStop(server.copy(endpointProfileId = "new", backupProfile = null))
        assertNull(pinned.local)
        assertEquals(server, stopped)
        assertEquals(AudioUploadFormat.WAV, stopped.keyboardAudioUploadFormat)
        assertSame(postProcessing, pinned.postProcessing(postProcessing))
    }

    @Test fun serverWithoutAKeyKeepsItsOwnAuthorizationAndFormat() {
        device.localEnabled = false
        val own = server.copy(apiKey = "", authMode = SpeechAuthMode.NONE, backupProfile = null)
        val stopped = checkNotNull(CaptureDestination.pin(device, own)).preferencesAtStop(server)
        assertTrue(stopped.speechAuthConfigured)
        assertEquals(own, stopped)
        assertEquals(AudioUploadFormat.AUTO, stopped.keyboardAudioUploadFormat)
    }

    @Test fun oldServerOnlyClientStillAcceptsEarlyTapWithoutRetrospectiveBackupConsent() {
        val pinned = checkNotNull(CaptureDestination.pin(null, null))
        assertNull(pinned.local)
        assertEquals(server.copy(backupProfile = null), pinned.preferencesAtStop(server))
    }
}
