package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.feature.audio.PcmUploadSource
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * One IME recording. Only sample counts are signalled by the writer, never PCM arrays.
 * The queue can park the WAV immediately and wait for an in-flight inference later.
 */
internal class GigaCapture(
    scope: CoroutineScope,
    val enabled: Boolean,
    private val clock: () -> Long,
    private val display: (Int?) -> Unit,
    private val recognize: suspend (File, Int, Int) -> GigaSegments.Piece,
    private val finish: suspend (File, TranscriptionConfig, GigaCapture) -> Result<String>
) : OnDeviceSpeech.Early {
    private class Update(val file: File, val samples: Int)
    private val updates = Channel<Update>(Channel.CONFLATED)
    private val pieces = mutableListOf<GigaSegments.Piece>()
    @Volatile override var decodedSamples = 0
        private set
    @Volatile var stoppedAt = -1L
        private set
    var readySamples = 0
        private set

    private val worker = if (!enabled) null else scope.launch {
        try {
            for (update in updates) {
                while (stoppedAt < 0 && update.samples - decodedSamples >= GigaSegments.STABLE) {
                    currentCoroutineContext().ensureActive()
                    if (decodedSamples == 0) showProgress()
                    val piece = recognize(update.file, decodedSamples, update.samples)
                    currentCoroutineContext().ensureActive()
                    check(piece.start == decodedSamples && piece.end in (decodedSamples + 1)..update.samples)
                    pieces.add(piece)
                    decodedSamples = piece.end
                    showProgress()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A moved spool, unavailable model or inference error must never lose the original.
        } catch (_: LinkageError) {
            // The ordinary queue path reports a missing native engine and retains the WAV.
        } finally {
            updates.close()
        }
    }

    override fun progress(file: File, samples: Long) {
        if (enabled && stoppedAt < 0 && samples - decodedSamples >= GigaSegments.STABLE &&
            samples <= OnDeviceSpeech.MAX_SECONDS * PcmUploadSource.SAMPLE_RATE
        ) updates.trySend(Update(file, samples.toInt()))
    }

    @Synchronized private fun showProgress() {
        if (stoppedAt < 0) display(decodedSamples)
    }

    @Synchronized override fun stop() {
        if (stoppedAt >= 0) return
        readySamples = decodedSamples
        stoppedAt = clock()
        updates.close()
        display(null)
    }

    override fun cancel() {
        stop()
        worker?.cancel()
    }

    /** Join before acquiring LocalRecognition's mutex. A cancelled worker isn't a queue dismissal. */
    suspend fun completed(): List<GigaSegments.Piece> {
        worker?.join()
        currentCoroutineContext().ensureActive()
        return pieces
    }

    override suspend fun transcribe(file: File, config: TranscriptionConfig): Result<String> =
        finish(file, config, this)
}
