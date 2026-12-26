package com.tyraen.voicekeyboard.core.config

import com.tyraen.voicekeyboard.core.network.PrivateCa
import org.json.JSONArray
import org.json.JSONObject

data class EndpointProfile(
    val id: String,
    val name: String,
    val apiKey: String,
    val endpoint: String,
    val model: String,
    val audioUploadFormat: AudioUploadFormat,
    val authMode: SpeechAuthMode = SpeechAuthMode.API_KEY,
    val privateCa: PrivateCa? = null
) {
    companion object {
        const val DEFAULT_ID = "default"
        const val MAX_NAME_LENGTH = 60
    }
}

data class EndpointProfiles(val profiles: List<EndpointProfile>, val activeId: String) {
    val active: EndpointProfile get() = profiles.first { it.id == activeId }

    internal fun withProfile(profile: EndpointProfile): EndpointProfiles =
        copy(profiles = profiles.map { if (it.id == profile.id) profile else it })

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
            )
        }
        return JSONObject().put("activeId", activeId).put("profiles", entries).toString()
    }

    internal companion object {
        fun decode(encoded: String): EndpointProfiles {
            val root = JSONObject(encoded)
            val entries = root.getJSONArray("profiles")
            val profiles = List(entries.length()) { index ->
                val profile = entries.getJSONObject(index)
                EndpointProfile(
                    id = profile.getString("id"),
                    name = profile.getString("name"),
                    apiKey = profile.getString("apiKey"),
                    endpoint = profile.getString("endpoint"),
                    model = profile.getString("model"),
                    audioUploadFormat = AudioUploadFormat.fromStorage(profile.optString("audioUploadFormat")),
                    authMode = SpeechAuthMode.fromStorage(profile.optString("authMode")),
                    privateCa = PrivateCa.readFrom(profile)
                )
            }
            return EndpointProfiles(profiles, root.getString("activeId"))
        }
    }
}
