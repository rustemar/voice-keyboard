package com.tyraen.voicekeyboard.feature.postprocessing

import android.content.Context
import android.text.BidiFormatter
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences
import com.tyraen.voicekeyboard.core.config.ProviderPresets
import com.tyraen.voicekeyboard.core.network.ApiEndpoint
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Only explicit menus and settings identify custom hosts. Never display paths or queries. */
internal fun PostProcessingPreferences.localRecipient(context: Context, compact: Boolean = false): String {
    val endpoint = resolvedEndpoint()
    val name = ProviderPresets.postProcessing.firstOrNull { ApiEndpoint.sameOrigin(it.endpoint, endpoint) }?.name
        ?: endpoint.toHttpUrlOrNull()?.takeUnless { compact }?.redact()?.removeSuffix("/...")?.removePrefix("https://")
        ?: return context.getString(R.string.status_custom_server)
    return BidiFormatter.getInstance(context.resources.configuration.locales[0]).unicodeWrap(name)
}

internal fun PostProcessingPreferences.localEditingLabel(context: Context): String? =
    if (permitsLocalRequest(this)) context.getString(R.string.local_edit_route, localRecipient(context)) else null
