package com.tyraen.voicekeyboard.feature.audio

import com.tyraen.voicekeyboard.feature.recognition.AmplitudeEndpointer
import com.tyraen.voicekeyboard.feature.recognition.RecognitionSession
import org.junit.Assert.*
import org.junit.Test

class PcmAmplitudeWindowTest {
    @Test fun `a short answer between silent reports starts speech and then ends normally`() {
        val window = PcmAmplitudeWindow(0)
        val limits = RecognitionSession.Limits()
        val endpointer = AmplitudeEndpointer(limits, 0)
        val samples = ShortArray(80) // Five milliseconds per read.
        for (at in 0L..300L step 5) {
            samples.fill(if (at in 40L..80L) 800 else 0)
            val level = window.accept(samples, samples.size, at)
            when (at) {
                0L, 300L -> assertEquals(0, level)
                150L -> assertEquals(800, level)
                else -> assertNull(level)
            }
            if (level != null) endpointer.amplitude(level, at)
        }
        assertTrue(endpointer.hasSpeech)
        assertEquals(AmplitudeEndpointer.Action.STOP, endpointer.action(150 + limits.completeSilenceMs))
    }

    @Test fun `manual stop endpointer waits through silence and initial pause`() {
        val limits = RecognitionSession.Limits(maximumCaptureMs = 600_000, automaticStop = false)
        val endpointer = AmplitudeEndpointer(limits, 0)
        assertTrue(endpointer.amplitude(800, 100))
        assertTrue(endpointer.hasSpeech)
        assertEquals(AmplitudeEndpointer.Action.WAIT, endpointer.action(100 + limits.completeSilenceMs))
        assertEquals(AmplitudeEndpointer.Action.WAIT, endpointer.action(599_999))
        assertEquals(AmplitudeEndpointer.Action.STOP, endpointer.action(600_000))
        val quiet = AmplitudeEndpointer(limits, 0)
        assertEquals(AmplitudeEndpointer.Action.WAIT, quiet.action(limits.noSpeechTimeoutMs + 1))
    }

    @Test fun `levels include negative peaks but never stale samples past a short read`() {
        val window = PcmAmplitudeWindow(200)
        val samples = shortArrayOf(-17, Short.MIN_VALUE)
        assertEquals(17, window.accept(samples, 1, 200))
        assertNull(window.accept(samples, 2, 345))
        assertEquals(32767, window.accept(samples, 1, 351))
        assertEquals(17, window.accept(samples, 1, 501))
    }
}
