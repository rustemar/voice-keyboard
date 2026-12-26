package com.tyraen.voicekeyboard.core.config

import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import com.tyraen.voicekeyboard.core.network.ApiEndpoint
import com.tyraen.voicekeyboard.core.network.PrivateCa

data class UserPreferences(
    val apiKey: String,
    val endpoint: String,
    val model: String,
    /** Comma-separated Whisper language codes the user dictates in, e.g. "ru, en". */
    val languages: String,
    /** The code currently selected on the keyboard. Always one of [languageCodes]. */
    val activeLanguage: String,
    val autoRecord: Boolean,
    val addTrailingSpace: Boolean,
    val prompt: String,
    val singleWordStripPunctuation: Boolean = false,
    /**
     * Hand back to the keyboard that opened this one by itself once a dictation has been typed.
     * The key in the panel's top corner goes back whether or not this is on.
     */
    val returnToPreviousKeyboard: Boolean = false,
    /** Optional keyboard-only endpointing; manual dictation remains the default. */
    val silenceAutoStopEnabled: Boolean = false,
    val silenceAutoStopPauseMs: Int = SilenceAutoStopSettings.DEFAULT_PAUSE_MS,
    /** Opt-in sending after a dictation finishes automatically on a speech pause. */
    val autoSendAfterSilenceEnabled: Boolean = false,
    /** First-install defaults are resolved and persisted by the DataStore migration, not here. */
    val recordingSoundsEnabled: Boolean = false,
    val microphoneHapticsEnabled: Boolean = false,
    val keepScreenOnWhileRecording: Boolean = true,
    val audioUploadFormat: AudioUploadFormat = AudioUploadFormat.AUTO,
    val endpointProfileId: String = EndpointProfile.DEFAULT_ID,
    val authMode: SpeechAuthMode = SpeechAuthMode.API_KEY,
    val privateCa: PrivateCa? = null,
    val backupProfile: EndpointProfile? = null
) {
    val speechAuthConfigured: Boolean get() = authMode.isConfigured(endpoint, apiKey)
    val languageCodes: List<String> get() = TranscriptionLocale.parseCodes(languages)

    /** Google's chat audio example uses WAV. Keep the saved format when switching providers. */
    val effectiveAudioUploadFormat: AudioUploadFormat
        get() = if (ApiEndpoint.isGemini(endpoint)) AudioUploadFormat.WAV else audioUploadFormat

    /** The keyboard owns a single file across both attempts. Other speech entry points use only the primary. */
    val keyboardAudioUploadFormat: AudioUploadFormat
        get() = if (backupProfile != null &&
            (backupProfile.audioUploadFormat == AudioUploadFormat.WAV || ApiEndpoint.isGemini(backupProfile.endpoint))
        ) AudioUploadFormat.WAV else effectiveAudioUploadFormat

    /**
     * The code sent to Whisper. Falls back to the first configured language when the stored
     * active code was removed from the list (edited in settings) — and to blank when the user
     * configured no language at all, which makes Whisper auto-detect.
     */
    val effectiveLanguage: String
        get() {
            val codes = languageCodes
            return when {
                codes.isEmpty() -> ""
                activeLanguage in codes -> activeLanguage
                else -> codes.first()
            }
        }
}
