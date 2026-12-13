package com.tyraen.voicekeyboard.feature.audio

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QuietRecordingEvidenceTest {
    @get:Rule val temporary = TemporaryFolder()
    private val frame = Pcm16VoiceFrameAssembler.FRAME_SAMPLES

    private fun QuietRecordingEvidence.frames(count: Int, probability: Float = .01f) {
        repeat(count) {
            onProbability(probability)
            onChunkProcessed(frame)
        }
    }

    @Test fun `all complete frames and the final PCM tail are covered even with the timer disabled`() {
        val evidence = SpeechProbabilityEndpointer(500, 0, enabled = false).quietEvidence
        evidence.frames(15)
        assertFalse(evidence.covers(15L * frame))
        evidence.frames(1, .049f)
        assertTrue(evidence.covers(16L * frame))

        assertFalse(evidence.covers(16L * frame + 1))
        evidence.onChunkProcessed(1) // A partial final frame produces no probability.
        assertTrue(evidence.covers(16L * frame + 1))
    }

    @Test fun `one spoken uncertain or invalid frame disqualifies the whole recording`() {
        for (probability in listOf(.05f, .1f, .35f, .9f, -.01f, 1.1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            val evidence = QuietRecordingEvidence()
            evidence.frames(20)
            evidence.frames(1, probability)
            evidence.frames(20)
            assertFalse("probability=$probability", evidence.covers(41L * frame))
        }
    }

    @Test fun `a dropped chunk or absent frame callback cannot be treated as silence`() {
        val evidence = QuietRecordingEvidence()
        evidence.frames(32)
        assertFalse(evidence.covers(33L * frame)) // Analysis could not keep up with recording.
        evidence.onChunkProcessed(frame)
        assertFalse(evidence.covers(33L * frame)) // All bytes claimed but a score is missing.
    }

    @Test fun `uses only the verified length of the finalized source WAV`() = runTest {
        val evidence = QuietRecordingEvidence()
        evidence.frames(20)
        val file = temporary.newFile("capture.wav")
        val spool = PcmCaptureFile(file)
        spool.append(ShortArray(20 * frame), 20 * frame)
        assertFalse(evidence.coversFinalizedPcm(file)) // Header still describes an empty file.
        spool.finish(0)
        assertTrue(evidence.coversFinalizedPcm(file))
        file.appendBytes(byteArrayOf(0, 0)) // A stale header cannot establish complete coverage.
        assertFalse(evidence.coversFinalizedPcm(file))
    }
}
