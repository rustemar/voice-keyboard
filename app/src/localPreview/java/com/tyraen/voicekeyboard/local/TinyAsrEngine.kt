package com.tyraen.voicekeyboard.local

import android.content.Context
import android.content.res.AssetManager
import androidx.annotation.Keep
import com.tyraen.voicekeyboard.feature.audio.PcmUploadSource
import com.tyraen.voicekeyboard.feature.audio.SileroVoiceDetector
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray

/** TinyASR accepts one language per decoder session and supplies its own punctuation. */
@Keep
object TinyAsrEngine {
    private val lock = Mutex()
    private var requestId = 0L
    private var loaded = false
    private lateinit var assets: AssetManager
    private lateinit var detectorFile: File

    fun initialize(context: Context) {
        assets = context.applicationContext.assets
        detectorFile = LocalModels.file(context.applicationContext, TinyCatalog.detector)
    }

    private fun loadLibrary() {
        if (!loaded) {
            System.loadLibrary("vktinyasr")
            loaded = true
        }
    }

    /** A detector failure must leave manual dictation usable. Never swallow cancellation. */
    suspend fun detect(audio: File, candidates: List<String>): String? = withContext(Dispatchers.Default) {
        try {
            val source = PcmUploadSource.read(audio)
            require(source.sampleCount <= OnDeviceSpeech.MAX_SECONDS * PcmUploadSource.SAMPLE_RATE)
            detectPrefix(audio, source.sampleCount.toInt(), candidates, TinyLanguages.Windows(finalCandidates = candidates))
        } catch (e: CancellationException) {
            throw e
        } catch (e: java.io.IOException) {
            // A missing model or unreadable WAV is not a weak language prediction.
            throw e
        } catch (_: LinkageError) {
            null
        } catch (_: Exception) {
            null
        }
    }

    internal suspend fun detectPrefix(
        audio: File, samples: Int, candidates: List<String>, windows: TinyLanguages.Windows = TinyLanguages.Windows()
    ) = withDetector(audio, candidates) { predict ->
        windows.identify(samples, predict)?.let { candidates[it] }
    }

    internal suspend fun detectSegments(context: Context, audio: File, candidates: List<OnDeviceSpeech.Language>) =
        withContext(Dispatchers.Default) {
            val source = PcmUploadSource.read(audio)
            val samples = source.sampleCount
            require(samples <= OnDeviceSpeech.MAX_SECONDS * PcmUploadSource.SAMPLE_RATE)
            if (samples < PcmUploadSource.SAMPLE_RATE * 3 / 2) return@withContext emptyList()
            val pauses = TinyPhrases.analyze(context, source)
            withDetector(audio, candidates.map { it.language }) { predict ->
                pauses.plan(samples.toInt(), candidates, predict)
            }
        }

    private suspend fun <T> withDetector(
        audio: File, candidates: List<String>, identify: ((Int, Int) -> FloatArray?) -> T
    ): T = lock.withLock {
        loadLibrary()
        val lid by lazy(LazyThreadSafetyMode.NONE) { TinyDetector.read(detectorFile) }
        val vad by lazy(LazyThreadSafetyMode.NONE) { SileroVoiceDetector.readVerifiedModel(assets) }
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        val codes = candidates.toTypedArray()
        val coroutine = currentCoroutineContext()
        RandomAccessFile(audio, "r").use { input ->
            identify { offset, count ->
                coroutine.ensureActive()
                val bytes = ByteArray(count * PcmUploadSource.BYTES_PER_SAMPLE)
                input.seek(PcmUploadSource.HEADER_BYTES + offset.toLong() * PcmUploadSource.BYTES_PER_SAMPLE)
                input.readFully(bytes)
                val scores = if (bytes.all { it == 0.toByte() }) FloatArray(0)
                    else nativeDetect(lid, vad, bytes, codes, threads)
                coroutine.ensureActive()
                scores
            }
        }
    }

    suspend fun transcribe(
        model: File, audio: File, language: String, start: Int = 0, end: Int? = null
    ): String = withContext(Dispatchers.Default) {
        lock.withLock {
            check(model.isFile) { "Local speech model missing" }
            val decoder = TinyCatalog.decoder(model.name, model.length(), language)
            val source = PcmUploadSource.read(audio)
            require(source.sampleCount <= OnDeviceSpeech.MAX_SECONDS * PcmUploadSource.SAMPLE_RATE) {
                "Recording exceeds local dictation limit"
            }
            val total = source.sampleCount.toInt()
            val limit = end ?: total
            require(start >= 0 && start < limit && limit <= total)
            loadLibrary()
            val vad = SileroVoiceDetector.readVerifiedModel(assets)
            currentCoroutineContext().ensureActive()
            val id = ++requestId
            val result = suspendCancellableCoroutine<ByteArray?> { continuation ->
                continuation.invokeOnCancellation { nativeCancel(id) }
                continuation.resumeWith(runCatching {
                    nativeDecodeRange(
                        id, model.absolutePath, decoder.expandedBytes, vad, audio.absolutePath,
                        PcmUploadSource.HEADER_BYTES, total, start, limit - start, decoder.language,
                        Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
                    )
                })
            }
            val pieces = JSONArray(checkNotNull(result) { "Local speech recognition failed" }.decodeToString())
            buildString {
                for (i in 0 until pieces.length()) {
                    val words = pieces.getJSONArray(i)
                    for (j in 0 until words.length()) {
                        val word = words.getJSONObject(j)
                        if (isNotEmpty() && !word.optBoolean("join", false)) append(' ')
                        append(word.getString("text"))
                    }
                }
            }.trim()
        }
    }

    /** Lifetime and calls are serialized by LocalRecognition, including on cancellation. */
    internal class Live(private var handle: Long) {
        fun push(bytes: ByteArray, samples: Int, preview: Boolean): ByteArray {
            check(handle != 0L)
            return checkNotNull(nativePush(handle, bytes, samples, preview))
        }

        fun close() {
            if (handle != 0L) nativeClose(handle)
            handle = 0L
        }
    }

    internal suspend fun open(model: File, language: String): Live = lock.withLock {
        val decoder = TinyCatalog.decoder(model.name, model.length(), language)
        loadLibrary()
        val vad = SileroVoiceDetector.readVerifiedModel(assets)
        currentCoroutineContext().ensureActive()
        val handle = nativeOpen(++requestId, model.absolutePath, decoder.expandedBytes, vad, decoder.language,
            Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
        check(handle != 0L)
        Live(handle)
    }

    /** Wait out any active file decode. */
    @Suppress("UNUSED_PARAMETER")
    suspend fun release(model: File? = null) = lock.withLock { Unit }

    private external fun nativeCancel(id: Long)
    private external fun nativeOpen(
        id: Long, path: String, expanded: Int, vad: ByteArray, language: String, threads: Int
    ): Long
    private external fun nativePush(handle: Long, pcm: ByteArray, samples: Int, preview: Boolean): ByteArray?
    private external fun nativeClose(handle: Long)
    private external fun nativeDetect(
        model: ByteArray, vad: ByteArray, pcm: ByteArray, candidates: Array<String>, threads: Int
    ): FloatArray?
    private external fun nativeDecodeRange(
        id: Long, model: String, expandedBytes: Int, vad: ByteArray, audio: String, headerSize: Int,
        total: Int, start: Int, samples: Int, language: String, threads: Int
    ): ByteArray?
}
