package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.local.LocalRecognition.Transcript
import com.tyraen.voicekeyboard.local.SpeechBenchmark.Rating
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class SpeechBenchmarkTest {
    private suspend fun measure(durationMs: Long, vararg times: Long): SpeechBenchmark.Result {
        var calls = 0
        val result = SpeechBenchmark.measure(durationMs) { cold ->
            assertEquals(calls == 0, cold)
            Transcript("speech", times[calls++])
        }
        assertEquals(times.size, calls)
        return result
    }

    @Test fun slowColdStartDoesNotSkipRepeatsAndOnlyWarmTimesCountForMedian() = runTest {
        val result = measure(10_000, 15_000, 900, 200, 400)
        assertEquals(10_000L, result.durationMs)
        assertEquals(15_000L, result.coldMs)
        assertEquals(400L, result.repeatMs)
        assertEquals(25.0, result.speed, 0.0)
    }

    @Test fun firstRepeatAtOrAboveHalfDurationEndsMeasurement() = runTest {
        assertEquals(500L, measure(1_000, 10, 500).repeatMs)
        assertEquals(1_200L, measure(1_000, 10, 1_200).repeatMs)
        assertEquals(600L, measure(1_000, 10, 499, 600, 800).repeatMs)
    }

    @Test fun ratingUsesUnroundedSpeedAndInclusiveThresholds() {
        for ((repeatMs, rating) in listOf(
            500L to Rating.EXCELLENT, 501L to Rating.FAST,
            1_000L to Rating.FAST, 1_001L to Rating.FAIR,
            10_000L to Rating.FAIR, 10_001L to Rating.SLOW
        )) {
            val result = SpeechBenchmark.Result(10_000, 30_000, repeatMs)
            assertEquals(10_000.0 / repeatMs, result.speed, 1e-9)
            assertEquals(rating, result.rating)
        }
    }

    @Test fun invalidDurationIsRejectedBeforeRecognition() = runTest {
        for (duration in listOf(0L, -1L)) {
            val failure = runCatching {
                SpeechBenchmark.measure(duration) { error("unexpected recognition") }
            }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
        }
    }

    @Test fun invalidTranscriptAbortsOnAnyPass() = runTest {
        for (bad in listOf(Transcript("  ", 10), Transcript("speech", 0), Transcript("speech", -1))) {
            for (pass in 1..4) {
                var calls = 0
                val failure = runCatching {
                    SpeechBenchmark.measure(1_000) {
                        if (++calls == pass) bad else Transcript("speech", 10)
                    }
                }.exceptionOrNull()
                assertTrue(failure is IllegalStateException)
                assertEquals(pass, calls)
            }
        }
    }

    @Test fun cancellationAndRecognitionErrorsPropagateWithoutRetry() = runTest {
        for (cause in listOf(CancellationException(), java.io.IOException())) {
            var calls = 0
            val failure = runCatching {
                SpeechBenchmark.measure(1_000) {
                    if (++calls == 2) throw cause
                    Transcript("speech", 10)
                }
            }.exceptionOrNull()
            assertSame(cause, failure)
            assertEquals(2, calls)
        }
    }
}
