package com.tyraen.voicekeyboard.local

import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ShortBuffer

class GigaAmEngineTest {
    private val rate = 16_000

    @Test fun bundledFeatureExtractorMatchesPinnedOnnxAsrWheel() {
        val bytes = checkNotNull(GigaAmEngine::class.java.getResourceAsStream("/gigaam_v4.onnx")).use { it.readBytes() }
        assertEquals(44_359, bytes.size)
        assertEquals("0196a5ba14af53db9ed37b8647d2c8f10ecdedaf643c758e30fbd9f1fa84b56f",
            bytes.toByteString().sha256().hex())
    }

    @Test fun shortDictationsUseOnePassIncludingTheLastSample() {
        for (size in listOf(1, rate / 4, rate, 24 * rate)) {
            assertEquals(size, GigaAmEngine.splitAt(ShortBuffer.allocate(size), size))
        }
    }

    @Test fun longDictationSplitsInsideQuietGapInsteadOfCuttingThroughSpeech() {
        val window = ShortArray(24 * rate) { Short.MIN_VALUE }
        window.fill(0, 19 * rate, 19 * rate + rate / 5)
        val cut = GigaAmEngine.splitAt(ShortBuffer.wrap(window), 44 * rate)
        assertTrue(cut in (19 * rate + rate * 8 / 100)..(19 * rate + rate * 12 / 100))
    }

    @Test fun continuousSpeechKeepsWindowsBoundedAndAvoidsASubsecondTail() {
        val samples = ShortBuffer.wrap(ShortArray(24 * rate) { 1234 })
        for (duration in listOf(24 * rate + 1, 48 * rate, 600 * rate)) {
            var remaining = duration
            while (remaining > 24 * rate) {
                val count = GigaAmEngine.splitAt(samples, remaining)
                assertTrue(count in (16 * rate)..(24 * rate))
                remaining -= count
            }
            assertTrue(remaining >= rate)
            assertEquals(remaining, GigaAmEngine.splitAt(samples, remaining))
        }
    }
}
