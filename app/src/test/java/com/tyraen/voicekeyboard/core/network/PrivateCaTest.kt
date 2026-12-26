package com.tyraen.voicekeyboard.core.network

import com.tyraen.voicekeyboard.core.config.AudioUploadFormat
import com.tyraen.voicekeyboard.core.config.EndpointProfile
import com.tyraen.voicekeyboard.core.config.EndpointProfiles
import com.tyraen.voicekeyboard.core.config.ProviderPresets
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PrivateCaTest {
    private val selected = PrivateCa("https://speech.test:443", "abcdef01".repeat(8))

    @Test fun `canonical host and effective HTTPS port identify the server without its URL secrets`() {
        assertTrue(selected.matches("HTTPS://Speech.TEST/v1?token=secret#fragment"))
        assertTrue(selected.matches("speech.test:443/other"))
        assertFalse(selected.matches("https://speech.test:7443/v1"))
        assertFalse(selected.matches("https://speech.test.other/v1"))
        assertFalse(selected.matches("http://speech.test:443/v1"))
        assertEquals("https://[::1]:8080", PrivateCa.originOf("https://[0:0:0:0:0:0:0:1]:8080/v1"))
        assertEquals("https://xn--bcher-kva.test:443", PrivateCa.originOf("https://bücher.test/v1"))
    }

    @Test fun `built-in providers credentials non-HTTPS and invalid URLs cannot enable private trust`() {
        for (preset in ProviderPresets.speechToText + ProviderPresets.postProcessing) {
            assertNull(preset.name, PrivateCa.originOf(preset.endpoint))
        }
        for (url in listOf("", "http://localhost", "https://", "https:///", "http:", "HTTPS:/", "ftp://server.test", "https://bad host",
            "https://API.OPENAI.COM.:8443/v1", "eu.openrouter.ai", "https://user:pass@speech.test",
            "https://token@speech.test", "https://speech.test@api.groq.com")) {
            assertNull(url, PrivateCa.originOf(url))
        }
    }

    @Test fun `local profiles at the same address have independent trust across restarts`() {
        val profile = EndpointProfile("home", "Home", "", "https://speech.test/v1",
            "whisper", AudioUploadFormat.AUTO, privateCa = selected)
        val system = profile.copy(id = "work", privateCa = null)
        val profiles = EndpointProfiles(listOf(profile, system), system.id)
        val json = profiles.encode()
        val restored = EndpointProfiles.decode(json)
        assertEquals(profiles, restored)
        assertNull(restored.active.privateCa)
        assertFalse(JSONObject(json).getJSONArray("profiles").getJSONObject(1).has("privateCa"))
    }

    @Test fun `corrupt local selections cannot authorize requests or silently switch trust`() {
        for (invalid in listOf(JSONObject.NULL, "bad", JSONObject(), selected.copy(sha256 = "0").toJson(),
            selected.copy(sha256 = "z".repeat(64)).toJson(), selected.copy(origin = "https://api.groq.com:443").toJson())) {
            val choice = PrivateCa.readFrom(JSONObject().put("privateCa", invalid))
            assertNotNull(choice)
            assertFalse(choice!!.matches("https://speech.test"))
        }
        assertNull(PrivateCa.readFrom(JSONObject()))
    }
}
