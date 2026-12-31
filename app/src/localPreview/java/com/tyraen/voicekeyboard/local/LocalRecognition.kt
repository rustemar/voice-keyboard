package com.tyraen.voicekeyboard.local

import android.content.Context
import android.os.SystemClock
import com.tyraen.voicekeyboard.feature.transcription.HallucinationFilter
import com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig
import com.tyraen.voicekeyboard.local.LocalModels.Model
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

internal enum class Engine {
    TINY, GIGA, MULTI, PARAKEET, NANO, WHISPER;

    val supportsEarly get() = this == GIGA || this == NANO
    val largeEncoder get() = this == PARAKEET || this == MULTI || this == NANO
}

internal val Model.engine: Engine
    get() = when (id) {
        "cohere-transcribe-2.0-nano" -> Engine.NANO
        "parakeet-v3" -> Engine.PARAKEET
        "gigaam-multi-v2" -> Engine.MULTI
        "gigaam-v4" -> Engine.GIGA
        "base", "small", "large-v3-turbo" -> Engine.WHISPER
        else -> if (id == "tinyasr" || id.startsWith("tinyasr-")) Engine.TINY else error("Unknown local speech model")
    }

internal val Model.title: String get() = if (engine == Engine.WHISPER) "Whisper $name" else name

/** Serialize the IME and the comparison screen. Keep at most one model in native memory. */
internal object LocalRecognition {
    private val lock = Mutex()
    private var loaded: Model? = null
    private var live: TinyAsrEngine.Live? = null
    private var released: CompletableDeferred<Unit>? = null

    data class Transcript(val text: String, val elapsedMs: Long)

    private suspend fun unload() {
        closeLive()
        when (loaded?.engine) {
            Engine.TINY -> TinyAsrEngine.release()
            Engine.PARAKEET -> ParakeetEngine.release()
            Engine.GIGA, Engine.MULTI, Engine.NANO -> GigaAmEngine.release()
            Engine.WHISPER -> WhisperEngine.release()
            null -> return
        }
        loaded = null
    }

    suspend fun delete(context: Context, model: Model) = lock.withLock {
        if (loaded == model) unload()
        LocalModels.delete(context, model)
    }

    private suspend fun select(context: Context, model: Model, coldStart: Boolean): File {
        check(LocalModels.installed(context, model))
        closeLive()
        if (coldStart || model != loaded) unload()
        loaded = model
        return LocalModels.file(context, model)
    }

    private fun closeLive() {
        live?.close()
        live = null
        released?.complete(Unit)
        released = null
    }

    /** Hold the model lock only for one native call. A queued file has priority over a draft. */
    suspend fun stream(context: Context, model: Model, language: String): TinyStream {
        require(model.engine == Engine.TINY)
        while (true) {
            val previous = lock.withLock {
                // A new microphone press can overlap the last blocks of the previous turn.
                released ?: return openStream(context, model, language)
            }
            previous.await()
        }
    }

    private suspend fun openStream(context: Context, model: Model, language: String): TinyStream {
        val decoder = TinyAsrEngine.open(select(context, model, false), language)
        live = decoder
        released = CompletableDeferred()
        return object : TinyStream {
            override suspend fun push(bytes: ByteArray, samples: Int, preview: Boolean) = lock.withLock {
                check(live === decoder)
                decoder.push(bytes, samples, preview)
            }

            override suspend fun close() = lock.withLock {
                if (live === decoder) closeLive()
            }
        }
    }

    /** Never hold the engine lock while waiting for more PCM or for a capture to finish. */
    suspend fun next(
        context: Context, model: Model, file: File, offset: Int, available: Int
    ): GigaSegments.Piece = lock.withLock {
        require(model.engine.supportsEarly)
        GigaAmEngine.next(select(context, model, false), file, offset, available, model.engine)
    }

    /** Decode sequentially, keeping only one pack in memory. An incomplete result must
     * leave the whole recording available for retry, including the first phrase. */
    suspend fun transcribeSegments(context: Context, audio: File, config: TranscriptionConfig): Transcript =
        lock.withLock {
            check(TinyPhrases.supports(config.candidates))
            val start = SystemClock.elapsedRealtime()
            var offset = 0
            val parts = config.segments.map { (end, choice) ->
                currentCoroutineContext().ensureActive()
                val pack = checkNotNull(TinyLanguages.model(choice))
                val path = select(context, pack, false)
                val text = TinyAsrEngine.transcribe(path, audio, choice.language, offset, end)
                check(text.isNotBlank())
                offset = end
                text
            }
            currentCoroutineContext().ensureActive()
            val cleaned = HallucinationFilter.clean(parts.joinToString(" "),
                recordingDurationMs = config.recordingDurationMs, quietRecording = config.quietRecording)
            Transcript(cleaned, SystemClock.elapsedRealtime() - start)
        }

    suspend fun run(
        context: Context, model: Model, audio: File, language: String, durationMs: Long,
        quiet: Boolean = false, coldStart: Boolean = false, ready: List<GigaSegments.Piece> = emptyList()
    ): Transcript = lock.withLock {
        val path = select(context, model, coldStart)
        val start = SystemClock.elapsedRealtime()
        val text = when (model.engine) {
            Engine.TINY -> TinyAsrEngine.transcribe(path, audio, language)
            Engine.PARAKEET -> ParakeetEngine.transcribe(path, audio)
            Engine.GIGA, Engine.MULTI, Engine.NANO -> GigaAmEngine.transcribe(path, audio, ready, model.engine)
            Engine.WHISPER -> WhisperEngine.transcribe(path, audio, language)
        }
        currentCoroutineContext().ensureActive()
        val cleaned = HallucinationFilter.clean(text, recordingDurationMs = durationMs, quietRecording = quiet)
        Transcript(cleaned, SystemClock.elapsedRealtime() - start)
    }
}
