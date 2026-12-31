package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.feature.audio.PcmCaptureFile
import com.tyraen.voicekeyboard.feature.audio.PcmUploadSource
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Language
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Route
import com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

internal interface TinyStream {
    /** Zero samples calls finish, after the last partial block has been drained. */
    suspend fun push(bytes: ByteArray, samples: Int, preview: Boolean): ByteArray
    suspend fun close()
}

/** Partial words are display-only, including when a decoder returns no final words. */
internal class TinyWords {
    private val committed = StringBuilder()
    private var partial = ""
    val result: String get() = committed.toString().trim()

    fun accept(bytes: ByteArray): String? {
        val events = JSONArray(bytes.decodeToString(throwOnInvalidSequence = true))
        if (events.length() == 0) return null
        for (i in 0 until events.length()) {
            val event = events.getJSONObject(i)
            when (event.getString("type")) {
                "commit", "replace" -> {
                    if (event.getString("type") == "replace") committed.clear()
                    committed.addWords(event.getJSONArray("words"))
                    partial = ""
                }
                "partial" -> partial = buildString {
                    addWords(event.getJSONArray("open"))
                    addWords(event.getJSONArray("tail"))
                }
                "eou" -> Unit
                else -> error("Unknown speech event")
            }
        }
        return committed.toString() + partial
    }

    private fun StringBuilder.addWords(words: JSONArray) {
        for (j in 0 until words.length()) {
            val word = words.getJSONObject(j)
            if ((isNotEmpty() || committed.isNotEmpty()) && !word.optBoolean("join", false)) append(' ')
            append(word.get("text") as String)
        }
    }
}

/**
 * The producer conflates high-water marks, never audio. A single descriptor follows the
 * recording through a queue rename. Only the closed WAV's header establishes its final size.
 */
internal class TinyCapture(
    scope: CoroutineScope,
    private val route: Route,
    private val clock: () -> Long,
    private val detect: suspend (File, Int) -> Language?,
    private val open: suspend (Language) -> TinyStream,
    private val deliver: suspend (File, TranscriptionConfig, TinyCapture) -> Result<String>
) : OnDeviceSpeech.Early {
    private companion object {
        const val BLOCK = 4096
        const val RATE = PcmUploadSource.SAMPLE_RATE
        const val MAX = OnDeviceSpeech.MAX_SECONDS * RATE
    }

    private data class Update(val file: File, val samples: Int)
    private val updates = Channel<Update>(Channel.CONFLATED)
    override val draft = MutableStateFlow("")
    override var recoveredFromPreview = false
        private set
    @Volatile override var decodedSamples = 0
        private set
    @Volatile var stoppedAt = -1L
        private set
    var readySamples = 0
        private set
    private var chosen: Language? = null
    private var transcript: String? = null
    var elapsedMs = 0L
        private set

    private val worker = scope.launch {
        try {
            recognize()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Missing, unreadable or incomplete data falls back to the durable WAV.
            recoveredFromPreview = true
        } catch (_: LinkageError) {
            // An unavailable decoder is reported by the normal file path.
            recoveredFromPreview = true
        } finally {
            updates.close()
            draft.value = ""
        }
    }

    override fun progress(file: File, samples: Long) {
        if (stoppedAt < 0 && samples in BLOCK.toLong()..MAX.toLong()) updates.trySend(Update(file, samples.toInt()))
    }

    @Synchronized override fun stop() {
        if (stoppedAt >= 0) return
        readySamples = decodedSamples
        stoppedAt = clock()
        draft.value = ""
    }

    override fun finalized() {
        stop()
        updates.close()
    }

    override fun cancel() {
        stop()
        updates.cancel()
        worker.cancel()
    }

    @Synchronized private fun display(value: String) {
        if (stoppedAt < 0 && (value.isNotBlank() || draft.value.isNotEmpty())) draft.value = value
    }

    private suspend fun recognize() {
        // Only a complete detector window can be pinned before Stop. An ambiguous
        // prefix waits for the next window, or for the ordinary final choice.
        var window = 4 * RATE
        for ((file, samples) in updates) {
            if (stoppedAt >= 0) return
            val choice = if (route.candidates.isEmpty()) Language(route.model, route.language) else {
                if (samples < window) continue
                val decision = detect(file, window)
                window = if (window == 4 * RATE) 12 * RATE else window + 10 * RATE
                if (decision == null) continue
                check(decision in route.candidates)
                decision
            }
            chosen = choice
            RandomAccessFile(file, "r").use { input ->
                input.seek(PcmUploadSource.HEADER_BYTES.toLong())
                val stream = open(choice)
                try {
                    drain(input, samples, stream)
                } finally {
                    withContext(NonCancellable) { stream.close() }
                }
            }
            return
        }
    }

    private suspend fun drain(input: RandomAccessFile, first: Int, stream: TinyStream) {
        val words = TinyWords()
        val bytes = ByteArray(BLOCK * PcmUploadSource.BYTES_PER_SAMPLE)
        suspend fun feed(available: Int, final: Boolean) {
            check(available in decodedSamples..MAX)
            while (available > decodedSamples && (final || available - decodedSamples >= BLOCK)) {
                currentCoroutineContext().ensureActive()
                val count = minOf(BLOCK, available - decodedSamples)
                input.readFully(bytes, 0, count * PcmUploadSource.BYTES_PER_SAMPLE)
                val start = clock()
                val events = stream.push(bytes, count, stoppedAt < 0)
                elapsedMs += clock() - start
                currentCoroutineContext().ensureActive()
                decodedSamples += count
                words.accept(events)?.let { display(it) }
            }
        }
        feed(first, false)
        for (update in updates) feed(update.samples, false)
        currentCoroutineContext().ensureActive()
        val size = input.length() - PcmUploadSource.HEADER_BYTES
        check(size in 2L..(MAX.toLong() * 2) && size % 2 == 0L)
        val header = ByteArray(PcmUploadSource.HEADER_BYTES)
        input.seek(0)
        input.readFully(header)
        check(header.contentEquals(PcmCaptureFile.header(size, RATE)))
        input.seek(PcmUploadSource.HEADER_BYTES + decodedSamples.toLong() * PcmUploadSource.BYTES_PER_SAMPLE)
        feed((size / 2).toInt(), true)
        val start = clock()
        words.accept(stream.push(bytes, 0, false))
        elapsedMs += clock() - start
        currentCoroutineContext().ensureActive()
        transcript = words.result
    }

    override suspend fun selectedLanguage(): Language? {
        worker.join()
        return chosen
    }

    fun completed(file: File, config: TranscriptionConfig): String? {
        val result = transcript?.takeIf {
            it.isNotBlank() && chosen == Language(config.model, config.language) &&
                PcmUploadSource.read(file).sampleCount == decodedSamples.toLong()
        }
        // A short automatic recording with no full detection window never started a stream.
        if (result == null && chosen != null) recoveredFromPreview = true
        return result
    }

    override suspend fun transcribe(file: File, config: TranscriptionConfig): Result<String> {
        worker.join()
        currentCoroutineContext().ensureActive()
        return deliver(file, config, this)
    }
}
