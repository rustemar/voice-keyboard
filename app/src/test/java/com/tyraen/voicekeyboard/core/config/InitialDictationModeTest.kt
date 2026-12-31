package com.tyraen.voicekeyboard.core.config

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class InitialDictationModeTest {
    private val source = emptyPreferences()
    private val server = EndpointProfile(
        "one", "Home", "", "http://127.0.0.1:19871/v1/audio/transcriptions",
        "model", AudioUploadFormat.AUTO, SpeechAuthMode.NONE
    )

    @Test fun existingProviderAndKeylessServerStayActive() = runBlocking {
        for (profile in listOf(server, server.copy(apiKey = "sample", authMode = SpeechAuthMode.API_KEY))) {
            var choice: Boolean? = null
            val migration = InitialDictationMode({ choice != null }, { profile }, { choice = it })
            assertTrue(migration.shouldMigrate(source))
            assertSame(source, migration.migrate(source))
            assertEquals(false, choice)
            assertFalse(migration.shouldMigrate(source))
        }
    }

    @Test fun missingKeyDoesNotOptIntoNetworkRecognition() = runBlocking {
        var choice: Boolean? = null
        val migration = InitialDictationMode({ choice != null }, { server.copy(authMode = SpeechAuthMode.API_KEY) }, { choice = it })
        assertSame(source, migration.migrate(source))
        assertEquals(true, choice)
    }

    @Test fun damagedProfilesDoNotPersistAnInitialRoute() = runBlocking {
        val key = stringPreferencesKey("speech_endpoint_profiles")
        val encoded = EndpointProfiles(listOf(server), "missing").encode()
        val data = mutablePreferencesOf(key to encoded)
        var choice: Boolean? = null
        val migration = InitialDictationMode({ choice != null },
            { PreferenceStore.storedEndpointProfiles(it)?.active ?: server }, { choice = it })
        assertTrue(runCatching { migration.migrate(data) }.exceptionOrNull() is IOException)
        assertNull(choice)
        assertEquals(encoded, data[key])
    }

    @Test fun explicitChoiceIsNeverOverwritten() = runBlocking {
        for (initial in listOf(true, false)) {
            var choice: Boolean? = initial
            val migration = InitialDictationMode({ choice != null }, { server }, { choice = it })
            assertFalse(migration.shouldMigrate(source))
            migration.migrate(source)
            assertEquals(initial, choice)
        }
    }
}
