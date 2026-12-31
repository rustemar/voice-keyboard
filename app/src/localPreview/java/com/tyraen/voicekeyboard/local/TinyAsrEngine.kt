package com.tyraen.voicekeyboard.local

import android.content.Context
import android.content.res.AssetManager
import androidx.annotation.Keep
import com.tyraen.voicekeyboard.feature.audio.PcmUploadSource
import com.tyraen.voicekeyboard.feature.audio.SileroVoiceDetector
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray

/** TinyASR accepts one language per recording and supplies its own punctuation. */
@Keep
object TinyAsrEngine {
    private val lock = Mutex()
    private var requestId = 0L
    private var loaded = false
    private lateinit var assets: AssetManager

    fun initialize(context: Context) {
        assets = context.applicationContext.assets
    }

    private fun loadLibrary() {
        if (!loaded) {
            System.loadLibrary("vktinyasr")
            loaded = true
        }
    }

    private const val LID_SHA256 = "fd4535843d26625a3267b5ca269e145007c62188da718672930bb409653e64bc"

    /** A detector failure must leave manual dictation usable. Never swallow cancellation. */
    suspend fun detect(audio: File, candidates: List<String>): String? = withContext(Dispatchers.Default) {
        try {
            val source = PcmUploadSource.read(audio)
            require(source.sampleCount <= OnDeviceSpeech.MAX_SECONDS * PcmUploadSource.SAMPLE_RATE)
            detectPrefix(audio, source.sampleCount.toInt(), candidates)
        } catch (e: CancellationException) {
            throw e
        } catch (_: LinkageError) {
            null
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun detectPrefix(audio: File, samples: Int, candidates: List<String>) = lock.withLock {
        loadLibrary()
        val lid = assets.open("tinylid.bin").use { it.readBytes() }
        check(MessageDigest.getInstance("SHA-256").digest(lid).joinToString("") { "%02x".format(it) } == LID_SHA256)
        val vad = SileroVoiceDetector.readVerifiedModel(assets)
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        // Give a late start or a weak first estimate more speech before retaining the manual choice.
        for (seconds in listOf(4, 12)) {
            currentCoroutineContext().ensureActive()
            val count = minOf(samples, PcmUploadSource.SAMPLE_RATE * seconds)
            val bytes = ByteArray(count * PcmUploadSource.BYTES_PER_SAMPLE)
            RandomAccessFile(audio, "r").use {
                it.seek(PcmUploadSource.HEADER_BYTES.toLong())
                it.readFully(bytes)
            }
            val scores = nativeDetect(lid, vad, bytes, candidates.toTypedArray(), threads)
            currentCoroutineContext().ensureActive()
            if (scores != null) TinyLanguages.confident(scores)?.let { return@withLock candidates[it] }
            if (count == samples) break
        }
        null
    }

    suspend fun transcribe(model: File, audio: File, language: String): String = withContext(Dispatchers.Default) {
        lock.withLock {
            check(model.isFile) { "Local speech model missing" }
            val decoder = TinyCatalog.decoder(model.name, model.length(), language)
            val source = PcmUploadSource.read(audio)
            require(source.sampleCount <= OnDeviceSpeech.MAX_SECONDS * PcmUploadSource.SAMPLE_RATE) {
                "Recording exceeds local dictation limit"
            }
            loadLibrary()
            val vad = SileroVoiceDetector.readVerifiedModel(assets)
            currentCoroutineContext().ensureActive()
            val id = ++requestId
            val result = suspendCancellableCoroutine<ByteArray?> { continuation ->
                continuation.invokeOnCancellation { nativeCancel(id) }
                continuation.resumeWith(runCatching {
                    nativeDecode(
                        id, model.absolutePath, decoder.expandedBytes, vad, audio.absolutePath,
                        PcmUploadSource.HEADER_BYTES, source.sampleCount.toInt(), decoder.language,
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

    /** Native weights and the decoder are freed on every return. Wait out any active decode. */
    @Suppress("UNUSED_PARAMETER")
    suspend fun release(model: File? = null) = lock.withLock { Unit }

    private external fun nativeCancel(id: Long)
    private external fun nativeDetect(
        model: ByteArray, vad: ByteArray, pcm: ByteArray, candidates: Array<String>, threads: Int
    ): FloatArray?
    private external fun nativeDecode(
        id: Long, model: String, expandedBytes: Int, vad: ByteArray, audio: String, headerSize: Int,
        samples: Int, language: String, threads: Int
    ): ByteArray?
}
