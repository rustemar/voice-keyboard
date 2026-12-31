package com.tyraen.voicekeyboard.core.config

import com.tyraen.voicekeyboard.core.network.PrivateCa
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException

data class EndpointProfile(
    val id: String,
    val name: String,
    val apiKey: String,
    val endpoint: String,
    val model: String,
    val audioUploadFormat: AudioUploadFormat,
    val authMode: SpeechAuthMode = SpeechAuthMode.API_KEY,
    val privateCa: PrivateCa? = null,
    /** Local permission for new keyboard dictations only. Never copied by SettingsTransfer. */
    val backupProfileId: String? = null
) {
    internal val configuredForFailover: Boolean
        get() = id.isNotBlank() && endpoint.toHttpUrlOrNull() != null &&
            authMode.isConfigured(endpoint, apiKey) && privateCa?.matches(endpoint) != false

    companion object {
        const val DEFAULT_ID = "default"
        const val MAX_NAME_LENGTH = 60
    }
}

data class EndpointProfiles(val profiles: List<EndpointProfile>, val activeId: String) {
    val active: EndpointProfile get() = profiles.first { it.id == activeId }

    /** A backup's own selection applies only when that profile starts a new dictation. */
    fun backupFor(primaryId: String): EndpointProfile? {
        val primary = profiles.singleOrNull { it.id == primaryId } ?: return null
        val backupId = primary.backupProfileId ?: return null
        if (primaryId == backupId || !primary.configuredForFailover) return null
        return profiles.singleOrNull { it.id == backupId }?.takeIf { it.configuredForFailover }
    }

    /** Check the exact profiles shown in the confirmation against the current DataStore transaction. */
    internal fun withBackup(
        primary: EndpointProfile, backup: EndpointProfile?, needsCheck: (String) -> Boolean = { false }
    ): EndpointProfiles {
        require(active == primary)
        if (backup != null) {
            require(!needsCheck(primary.id) && !needsCheck(backup.id))
            require(primary.configuredForFailover && backup.configuredForFailover && primary.id != backup.id)
            require(profiles.singleOrNull { it.id == backup.id } == backup)
        }
        return copy(profiles = profiles.map {
            if (it.id == primary.id) it.copy(backupProfileId = backup?.id) else it
        })
    }

    internal fun withProfile(profile: EndpointProfile): EndpointProfiles {
        val previous = profiles.single { it.id == profile.id }
        val reset = previous.endpoint != profile.endpoint || previous.authMode != profile.authMode ||
            previous.privateCa != profile.privateCa || !profile.configuredForFailover
        // Editing or renaming a profile must never grant permission to upload to a second server.
        val edited = profile.copy(backupProfileId = if (reset) null else previous.backupProfileId)
        return copy(profiles = profiles.map {
            when {
                it.id == profile.id -> edited
                reset && it.backupProfileId == profile.id -> it.copy(backupProfileId = null)
                else -> it
            }
        })
    }

    internal fun withoutProfile(id: String): EndpointProfiles {
        val remaining = profiles.filterNot { it.id == id }.map {
            if (it.backupProfileId == id) it.copy(backupProfileId = null) else it
        }
        require(remaining.isNotEmpty())
        return EndpointProfiles(remaining, if (activeId == id) remaining.first().id else activeId)
    }

    internal fun encode(): String {
        val entries = JSONArray()
        for (profile in profiles) {
            entries.put(
                JSONObject()
                    .put("id", profile.id)
                    .put("name", profile.name)
                    .put("apiKey", profile.apiKey)
                    .put("endpoint", profile.endpoint)
                    .put("model", profile.model)
                    .put("audioUploadFormat", profile.audioUploadFormat.storageValue)
                    .put("authMode", profile.authMode.name)
                    .put("privateCa", profile.privateCa?.toJson())
                    .put("backupProfileId", profile.backupProfileId)
            )
        }
        return JSONObject().put("activeId", activeId).put("profiles", entries).toString()
    }

    internal companion object {
        private fun invalidRegistry(): Nothing = throw IOException("Invalid speech profile registry")

        // Android's getString coerces numbers and JSON null into strings, even for credentials.
        private fun JSONObject.requiredText(name: String): String = opt(name) as? String ?: invalidRegistry()

        /** A damaged registry must never fall back to the legacy server or an arbitrary first entry. */
        fun decode(encoded: String): EndpointProfiles = try {
            val parser = JSONTokener(encoded)
            val root = parser.nextValue() as? JSONObject ?: invalidRegistry()
            if (parser.nextClean() != '\u0000') invalidRegistry()
            val activeId = root.requiredText("activeId")
            val entries = root.getJSONArray("profiles")
            val ids = mutableSetOf<String>()
            val profiles = List(entries.length()) { index ->
                val profile = entries.getJSONObject(index)
                val id = profile.requiredText("id")
                if (id.isBlank() || !ids.add(id)) invalidRegistry()
                EndpointProfile(
                    id = id,
                    name = profile.requiredText("name"),
                    apiKey = profile.requiredText("apiKey"),
                    endpoint = profile.requiredText("endpoint"),
                    model = profile.requiredText("model"),
                    audioUploadFormat = AudioUploadFormat.fromStorage(profile.optString("audioUploadFormat")),
                    authMode = SpeechAuthMode.fromStorage(profile.optString("authMode")),
                    privateCa = PrivateCa.readFrom(profile),
                    backupProfileId = profile.opt("backupProfileId") as? String
                )
            }
            if (activeId !in ids) invalidRegistry()
            EndpointProfiles(profiles, activeId)
        } catch (_: JSONException) {
            // Parser messages may include the whole registry, including API keys.
            invalidRegistry()
        }
    }
}
