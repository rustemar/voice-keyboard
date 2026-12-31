package com.tyraen.voicekeyboard.local

import android.content.Context
import com.tyraen.voicekeyboard.feature.audio.Pcm16VoiceFrameAssembler
import com.tyraen.voicekeyboard.feature.audio.PcmUploadSource
import com.tyraen.voicekeyboard.feature.audio.SileroVoiceDetector
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Language
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Segment
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Find evidence for a language change between phrases after Stop, using the final PCM. */
internal object TinyPhrases {
    private const val RATE = PcmUploadSource.SAMPLE_RATE
    private const val FRAME = Pcm16VoiceFrameAssembler.FRAME_SAMPLES
    private const val PAUSE = 4 // 128 ms without a speech frame
    private const val MIN_SPEECH = 23 // about 0.74 s of voiced frames
    private const val MIN_AFTER_SHORT_PAUSE = 32 // about one second
    private const val CONTEXT = 5 * FRAME

    fun supports(pairs: List<Language>) = pairs.size == 2 &&
        pairs.any { it.language == "en" } && pairs.any { it.language == "ar" } && TinyLanguages.valid(pairs)

    /** Frame indices are independent of wall time and of the capture worker's load. */
    class Pauses {
        private class Phrase(val first: Int, var end: Int, var voiced: Int)
        private val phrases = mutableListOf<Phrase>()
        private var frames = 0

        fun accept(probability: Float) {
            val index = frames++
            if (probability !in .5f..1f) return
            val last = phrases.lastOrNull()
            if (last == null || index - last.end >= PAUSE) {
                phrases.add(Phrase(index, index + 1, 1))
            } else {
                last.end = index + 1
                last.voiced++
            }
        }

        /** A weak first clause may belong to a confidently recognized second clause.
         * Use the longest pause between confident decisions, keeping the complete PCM. */
        fun plan(
            samples: Int, pairs: List<Language>, predict: (Int, Int) -> FloatArray?
        ): List<Segment> {
            if (phrases.count { it.voiced >= MIN_SPEECH } < 2) return emptyList()
            val changes = mutableListOf<Segment>()
            var current: Language? = null
            var previousEnd = 0
            var longest = 0
            var cut = 0
            for (phrase in phrases) {
                val pause = phrase.first - previousEnd
                if (pause > longest) {
                    longest = pause
                    // A long gap can include a quiet onset that VAD missed.
                    cut = previousEnd * FRAME + minOf(pause * FRAME / 2, 8 * FRAME)
                }
                previousEnd = phrase.end
                // A short borrowed name after a breath can resemble a second language.
                val brief = current != null && longest < 2 * PAUSE
                val minimum = if (brief) MIN_AFTER_SHORT_PAUSE else MIN_SPEECH
                if (phrase.voiced < minimum) continue
                val offset = (phrase.first * FRAME - CONTEXT).coerceAtLeast(0)
                val end = minOf(samples, phrase.end * FRAME + CONTEXT, offset + 12 * RATE)
                val scores = predict(offset, end - offset) ?: return emptyList()
                val next = TinyLanguages.confident(scores)?.let { pairs[it] } ?: continue
                if (current != null && next != current) {
                    if (changes.size >= OnDeviceSpeech.MAX_SEGMENTS - 1) return emptyList()
                    changes.add(Segment(cut, current))
                }
                current = next
                longest = 0
            }
            if (changes.isEmpty()) return emptyList()
            return changes + Segment(samples, checkNotNull(current))
        }
    }

    suspend fun analyze(context: Context, source: PcmUploadSource): Pauses {
        val pauses = Pauses()
        val block = ShortArray(4096)
        val pcm = ByteBuffer.allocate(block.size * PcmUploadSource.BYTES_PER_SAMPLE).order(ByteOrder.LITTLE_ENDIAN)
        SileroVoiceDetector.create(context).use { detector ->
            RandomAccessFile(source.file, "r").use { input ->
                input.seek(PcmUploadSource.HEADER_BYTES.toLong())
                var offset = 0L
                while (offset < source.sampleCount) {
                    currentCoroutineContext().ensureActive()
                    val count = minOf(source.sampleCount - offset, block.size.toLong()).toInt()
                    input.readFully(pcm.array(), 0, count * PcmUploadSource.BYTES_PER_SAMPLE)
                    pcm.asShortBuffer().get(block, 0, count)
                    offset += count
                    detector.accept(block, count, offset * 1000 / RATE) { probability, _ ->
                        pauses.accept(probability)
                    }
                }
            }
        }
        return pauses
    }
}
