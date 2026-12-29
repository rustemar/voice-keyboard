package com.tyraen.voicekeyboard.local

import android.content.Context
import android.os.SystemClock
import com.tyraen.voicekeyboard.feature.transcription.HallucinationFilter
import com.tyraen.voicekeyboard.local.LocalModels.Model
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

    data class Transcript(val text: String, val elapsedMs: Long)

    private suspend fun unload() {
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
        if (coldStart || model != loaded) unload()
        loaded = model
        return LocalModels.file(context, model)
    }

    /** Never hold the engine lock while waiting for more PCM or for a capture to finish. */
    suspend fun next(
        context: Context, model: Model, file: File, offset: Int, available: Int
    ): GigaSegments.Piece = lock.withLock {
        require(model.engine.supportsEarly)
        GigaAmEngine.next(select(context, model, false), file, offset, available, model.engine)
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
