package com.tyraen.voicekeyboard.feature.transcription

import com.tyraen.voicekeyboard.core.config.EndpointProfiles
import com.tyraen.voicekeyboard.core.config.SpeechAuthMode
import com.tyraen.voicekeyboard.core.network.PrivateCa
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File

data class TranscriptionConfig(
    val apiKey: String,
    val endpoint: String,
    val model: String,
    val language: String,
    val prompt: String,
    val vocabulary: String = "",
    val recordingDurationMs: Long = 0L,
    val authMode: SpeechAuthMode = SpeechAuthMode.API_KEY,
    /** Every complete frame of the recorded PCM had a low local speech probability. */
    val quietRecording: Boolean = false,
    val privateCa: PrivateCa? = null,
    /** Report proven pre-upload connection failures to the queue for this attempt only. */
    val allowFailover: Boolean = false,
    val candidates: List<OnDeviceSpeech.Language> = emptyList(),
    /** True also for a decision to retain the manual fallback. */
    val languageResolved: Boolean = false,
    /** Optional local ranges. The first segment also owns [model] and [language]. */
    val segments: List<OnDeviceSpeech.Segment> = emptyList()
) {
    val speechAuthConfigured: Boolean
        get() = endpoint == OnDeviceSpeech.ENDPOINT || authMode.isConfigured(endpoint, apiKey)

    /** A capture may outlive a change of trust, including a switch away from system roots. */
    internal suspend fun trustStillCurrent(profileId: String, load: suspend () -> EndpointProfiles): Boolean {
        if (privateCa == null && PrivateCa.originOf(endpoint) == null) return true
        val current = load().profiles.singleOrNull { it.id == profileId }
        if (privateCa == null) return current?.privateCa == null
        return current != null && current.privateCa == privateCa && privateCa.matches(endpoint) &&
            current.endpoint.toHttpUrlOrNull() == endpoint.toHttpUrlOrNull() && current.authMode == authMode &&
            (authMode == SpeechAuthMode.NONE || current.apiKey == apiKey)
    }

    internal fun requestBuilder(): Request.Builder {
        require(speechAuthConfigured) { "Speech authentication is not configured" }
        return Request.Builder().url(endpoint).apply {
            if (authMode == SpeechAuthMode.API_KEY) header("Authorization", "Bearer $apiKey")
        }
    }
}

interface SpeechToTextClient {
    companion object {
        /** Request path appended when the user pastes a provider's base URL ("…/v1"). */
        const val REQUEST_PATH = "/audio/transcriptions"
    }

    suspend fun transcribe(audioFile: File, config: TranscriptionConfig): Result<String>
    suspend fun validateCredentials(config: TranscriptionConfig, cacheDir: File): Result<String>
}

object WhisperPromptBuilder {

    /**
     * Combines the locale style hint with the user's custom vocabulary.
     * The vocabulary is stored newline-separated; emitted comma-separated so Whisper
     * sees a natural list it can use as bias context. Whisper caps `prompt` at ~224 tokens —
     * the UI enforces a 600-character limit upstream which keeps us under that for any locale.
     */
    fun build(stylePrompt: String, vocabularyRaw: String): String {
        val vocabPart = vocabularyRaw
            .split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(", ")
        return when {
            stylePrompt.isBlank() && vocabPart.isEmpty() -> ""
            stylePrompt.isBlank() -> vocabPart
            vocabPart.isEmpty() -> stylePrompt
            else -> "$stylePrompt $vocabPart"
        }
    }
}
