package com.tyraen.voicekeyboard.feature.audio

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Per-recording Silero observations. Only the analysis worker writes these counters. */
internal class QuietRecordingEvidence {
    @Volatile private var quietFrames = 0L
    @Volatile private var processedSamples = 0L

    fun onProbability(probability: Float) {
        if (quietFrames < 0) return
        // A single uncertain or invalid frame disqualifies this recording permanently.
        quietFrames = if (probability >= 0f && probability < MAX_QUIET_PROBABILITY) quietFrames + 1 else -1
    }

    /** A failed, dropped or partially analyzed chunk must never count towards coverage. */
    fun onChunkProcessed(sampleCount: Int) {
        processedSamples += sampleCount
    }

    fun covers(sourceSamples: Long): Boolean {
        // The worker publishes the sample count after the frames from that chunk. When it
        // matches, all observations for the actual file are visible, including the last one.
        if (processedSamples != sourceSamples) return false
        val fullFrames = sourceSamples / Pcm16VoiceFrameAssembler.FRAME_SAMPLES
        return fullFrames >= MIN_FRAMES && quietFrames == fullFrames
    }

    suspend fun coversFinalizedPcm(file: File): Boolean {
        if (quietFrames < MIN_FRAMES) return false
        return withContext(Dispatchers.IO) {
            // Read the original WAV before queue admission, even when its upload will be Opus
            // or AAC. Failure to establish its length leaves the transcript eligible for use.
            val source = try {
                PcmUploadSource.read(file)
            } catch (_: Exception) {
                return@withContext false
            }
            covers(source.sampleCount)
        }
    }

    private companion object {
        // More conservative than the pause timer. Even faint speech can score near 0.05.
        const val MAX_QUIET_PROBABILITY = 0.05f
        const val MIN_FRAMES = 16L // 512 ms
    }
}
