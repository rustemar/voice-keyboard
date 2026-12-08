package com.tyraen.voicekeyboard.core.config

import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.tyraen.voicekeyboard.core.network.ApiEndpoint
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Upgrade the old direct Mistral preset once, leaving later model choices to the user. */
internal object MistralTranscribe3Migration : DataMigration<Preferences> {
    val ENDPOINT = stringPreferencesKey("endpoint")
    val MODEL = stringPreferencesKey("model")
    private val applied = booleanPreferencesKey("mistral_transcribe_3_migrated")
    private val directEndpoint = ProviderPresets.MISTRAL_TRANSCRIPTIONS_URL.toHttpUrl()

    override suspend fun shouldMigrate(currentData: Preferences): Boolean = currentData[applied] != true

    override suspend fun migrate(currentData: Preferences): Preferences {
        return currentData.toMutablePreferences().apply {
            if (this[MODEL] == "voxtral-mini-latest") {
                val url = ApiEndpoint.complete(this[ENDPOINT].orEmpty(), "/audio/transcriptions")
                if (url.toHttpUrlOrNull() == directEndpoint) this[MODEL] = ProviderPresets.VOXTRAL_MINI_TRANSCRIBE_3
            }
            this[applied] = true
        }
    }

    override suspend fun cleanUp() = Unit
}
