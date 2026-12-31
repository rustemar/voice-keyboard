package com.tyraen.voicekeyboard.feature.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.tyraen.voicekeyboard.core.logging.DiagnosticLog
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.math.abs

/** The writer enforces the model's sample limit even while the main thread is stalled. */
internal class PcmCaptureLimit(maxDurationSeconds: Int?) {
    init {
        require(maxDurationSeconds == null || maxDurationSeconds > 0)
    }

    val maxDurationMs = maxDurationSeconds?.times(1_000L) ?: Long.MAX_VALUE
    private val maxSamples = maxDurationSeconds?.toLong()?.times(PcmCaptureSession.SAMPLE_RATE) ?: Long.MAX_VALUE

    fun nextReadSize(writtenSamples: Long, bufferSize: Int): Int =
        (maxSamples - writtenSamples).coerceIn(0L, bufferSize.toLong()).toInt()
}

/** Match MediaRecorder.maxAmplitude: keep short speech peaks between UI updates. */
internal class PcmAmplitudeWindow(startedAtMs: Long) {
    private var nextAtMs = startedAtMs
    private var peak = 0

    fun accept(samples: ShortArray, count: Int, atMs: Long): Int? {
        for (index in 0 until count) peak = maxOf(peak, abs(samples[index].toInt()))
        if (atMs < nextAtMs) return null
        nextAtMs = atMs + 150L
        val level = peak.coerceAtMost(32767)
        peak = 0
        return level
    }
}

/** One microphone feeds a private WAV and, for keyboard dictation, a separately bounded detector. */
internal class PcmCaptureSession private constructor(
    private val recorder: AudioRecord,
    private val spool: PcmCaptureFile,
    private val lease: MicrophoneGate.Lease,
    private val onAmplitude: (Int) -> Unit,
    onPcm: ((ShortArray, Int, Long) -> Unit)?,
    onClosed: () -> Unit,
    private val onUnexpectedStop: () -> Unit,
    private var onWritten: ((File, Long) -> Unit)?,
    private val startedAtMs: Long,
    private val limit: PcmCaptureLimit
) {
    private val recorderLock = Any()
    private var microphoneStopped = false
    private var recorderReleased = false
    private val stopRequested = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    private val amplitudeEnabled = AtomicBoolean(true)
    private val completion = CompletableDeferred<File?>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val analysis = onPcm?.let { PcmCaptureAnalysis(it, onClosed) }
    private val worker = Thread({ capture() }, "PcmCaptureWriter").apply { isDaemon = true }

    init {
        completion.invokeOnCompletion { if (completion.isCancelled) cancel() }
    }

    fun finish(): CaptureFinalization {
        requestStop()
        return CaptureFinalization(
            (SystemClock.elapsedRealtime() - startedAtMs).coerceIn(0L, limit.maxDurationMs), completion, ::cancel
        )
    }

    fun cancel() {
        cancelled.set(true)
        requestStop()
        // A writer can be in fsync. Cancellation must never wait for its file lock on Main.
        cleanupScope.launch { spool.cancel() }
        completion.complete(null)
    }

    private fun requestStop() {
        stopRequested.set(true)
        analysis?.close()
        // AudioRecord.read is nonblocking and the lock never covers file IO or detector calls.
        // The next capture can acquire the microphone as soon as this method returns.
        stopMicrophone()
    }

    private fun stopMicrophone() = synchronized(recorderLock) {
        if (!microphoneStopped) {
            microphoneStopped = true
            try {
                recorder.stop()
            } catch (error: Exception) {
                DiagnosticLog.recordFailure("Capture", "PCM microphone stop failed", error)
                releaseRecorder()
            }
        }
        lease.close()
    }

    private fun releaseRecorder() = synchronized(recorderLock) {
        if (!recorderReleased) {
            recorderReleased = true
            runCatching { recorder.release() }
        }
    }

    private fun capture() {
        val samples = ShortArray(512)
        var sampleCount = 0L
        val amplitudes = PcmAmplitudeWindow(startedAtMs)
        var notifyOwner = false
        try {
            while (!stopRequested.get()) {
                val requested = limit.nextReadSize(sampleCount, samples.size)
                if (requested == 0) {
                    // Finish the WAV and ask the owner to enqueue it through its normal stop path.
                    notifyOwner = true
                    break
                }
                val read = synchronized(recorderLock) {
                    if (microphoneStopped) 0
                    else recorder.read(samples, 0, requested, AudioRecord.READ_NON_BLOCKING)
                }
                if (read < 0) {
                    if (!stopRequested.get()) {
                        notifyOwner = true
                        DiagnosticLog.recordFailure("Capture", "PCM microphone read failed code=$read", IOException())
                    }
                    break
                }
                if (read == 0) {
                    val recorderStopped = synchronized(recorderLock) {
                        !microphoneStopped && recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING
                    }
                    if (recorderStopped && !stopRequested.get() && !cancelled.get()) {
                        notifyOwner = true
                        DiagnosticLog.record("Capture", "PCM microphone stopped without a stop request")
                        break
                    }
                    Thread.sleep(5)
                    continue
                }
                // A last chunk already read before stop still belongs in the recording.
                if (cancelled.get() || !spool.append(samples, read)) break
                sampleCount += read
                try {
                    onWritten?.invoke(spool.file, sampleCount)
                } catch (_: Exception) {
                    // Optional recognition cannot interrupt the only copy of the recording.
                    onWritten = null
                }
                val sampleAtMs = startedAtMs + sampleCount * 1_000 / SAMPLE_RATE
                analysis?.offer(samples, read, sampleAtMs)
                val level = amplitudes.accept(samples, read, SystemClock.elapsedRealtime())
                if (level != null) {
                    mainHandler.post {
                        if (!stopRequested.get() && !cancelled.get() && amplitudeEnabled.get()) {
                            try {
                                onAmplitude(level)
                            } catch (error: Exception) {
                                if (amplitudeEnabled.compareAndSet(true, false)) {
                                    DiagnosticLog.recordFailure("Capture", "PCM amplitude callback disabled", error)
                                }
                            }
                        }
                    }
                }
            }
        } catch (error: Exception) {
            if (!stopRequested.get() && !cancelled.get()) {
                notifyOwner = true
                DiagnosticLog.recordFailure("Capture", "PCM capture stopped", error)
            }
        } finally {
            stopRequested.set(true)
            stopMicrophone()
            releaseRecorder()
            analysis?.close()
            var file: File? = null
            try {
                if (cancelled.get()) spool.cancel()
                else file = spool.finish(MicrophoneCaptureSession.MIN_CAPTURE_MS)
            } catch (error: Exception) {
                DiagnosticLog.recordFailure("Capture", "PCM WAV finalization failed", error)
                if (!cancelled.get()) {
                    try {
                        file = spool.recover(MicrophoneCaptureSession.MIN_CAPTURE_MS)
                        if (file != null) DiagnosticLog.record("Capture", "PCM WAV header recovered")
                    } catch (repairError: Exception) {
                        DiagnosticLog.recordFailure("Capture", "PCM WAV repair failed", repairError)
                    }
                    if (file == null && spool.file.exists()) {
                        DiagnosticLog.record("Capture", "PCM source retained for recovery file=${spool.file.name} " +
                            "durationMs=${spool.durationMs}")
                    }
                }
            }
            if (cancelled.get()) {
                spool.cancel()
                completion.complete(null)
            } else {
                completion.complete(file)
            }
            if (notifyOwner && !cancelled.get()) {
                mainHandler.post {
                    if (!cancelled.get()) {
                        try {
                            onUnexpectedStop()
                        } catch (error: Exception) {
                            DiagnosticLog.recordFailure("Capture", "PCM stopped callback failed", error)
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun start(
            context: Context,
            file: File,
            lease: MicrophoneGate.Lease,
            onAmplitude: (Int) -> Unit,
            onPcm: ((ShortArray, Int, Long) -> Unit)?,
            onClosed: () -> Unit,
            onUnexpectedStop: () -> Unit,
            onWritten: ((File, Long) -> Unit)? = null,
            maxDurationSeconds: Int? = null
        ): PcmCaptureSession {
            var recorder: AudioRecord? = null
            var spool: PcmCaptureFile? = null
            var session: PcmCaptureSession? = null
            try {
                val limit = PcmCaptureLimit(maxDurationSeconds)
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
                    PackageManager.PERMISSION_GRANTED
                ) throw SecurityException("Microphone permission unavailable")
                val minimum = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                check(minimum > 0) { "PCM microphone format unavailable" }
                val output = PcmCaptureFile(file, SAMPLE_RATE)
                spool = output
                val source = AudioRecord.Builder()
                    .apply {
                        // SpeechRecognizer supplies the caller's attribution chain through this context.
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setContext(context)
                    }
                    .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    // More than a second is unnecessary for inference: analysis has its own queue.
                    .setBufferSizeInBytes(maxOf(minimum * 2, SAMPLE_RATE * 2))
                    .build()
                recorder = source
                check(source.state == AudioRecord.STATE_INITIALIZED && source.sampleRate == SAMPLE_RATE &&
                    source.channelCount == 1 && source.audioFormat == AudioFormat.ENCODING_PCM_16BIT) {
                    "PCM microphone initialization failed"
                }
                source.startRecording()
                check(source.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "PCM microphone did not start" }
                session = PcmCaptureSession(source, output, lease, onAmplitude, onPcm, onClosed, onUnexpectedStop,
                    onWritten, SystemClock.elapsedRealtime(), limit)
                session.worker.start()
                return session
            } catch (error: Exception) {
                if (session != null) {
                    session.cancel()
                    session.releaseRecorder()
                }
                else {
                    runCatching { recorder?.stop() }
                    runCatching { recorder?.release() }
                    spool?.cancel()
                    file.delete()
                    lease.close()
                }
                throw error
            }
        }
    }
}
