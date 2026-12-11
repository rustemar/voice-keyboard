package com.tyraen.voicekeyboard.core.config

import org.junit.Assert.assertEquals
import org.junit.Test

class EndpointProfilesTest {
    @Test
    fun keylessRequiresAnExplicitSavedMode() {
        val oldJson = """{"activeId":"a","profiles":[{"id":"a","name":"Server","apiKey":"","endpoint":"http://localhost:8000/v1","model":"test"}]}"""
        val legacy = EndpointProfiles.decode(oldJson)
        assertEquals(SpeechAuthMode.API_KEY, legacy.active.authMode)
        val updated = legacy.withProfile(legacy.active.copy(authMode = SpeechAuthMode.NONE))
        assertEquals(updated, EndpointProfiles.decode(updated.encode()))
        assertEquals(SpeechAuthMode.API_KEY, SpeechAuthMode.fromStorage("unknown"))
    }

    @Test
    fun profileRegistryPreservesIndependentCredentialsForTheSameEndpoint() {
        val first = EndpointProfile(
            id = EndpointProfile.DEFAULT_ID,
            name = "",
            apiKey = "first-test-key",
            endpoint = "https://example.com/v1/audio/transcriptions",
            model = "first-model",
            audioUploadFormat = AudioUploadFormat.AUTO
        )
        val second = first.copy(
            id = "second",
            name = "Профиль 2",
            apiKey = "second-test-key",
            model = "second-model",
            audioUploadFormat = AudioUploadFormat.WAV
        )
        val original = EndpointProfiles(listOf(first, second), second.id)
        val restored = EndpointProfiles.decode(original.encode())

        assertEquals(original, restored)
        assertEquals(second, restored.active)
        val updated = restored.withProfile(second.copy(apiKey = "rotated-test-key"))
        assertEquals(first, updated.profiles.first())
        assertEquals("rotated-test-key", updated.active.apiKey)
    }
}
