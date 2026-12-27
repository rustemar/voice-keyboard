package com.tyraen.voicekeyboard.local

import androidx.annotation.Keep
import com.tyraen.voicekeyboard.feature.audio.PcmUploadSource
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One CPU model for the preview. Only verified private model files may be passed here. */
@Keep
object WhisperEngine {
    // Limit the native float buffer to 38.4 MB. Reject oversized recordings without truncation.
    const val MAX_SECONDS = OnDeviceSpeech.MAX_SECONDS
    private const val IDLE_MS = 30_000L
    private val lock = Mutex()
    private val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var idle: Job? = null
    private var libraryLoaded = false
    private var requestId = 0L
    private var cached: Weights? = null

    private data class Weights(val file: File, val bytes: Long, val modified: Long)

    suspend fun transcribe(model: File, audio: File, language: String): String = withContext(Dispatchers.Default) {
        lock.withLock {
            val source = PcmUploadSource.read(audio)
            require(source.sampleCount <= MAX_SECONDS * PcmUploadSource.SAMPLE_RATE) {
                "Recording exceeds local dictation limit"
            }
            val weights = Weights(model.absoluteFile, model.length(), model.lastModified())
            check(model.isFile && weights.bytes > 0) { "Local speech model missing" }
            idle?.cancel()
            try {
                if (!libraryLoaded) {
                    System.loadLibrary("vkwhisper")
                    libraryLoaded = true
                }
                if (weights != cached) {
                    unload()
                    check(nativeLoad(weights.file.path)) { "Cannot load local speech model" }
                    cached = weights
                }
                currentCoroutineContext().ensureActive()
                val request = ++requestId
                val result = suspendCancellableCoroutine<ByteArray?> { continuation ->
                    // Keep the mutex until JNI returns. The cancellation handler only signals
                    // the decoder, never frees the in-use model or changes a later request.
                    continuation.invokeOnCancellation { nativeCancel(request) }
                    continuation.resumeWith(runCatching {
                        nativeDecode(
                            request, audio.absolutePath, PcmUploadSource.HEADER_BYTES,
                            source.sampleCount.toInt(), language.trim().ifEmpty { "auto" },
                            Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
                        )
                    })
                }
                checkNotNull(result) { "Local speech recognition failed" }.decodeToString().trim()
            } catch (error: LinkageError) {
                throw IllegalStateException("Local speech engine unavailable", error)
            } finally {
                if (cached != null) {
                    idle = cleanup.launch {
                        delay(IDLE_MS)
                        lock.withLock { unload() }
                    }
                }
            }
        }
    }

    /** Deletion may race a dictation. Wait for the worker and leave any newer model alone. */
    suspend fun release(model: File? = null) = withContext(Dispatchers.Default) {
        lock.withLock {
            if (model == null || cached?.file == model.absoluteFile) {
                idle?.cancel()
                unload()
            }
        }
    }

    private fun unload() {
        if (cached != null) nativeRelease()
        cached = null
    }

    private external fun nativeLoad(path: String): Boolean
    private external fun nativeRelease()
    private external fun nativeCancel(request: Long)
    private external fun nativeDecode(
        request: Long, path: String, headerSize: Int, samples: Int, language: String, threads: Int
    ): ByteArray?
}
