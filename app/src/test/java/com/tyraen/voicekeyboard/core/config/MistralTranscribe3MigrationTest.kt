package com.tyraen.voicekeyboard.core.config

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MistralTranscribe3MigrationTest {
    private val endpoint = stringPreferencesKey("endpoint")
    private val model = stringPreferencesKey("model")
    private val legacy = "voxtral-mini-latest"
    private val migration = MistralTranscribe3Migration

    @Test fun `direct Mistral transcription upgrades the exact former model once`() = runTest {
        val textModel = stringPreferencesKey("pp_model")
        for (address in listOf(
            "https://api.mistral.ai/v1/audio/transcriptions",
            "https://api.mistral.ai/v1/",
            "api.mistral.ai/v1",
            "https://API.MISTRAL.AI:443/v1/audio/transcriptions/"
        )) {
            val before = preferencesOf(endpoint to address, model to legacy, textModel to legacy)
            assertTrue(migration.shouldMigrate(before))
            val after = migration.migrate(before)
            assertEquals(address, after[endpoint])
            assertEquals("voxtral-mini-transcribe-3-0", after[model])
            assertEquals(legacy, after[textModel])

            val manuallyRestored = after.toMutablePreferences().apply { this[model] = legacy }
            assertFalse(migration.shouldMigrate(manuallyRestored))
        }
    }

    @Test fun `other addresses and other model choices survive migration`() = runTest {
        val official = "https://api.mistral.ai/v1/audio/transcriptions"
        val configs = listOf(
            official to "voxtral-mini-2602",
            official to "voxtral-small-transcribe-3-0",
            official to "",
            "https://example.com/v1/audio/transcriptions" to legacy,
            "https://api.mistral.ai.example.com/v1" to legacy,
            "http://api.mistral.ai/v1" to legacy,
            "https://api.mistral.ai:7443/v1" to legacy,
            "https://user@api.mistral.ai/v1" to legacy,
            "https://api.mistral.ai/proxy/v1" to legacy,
            "https://api.mistral.ai/v1/chat/completions" to legacy,
            "$official?route=custom" to legacy,
            "$official#custom" to legacy,
            "" to legacy
        )
        for ((address, choice) in configs) {
            val after = migration.migrate(preferencesOf(endpoint to address, model to choice))
            assertEquals(address, after[endpoint])
            assertEquals(address, choice, after[model])
            assertFalse(migration.shouldMigrate(after))
        }
    }

    @Test fun `fresh settings keep the default provider and allow a later manual legacy selection`() = runTest {
        val fresh = migration.migrate(emptyPreferences())
        assertNull(fresh[endpoint])
        assertNull(fresh[model])
        val explicit = fresh.toMutablePreferences().apply {
            this[endpoint] = "https://api.mistral.ai/v1/audio/transcriptions"
            this[model] = legacy
        }
        assertFalse(migration.shouldMigrate(explicit))
    }
}
