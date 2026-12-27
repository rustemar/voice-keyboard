package com.tyraen.voicekeyboard.core.config

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A profile is a saved destination. Its existence alone never enables transmission. */
internal object DictationMode {
    fun serverReady(prefs: UserPreferences, checks: ConnectionChecks) =
        prefs.endpointProfileId.isNotBlank() && prefs.endpoint.toHttpUrlOrNull() != null &&
            prefs.speechAuthConfigured && prefs.privateCa?.matches(prefs.endpoint) != false &&
            !checks.needsCheck(prefs.endpointProfileId)

    /** Never display a path, user info, access token or query string on the keyboard. */
    fun serverLabel(endpoint: String): String {
        val url = endpoint.toHttpUrlOrNull() ?: return ""
        val preset = ProviderPresets.speechToText.firstOrNull {
            val service = it.endpoint.toHttpUrlOrNull()
            service != null && service.scheme == url.scheme && service.host == url.host && service.port == url.port
        }
        return preset?.name ?: url.redact().removeSuffix("/...").removePrefix("https://")
    }
}
