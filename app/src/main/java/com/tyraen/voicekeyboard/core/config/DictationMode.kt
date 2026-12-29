package com.tyraen.voicekeyboard.core.config

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A profile is a saved destination. Its existence alone never enables transmission. */
internal object DictationMode {
    fun serverReady(prefs: UserPreferences, checks: ConnectionChecks) =
        prefs.endpointProfileId.isNotBlank() && prefs.endpoint.toHttpUrlOrNull() != null &&
            prefs.speechAuthConfigured && prefs.privateCa?.matches(prefs.endpoint) != false &&
            !checks.needsCheck(prefs.endpointProfileId)

    fun routeLabel(endpoint: String, backup: String?, format: (String, String) -> String): String {
        val primary = serverLabel(endpoint)
        return if (backup == null) primary else format(primary, serverLabel(backup))
    }

    /** Only preset names belong on the idle panel. Custom addresses stay in the chooser. */
    fun providerName(endpoint: String): String? = endpoint.toHttpUrlOrNull()?.let(::providerName)

    private fun providerName(url: HttpUrl) = ProviderPresets.speechToText.firstOrNull {
        val service = it.endpoint.toHttpUrlOrNull()
        service != null && service.scheme == url.scheme && service.host == url.host && service.port == url.port
    }?.name

    /** Never display a path, user info, access token or query string on the keyboard. */
    fun serverLabel(endpoint: String): String {
        val url = endpoint.toHttpUrlOrNull() ?: return ""
        return providerName(url) ?: url.redact().removeSuffix("/...").removePrefix("https://")
    }
}
