package com.tyraen.voicekeyboard.feature.recognition

import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.feature.transcription.SpeechToTextClient
import com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * Local text is produced only by the installed device engine. Resolve an automatic
 * language choice from the recording itself, or reuse the live preview's pinned choice.
 */
internal suspend fun resolveLocalTranscription(
    device: OnDeviceSpeech,
    early: OnDeviceSpeech.Early?,
    audioFile: File,
    config: TranscriptionConfig
): TranscriptionConfig {
    if (config.candidates.isEmpty() || config.languageResolved) return config
    val choice = early?.selectedLanguage()?.takeIf { it in config.candidates }
        ?: device.detectLanguage(audioFile, config.candidates)
    require(choice in config.candidates) { "Local language is not one of the recording choices" }
    return config.copy(model = choice.model, language = choice.language, languageResolved = true)
}

/** Wraps the device engine only. No server client is reachable from this path. */
internal fun localSpeechClient(
    device: OnDeviceSpeech,
    early: () -> OnDeviceSpeech.Early?
): SpeechToTextClient = object : SpeechToTextClient {
    override suspend fun transcribe(audioFile: File, config: TranscriptionConfig): Result<String> {
        val live = early()
        // The finalized WAV closes the preview stream before its final tail is joined.
        live?.finalized()
        val resolved = resolveLocalTranscription(device, live, audioFile, config)
        return if (live != null) live.transcribe(audioFile, resolved) else device.transcribe(audioFile, resolved)
    }

    override suspend fun validateCredentials(config: TranscriptionConfig, cacheDir: File) =
        Result.failure<String>(UnsupportedOperationException())
}

/** The external dictation window shows the draft of the one active local request. */
internal object WindowRecognitionDraft {
    private val state = MutableStateFlow<String?>(null)
    val text: StateFlow<String?> = state

    fun update(value: String?) {
        state.value = value?.takeIf { it.isNotBlank() }
    }

    fun clear() = update(null)
}
