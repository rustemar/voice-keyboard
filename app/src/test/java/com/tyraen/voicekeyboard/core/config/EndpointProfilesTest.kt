package com.tyraen.voicekeyboard.core.config

import com.tyraen.voicekeyboard.core.network.PrivateCa
import com.tyraen.voicekeyboard.feature.setup.displayOrigin
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class EndpointProfilesTest {
    private val home = EndpointProfile(
        "home", "Server", "", "https://home.test/stt", "local", AudioUploadFormat.AUTO, SpeechAuthMode.NONE
    )
    private val remote = EndpointProfile(
        "remote", "Remote", "key", "https://remote.test/transcribe", "cloud", AudioUploadFormat.WAV
    )
    private val initial = EndpointProfiles(listOf(home, remote), home.id)

    @Test fun `damaged registry is a read error and never exposes parser input`() {
        val encoded = initial.encode()
        val invalidKey = JSONObject(encoded).apply {
            getJSONArray("profiles").getJSONObject(1).put("apiKey", JSONObject.NULL)
        }
        for (invalid in listOf(
            """{"apiKey":"private-example","profiles":[""",
            encoded + "trailing",
            invalidKey.toString(),
            """{"activeId":"missing","profiles":[]}""",
            initial.copy(activeId = "missing").encode(),
            initial.copy(profiles = listOf(home, remote, remote)).encode(),
            initial.copy(profiles = listOf(home, remote.copy(id = " "))).encode()
        )) {
            val error = assertThrows(IOException::class.java) { EndpointProfiles.decode(invalid) }
            assertFalse(error.message.orEmpty().contains("private-example"))
            assertNull(error.cause)
        }
    }

    @Test fun `backup consent survives reload and applies only to the selected primary`() {
        assertNull(initial.backupFor(home.id))
        val saved = EndpointProfiles.decode(initial.withBackup(home, remote).encode())
        assertEquals(remote, saved.backupFor(home.id))
        val switched = saved.copy(activeId = remote.id)
        assertNull(switched.backupFor(switched.activeId))
        assertEquals(remote, switched.backupFor(home.id))
        assertEquals(initial, saved.withBackup(saved.active, null))
        val reverse = initial.copy(activeId = remote.id).withBackup(remote, home)
        assertEquals(home, reverse.backupFor(remote.id))
    }

    @Test fun `backup selection rejects stale confirmations and self references`() {
        assertThrows(IllegalArgumentException::class.java) { initial.withBackup(home, home) }
        val changedPrimary = initial.withProfile(home.copy(endpoint = "https://home.test/changed"))
        val changedBackup = initial.withProfile(remote.copy(endpoint = "https://new.test/transcribe"))
        for (registry in listOf(changedPrimary, changedBackup, initial.withoutProfile(remote.id))) {
            assertThrows(IllegalArgumentException::class.java) { registry.withBackup(home, remote) }
        }
        // A normal settings edit cannot turn on a backup, even with an older form in memory.
        assertNull(initial.withProfile(home.copy(backupProfileId = remote.id)).backupFor(home.id))
    }

    @Test fun `a pending recheck blocks approval but never revocation of a backup`() {
        for (pending in listOf(home.id, remote.id)) {
            assertThrows(IllegalArgumentException::class.java) {
                initial.withBackup(home, remote) { it == pending }
            }
        }
        val approved = initial.withBackup(home, remote)
        assertEquals(initial, approved.withBackup(approved.active, null) { true })
    }

    @Test fun `invalid or ambiguous recipients fail closed`() {
        val selected = home.copy(backupProfileId = remote.id)
        for (targets in listOf(
            emptyList(), listOf(remote, remote), listOf(remote.copy(apiKey = "")),
            listOf(remote.copy(endpoint = "https://")),
            listOf(remote.copy(endpoint = "https://api.groq.com/v1", authMode = SpeechAuthMode.NONE)),
            listOf(remote.copy(privateCa = PrivateCa("https://elsewhere.test:443", "a".repeat(64))))
        )) {
            assertNull(EndpointProfiles(listOf(selected) + targets, home.id).backupFor(home.id))
        }
        assertNull(EndpointProfiles(listOf(home.copy(backupProfileId = home.id)), home.id).backupFor(home.id))
    }

    @Test fun `changing either destination or trust clears consent in both directions`() {
        val saved = initial.withBackup(home, remote)
        for (profile in saved.profiles) {
            val newCa = PrivateCa(checkNotNull(PrivateCa.originOf(profile.endpoint)), "a".repeat(64))
            val flipped = if (profile.authMode == SpeechAuthMode.NONE) SpeechAuthMode.API_KEY else SpeechAuthMode.NONE
            for (edit in listOf(
                profile.copy(endpoint = profile.endpoint + "?v=2"),
                profile.copy(privateCa = newCa),
                profile.copy(authMode = flipped, apiKey = "replacement")
            )) {
                val changed = saved.withProfile(edit)
                assertNull(changed.active.backupProfileId)
                assertNull(changed.withProfile(profile).backupFor(home.id))
            }
        }
        assertEquals(listOf(home), saved.withoutProfile(remote.id).profiles)
        assertNull(saved.withProfile(remote.copy(apiKey = "")).active.backupProfileId)
    }

    @Test fun `renaming adjusting format and rotating keys preserve the chosen profile`() {
        val saved = initial.withBackup(home, remote)
        val edited = remote.copy(name = "New name", apiKey = "new", audioUploadFormat = AudioUploadFormat.AUTO)
        val changed = saved.withProfile(home.copy(name = "Main")).withProfile(edited)
        assertEquals(edited, changed.backupFor(home.id))
        assertEquals(changed, EndpointProfiles.decode(changed.encode()))
    }

    @Test fun `backup choice hides credentials and custom paths but shows scheme host and port`() {
        val profile = remote.copy(endpoint = "https://user:pass@remote.test:8443/path-secret?token=secret#fragment")
        assertEquals("https://remote.test:8443", profile.displayOrigin())
        assertEquals("http://[::1]:8080", home.copy(endpoint = "http://[::1]:8080/stt").displayOrigin())
    }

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
