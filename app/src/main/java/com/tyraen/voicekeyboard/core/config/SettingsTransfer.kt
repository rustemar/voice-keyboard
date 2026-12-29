package com.tyraen.voicekeyboard.core.config

import com.tyraen.voicekeyboard.core.network.ApiEndpoint
import com.tyraen.voicekeyboard.feature.transcription.SpeechToTextClient
import com.tyraen.voicekeyboard.feature.vocabulary.TextReplacementRules
import java.util.UUID

/** A missing section leaves that entire group of settings on the device untouched. */
internal data class SettingsTransfer(
    val dictionary: TransferDictionary? = null,
    val keyboard: TransferKeyboard? = null,
    val connections: TransferConnections? = null
)

/** The list used to detect accidental copies of saved keys is never serialized. */
internal class ExportSource(val settings: SettingsTransfer, val secrets: List<String>)

/** A missing wrapper means the export excluded keys. An included key can be empty. */
internal data class TransferApiKey(val value: String) {
    override fun toString() = "[redacted]"
}

internal data class TransferDictionary(
    val recognitionHints: String,
    val postProcessingVocabulary: String,
    val replacements: List<TextReplacementRules.Rule>
)

internal data class TransferKeyboard(
    val theme: String,
    val interfaceLanguage: String,
    val autoRecord: Boolean,
    val keepScreenOnWhileRecording: Boolean,
    val recordingSoundsEnabled: Boolean,
    val microphoneHapticsEnabled: Boolean,
    val addTrailingSpace: Boolean,
    val singleWordStripPunctuation: Boolean,
    val returnToPreviousKeyboard: Boolean,
    val silenceAutoStopEnabled: Boolean,
    val silenceAutoStopPauseMs: Int,
    val autoSendAfterSilenceEnabled: Boolean,
    val savedActionsPosition: SavedActionsPosition,
    val compactTerminal: Boolean,
    val quickCorrectionEnabled: Boolean,
    val textActionsEnabled: Boolean,
    val quickCorrectionLayout: String
)

internal data class TransferConnections(
    val profiles: List<TransferProfile>,
    val activeIndex: Int,
    val languages: String,
    val activeLanguage: String,
    val prompt: String,
    val postProcessing: TransferPostProcessing,
    val toggles: PreferenceStore.ToggleStates
) {
    val includesApiKeys: Boolean get() = postProcessing.apiKey != null
}

internal data class TransferProfile(
    val name: String,
    val endpoint: String,
    val model: String,
    val audioUploadFormat: AudioUploadFormat,
    val authMode: SpeechAuthMode,
    val apiKey: TransferApiKey? = null
) {
    // Custom endpoints can also contain credentials in a path or query.
    override fun toString() = "TransferProfile(authMode=$authMode)"

    // Both local and foreign queues can refer to an old id, even for the same URL.
    fun newProfile() = EndpointProfile(
        id = UUID.randomUUID().toString(),
        name = name,
        apiKey = apiKey?.value.orEmpty(),
        endpoint = ApiEndpoint.complete(endpoint, SpeechToTextClient.REQUEST_PATH),
        model = model,
        audioUploadFormat = audioUploadFormat,
        authMode = authMode
    )

    companion object {
        fun from(profile: EndpointProfile, includeApiKeys: Boolean = false) = TransferProfile(
            name = profile.name,
            endpoint = profile.endpoint,
            model = profile.model,
            audioUploadFormat = profile.audioUploadFormat,
            authMode = profile.authMode,
            // A key can remain in storage after a user switches to keyless authentication.
            apiKey = if (includeApiKeys) {
                TransferApiKey(if (profile.authMode == SpeechAuthMode.API_KEY) profile.apiKey else "")
            } else null
        )
    }
}

internal data class TransferPostProcessing(
    val enabled: Boolean,
    val provider: String,
    val endpoint: String,
    val model: String,
    val temperature: Float,
    val promptFix: String,
    val promptShorten: String,
    val promptEmoji: String,
    val promptSuffix: String,
    val translateLang: String,
    val translateModel: String,
    val terminalVisible: Boolean,
    val contextEnabled: Boolean,
    val apiKey: TransferApiKey? = null
) {
    override fun toString() = "TransferPostProcessing(enabled=$enabled)"

    fun toPreferences() = PostProcessingPreferences(
        enabled = enabled,
        provider = provider,
        apiKey = apiKey?.value.orEmpty(),
        endpoint = endpoint,
        model = model,
        temperature = temperature,
        promptFix = promptFix,
        promptShorten = promptShorten,
        promptEmoji = promptEmoji,
        promptSuffix = promptSuffix,
        translateLang = translateLang,
        translateModel = translateModel,
        terminalVisible = terminalVisible,
        contextEnabled = contextEnabled
    )

    companion object {
        fun from(prefs: PostProcessingPreferences, includeApiKeys: Boolean = false) = TransferPostProcessing(
            enabled = prefs.enabled,
            provider = prefs.provider,
            endpoint = prefs.endpoint,
            model = prefs.model,
            temperature = prefs.temperature,
            promptFix = prefs.promptFix,
            promptShorten = prefs.promptShorten,
            promptEmoji = prefs.promptEmoji,
            promptSuffix = prefs.promptSuffix,
            translateLang = prefs.translateLang,
            translateModel = prefs.translateModel,
            terminalVisible = prefs.terminalVisible,
            contextEnabled = prefs.contextEnabled,
            apiKey = if (includeApiKeys) TransferApiKey(prefs.apiKey) else null
        )
    }
}
