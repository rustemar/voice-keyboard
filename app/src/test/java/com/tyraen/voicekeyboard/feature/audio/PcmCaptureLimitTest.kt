package com.tyraen.voicekeyboard.feature.audio

import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PcmCaptureLimitTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun `local recording stops at the model limit even if the timer never runs`() {
        val limit = PcmCaptureLimit(OnDeviceSpeech.MAX_SECONDS)
        val cap = OnDeviceSpeech.MAX_SECONDS.toLong() * PcmUploadSource.SAMPLE_RATE
        assertEquals(512, limit.nextReadSize(cap - 512, 512))
        assertEquals(17, limit.nextReadSize(cap - 17, 512))
        assertEquals(0, limit.nextReadSize(cap, 512))
        assertEquals(0, limit.nextReadSize(cap + 1, 512))
        assertEquals(OnDeviceSpeech.MAX_SECONDS * 1_000L, limit.maxDurationMs)
    }

    @Test fun `short reads produce a finalized WAV with the exact last partial buffer`() {
        val limit = PcmCaptureLimit(1)
        val file = temporary.newFile("bounded.wav")
        val spool = PcmCaptureFile(file)
        val samples = ShortArray(512)
        var written = 0L
        // Simulate a nonblocking microphone returning fewer samples than requested.
        repeat(40) {
            val requested = limit.nextReadSize(written, samples.size)
            if (requested > 0) {
                val read = minOf(requested, 501)
                spool.append(samples, read)
                written += read
            }
        }
        assertEquals(0, limit.nextReadSize(written, samples.size))
        assertEquals(file, spool.finish(MicrophoneCaptureSession.MIN_CAPTURE_MS))
        assertEquals(16_000L, PcmUploadSource.read(file).sampleCount)
    }

    @Test fun `uncapped provider and setup recordings continue past the local limit`() {
        val limit = PcmCaptureLimit(null)
        val cap = OnDeviceSpeech.MAX_SECONDS.toLong() * PcmUploadSource.SAMPLE_RATE
        assertEquals(512, limit.nextReadSize(cap - 17, 512))
        assertEquals(512, limit.nextReadSize(cap + 1, 512))
        assertEquals(Long.MAX_VALUE, limit.maxDurationMs)
    }

    @Test fun `a nonpositive limit cannot open a recording`() {
        assertThrows(IllegalArgumentException::class.java) { PcmCaptureLimit(0) }
        assertThrows(IllegalArgumentException::class.java) { PcmCaptureLimit(-1) }
    }
}
