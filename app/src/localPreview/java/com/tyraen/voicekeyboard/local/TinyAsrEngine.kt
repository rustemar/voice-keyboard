package com.tyraen.voicekeyboard.local

import android.content.Context
import android.content.res.AssetManager
import androidx.annotation.Keep
import com.tyraen.voicekeyboard.feature.audio.PcmUploadSource
import com.tyraen.voicekeyboard.feature.audio.SileroVoiceDetector
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import java.io.File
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

    suspend fun transcribe(model: File, audio: File, language: String): String = withContext(Dispatchers.Default) {
        lock.withLock {
            check(model.isFile) { "Local speech model missing" }
            val decoder = TinyCatalog.decoder(model.name, model.length(), language)
            val source = PcmUploadSource.read(audio)
            require(source.sampleCount <= OnDeviceSpeech.MAX_SECONDS * PcmUploadSource.SAMPLE_RATE) {
                "Recording exceeds local dictation limit"
            }
            if (!loaded) {
                System.loadLibrary("vktinyasr")
                loaded = true
            }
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
    private external fun nativeDecode(
        id: Long, model: String, expandedBytes: Int, vad: ByteArray, audio: String, headerSize: Int,
        samples: Int, language: String, threads: Int
    ): ByteArray?
}
