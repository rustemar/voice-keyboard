package com.tyraen.voicekeyboard.feature.postprocessing

import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences
import com.tyraen.voicekeyboard.core.config.ProviderPresets

/** The editable fields travel together. Switches and the local grant always come from storage. */
internal class PostProcessingForm(
    private val original: PostProcessingPreferences,
    private val local: Boolean,
    val custom: Boolean,
    val fields: PostProcessingPreferences,
    val temperatureText: String
) {
    fun canRestore(saved: PostProcessingPreferences, onDevice: Boolean): Boolean =
        local == onDevice && original.copy(
            enabled = saved.enabled,
            terminalVisible = saved.terminalVisible,
            contextEnabled = saved.contextEnabled,
            localConsent = saved.localConsent
        ) == saved

    fun preferences(): PostProcessingPreferences {
        val connection = original.copy(
            provider = fields.provider,
            endpoint = fields.endpoint.trim(),
            apiKey = fields.apiKey.trim(),
            model = fields.model.trim(),
            temperature = PostProcessingPreferences.parseTemperature(temperatureText),
            promptFix = PostProcessingPreferences.normalizePrompt(
                fields.promptFix, PostProcessingPreferences.DEFAULT_PROMPT_FIX
            )
        )
        if (local) return connection
        return connection.copy(
            promptShorten = fields.promptShorten,
            promptEmoji = fields.promptEmoji,
            promptSuffix = fields.promptSuffix,
            translateLang = fields.translateLang,
            translateModel = fields.translateModel.trim()
        ).withNormalizedPrompts()
    }

    fun hasChanges(): Boolean = preferences().withNormalizedPrompts() != original.withNormalizedPrompts()
}

/** A familiar host can still have a private path, query, port or protocol override. */
internal fun PostProcessingPreferences.exactPresetIndex(): Int {
    val address = endpoint.trim().ifBlank { PostProcessingPreferences.defaultEndpoint(provider) }
    return ProviderPresets.postProcessing.indexOfFirst { it.endpoint == address && it.provider == provider }
}
