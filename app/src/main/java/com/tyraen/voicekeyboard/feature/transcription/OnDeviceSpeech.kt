package com.tyraen.voicekeyboard.feature.transcription

import android.app.Activity
import java.io.File
import kotlinx.coroutines.flow.StateFlow

/** Optional device engine. A recording keeps its destination even when the user changes modes. */
interface OnDeviceSpeech : SpeechToTextClient {
    val settingsActivity: Class<out Activity>
    var localEnabled: Boolean
    val localModelTitle: String?
    val keyboardModelTitle: String? get() = localModelTitle
    val supportsLiveDraft: Boolean get() = false

    /** Keep visible settings and keyboard windows in sync. The caller owns the subscription. */
    fun observeMode(onChange: () -> Unit): () -> Unit = {}

    /** Display language of a saved choice can differ from the engine language ("auto"). */
    data class Shortcut(
        val code: String, val model: String, val title: String, val active: Boolean,
        val explicitScript: Boolean = false, val candidates: List<Language> = emptyList(),
        val keyboardTitle: String = title
    )

    fun shortcuts(): List<Shortcut> = emptyList()
    fun useShortcut(shortcut: Shortcut): Boolean = false

    /** Snapshot the route before opening the microphone, including for a later disk retry. */
    fun selectedRoute(): Route?

    /** Optional per-recording work. Only the original queue item receives this in-memory handle. */
    fun beginEarly(route: Route): Early? = null

    interface Early {
        val decodedSamples: Int
        val draft: StateFlow<String>? get() = null
        val hasPreview: Boolean get() = draft != null
        val recoveredFromPreview: Boolean get() = false
        /** Runs on the recorder thread after a successful append. Never block or read audio here. */
        fun progress(file: File, samples: Long)
        fun stop()
        /** The WAV header and the last block have been written. The queue may now move the file. */
        fun finalized() {}
        suspend fun selectedLanguage(): Language? = null
        fun cancel()
        suspend fun transcribe(file: File, config: TranscriptionConfig): Result<String>
    }

    data class Language(val model: String, val language: String)

    /** The first choice is the manual fallback. An empty list means no detection. */
    data class Route(val model: String, val language: String, val candidates: List<Language> = emptyList())

    /** Select only from this recording's choices. Never consult the current keyboard language. */
    suspend fun detectLanguage(audio: File, candidates: List<Language>): Language = candidates.first()

    companion object {
        const val TINY_AUTO = "tiny-auto"
        const val MAX_SECONDS = 10 * 60
        // A non-HTTP destination cannot become a provider URL on recovery.
        const val ENDPOINT = "device:whisper"
    }
}
