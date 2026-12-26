package com.tyraen.voicekeyboard.core.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class UserPreferencesTest {

    private fun prefs(languages: String, active: String) = UserPreferences(
        apiKey = "k",
        endpoint = "e",
        model = "m",
        languages = languages,
        activeLanguage = active,
        autoRecord = false,
        addTrailingSpace = true,
        prompt = ""
    )

    @Test fun `automatic uses WAV on Gemini without changing the saved format or other servers`() {
        val google = prefs("ru", "ru").copy(endpoint = ProviderPresets.GEMINI_ENDPOINT)
        assertEquals(AudioUploadFormat.WAV, google.effectiveAudioUploadFormat)
        assertEquals(AudioUploadFormat.AUTO, google.audioUploadFormat)
        val proxy = google.copy(endpoint = "https://proxy.example/v1/chat/completions")
        assertEquals(AudioUploadFormat.AUTO, proxy.effectiveAudioUploadFormat)
        assertEquals(AudioUploadFormat.WAV, proxy.copy(audioUploadFormat = AudioUploadFormat.WAV).effectiveAudioUploadFormat)
    }

    @Test fun `keyboard preserves WAV for either recipient without changing other speech entry points`() {
        val primary = prefs("ru", "ru").copy(endpoint = "https://home.test/stt")
        val remote = EndpointProfile(
            "backup", "Remote", "key", "https://remote.test/stt", "cloud", AudioUploadFormat.AUTO
        )
        val pair = primary.copy(backupProfile = remote)
        assertEquals(AudioUploadFormat.AUTO, primary.keyboardAudioUploadFormat)
        assertEquals(AudioUploadFormat.AUTO, pair.keyboardAudioUploadFormat)
        assertEquals(AudioUploadFormat.WAV, pair.copy(audioUploadFormat = AudioUploadFormat.WAV).keyboardAudioUploadFormat)
        assertEquals(AudioUploadFormat.WAV, pair.copy(endpoint = ProviderPresets.GEMINI_ENDPOINT).keyboardAudioUploadFormat)
        for (backup in listOf(
            remote.copy(endpoint = ProviderPresets.GEMINI_ENDPOINT),
            remote.copy(audioUploadFormat = AudioUploadFormat.WAV)
        )) {
            val settings = primary.copy(backupProfile = backup)
            assertEquals(AudioUploadFormat.WAV, settings.keyboardAudioUploadFormat)
            assertEquals(AudioUploadFormat.AUTO, settings.effectiveAudioUploadFormat)
            assertEquals(AudioUploadFormat.AUTO, settings.audioUploadFormat)
        }
    }

    @Test fun `the active language is used when it is still in the list`() {
        assertEquals("en", prefs("ru, en", "en").effectiveLanguage)
    }

    @Test fun `falls back to the first language when the active one was removed`() {
        assertEquals("ru", prefs("ru, de", "en").effectiveLanguage)
    }

    @Test fun `falls back to the first language when nothing was ever picked`() {
        assertEquals("ru", prefs("ru, en", "").effectiveLanguage)
    }

    @Test fun `an empty language list means auto-detect`() {
        assertEquals("", prefs("", "en").effectiveLanguage)
    }

    @Test fun `a legacy single-code setting keeps working`() {
        val p = prefs("ru", "")
        assertEquals(listOf("ru"), p.languageCodes)
        assertEquals("ru", p.effectiveLanguage)
    }

    @Test fun `automatic sending remains opt-in when silence auto-stop is enabled`() {
        val p = prefs("en", "en").copy(silenceAutoStopEnabled = true)
        assertFalse(p.autoSendAfterSilenceEnabled)
    }

    @Test fun `new missing and unknown upload settings use automatic format`() {
        assertEquals(AudioUploadFormat.AUTO, prefs("en", "en").audioUploadFormat)
        assertEquals(AudioUploadFormat.AUTO, AudioUploadFormat.fromStorage(null))
        assertEquals(AudioUploadFormat.AUTO, AudioUploadFormat.fromStorage("unsupported"))
    }

    @Test fun `saved upload format identifiers are stable`() {
        assertEquals("auto", AudioUploadFormat.AUTO.storageValue)
        assertEquals("wav", AudioUploadFormat.WAV.storageValue)
        AudioUploadFormat.entries.forEach { assertEquals(it, AudioUploadFormat.fromStorage(it.storageValue)) }
    }
}
