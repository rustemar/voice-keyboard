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

/** Keep credentials outside the portable objects and their generated toString methods. */
internal class ExportSource(val settings: SettingsTransfer, val secrets: List<String>)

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
    val savedActionsLeft: Boolean,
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
)

internal data class TransferProfile(
    val name: String,
    val endpoint: String,
    val model: String,
    val audioUploadFormat: AudioUploadFormat,
    val authMode: SpeechAuthMode
) {
    // Both local and foreign queues can refer to an old id, even for the same URL.
    fun newProfile() = EndpointProfile(
        id = UUID.randomUUID().toString(),
        name = name,
        apiKey = "",
        endpoint = ApiEndpoint.complete(endpoint, SpeechToTextClient.REQUEST_PATH),
        model = model,
        audioUploadFormat = audioUploadFormat,
        authMode = authMode
    )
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
    val contextEnabled: Boolean
) {
    fun toPreferences() = PostProcessingPreferences(
        enabled = enabled,
        provider = provider,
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
        fun from(prefs: PostProcessingPreferences) = TransferPostProcessing(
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
            contextEnabled = prefs.contextEnabled
        )
    }
}
