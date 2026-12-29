package com.tyraen.voicekeyboard.core.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DictationModeTest {
    @Test fun everySpeechPresetUsesItsOwnName() {
        for (preset in ProviderPresets.speechToText) {
            assertEquals(preset.name, DictationMode.providerName(preset.endpoint))
            assertEquals(preset.name, DictationMode.serverLabel(preset.endpoint))
        }
    }

    @Test fun idleProviderRequiresAnExactPresetOrigin() {
        assertEquals("Groq", DictationMode.providerName("https://api.groq.com/other?key=secret"))
        assertNull(DictationMode.providerName("https://name:key@nas.example:9090/v1?token=secret"))
        assertNull(DictationMode.providerName("https://api.groq.com.example"))
        assertNull(DictationMode.providerName("https://api.groq.com:9443"))
        assertNull(DictationMode.providerName("http://api.groq.com"))
        assertNull(DictationMode.providerName("invalid#secret"))
    }

    @Test fun bothRecipientsAreShownWithoutCredentialsOrPaths() {
        val primary = "https://api.groq.com/openai/v1/audio/transcriptions"
        val backup = "http://name:pass@nas.example:9090/v1?token=secret"
        assertEquals("Groq → http://nas.example:9090",
            DictationMode.routeLabel(primary, backup) { first, second -> "$first → $second" })
        assertEquals("Groq", DictationMode.routeLabel(primary, null) { _, _ -> error("Unexpected backup") })
    }

    @Test fun labelMatchesTheActualOriginOnly() {
        assertEquals("Groq", DictationMode.serverLabel("https://api.groq.com/openai/v1/audio/transcriptions"))
        assertEquals("api.groq.com.example", DictationMode.serverLabel("https://api.groq.com.example/x"))
        assertEquals("api.groq.com:9443", DictationMode.serverLabel("https://api.groq.com:9443/x"))
        assertEquals("http://api.groq.com", DictationMode.serverLabel("http://api.groq.com/x"))
    }

    @Test fun labelNeverContainsSecrets() {
        assertEquals("speech.example", DictationMode.serverLabel("https://name:key@speech.example/token?key=123#secret"))
        assertEquals("http://[::1]:8000", DictationMode.serverLabel("http://[::1]:8000/upload"))
        assertEquals("", DictationMode.serverLabel("invalid#secret"))
    }
}
