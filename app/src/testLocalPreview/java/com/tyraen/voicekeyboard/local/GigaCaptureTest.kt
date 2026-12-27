package com.tyraen.voicekeyboard.local

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class GigaCaptureTest {
    private val audio = File("fixture.wav")
    private val rate = 16_000

    private fun TestScope.capture(
        enabled: Boolean = true,
        progress: (Int?) -> Unit = {},
        decode: suspend (Int) -> Unit = {}
    ): GigaCapture = GigaCapture(
        this, enabled, { 2000L }, progress,
        recognize = { _, offset, _ ->
            decode(offset)
            GigaSegments.Piece(offset, offset + 20 * rate, byteArrayOf(), "part")
        },
        finish = { _, _, _ -> error("Only the queue may request a final result") }
    )

    @Test fun noInferenceBeforeTwentyFiveSecondsOrWithSettingOff() = runTest {
        val short = capture { fail("unexpected inference") }
        val off = capture(enabled = false) { fail("disabled") }
        short.progress(audio, 25L * rate - 1)
        off.progress(audio, 60L * rate)
        runCurrent()
        for (c in listOf(short, off)) {
            c.stop()
            assertTrue(c.completed().isEmpty())
            assertEquals(0, c.readySamples)
        }
    }

    @Test fun delayedWorkerCatchesUpWithoutRepeatingBlocksOrSkippingSamples() = runTest {
        val gate = CompletableDeferred<Unit>()
        val starts = mutableListOf<Int>()
        val shown = mutableListOf<Int?>()
        val c = capture(progress = { shown.add(it) }) {
            starts.add(it)
            gate.await()
        }
        c.progress(audio, 25L * rate)
        runCurrent()
        for (second in 26..76) c.progress(audio, second.toLong() * rate)
        gate.complete(Unit)
        runCurrent()
        c.stop()
        c.progress(audio, 200L * rate)
        assertEquals(3, c.completed().size)
        assertEquals(listOf(0, 20 * rate, 40 * rate), starts)
        assertEquals(listOf(0, 20 * rate, 40 * rate, 60 * rate, null), shown)
        assertEquals(60 * rate, c.readySamples)
        assertEquals(2000L, c.stoppedAt)
    }

    @Test fun stopDuringInferenceWaitsOnceAndDoesNotInflateTheReadyCounter() = runTest {
        val gate = CompletableDeferred<Unit>()
        val shown = mutableListOf<Int?>()
        val c = capture(progress = { shown.add(it) }) { gate.await() }
        c.progress(audio, 60L * rate)
        runCurrent()
        c.stop()
        val finish = async { c.completed() }
        runCurrent()
        assertFalse(finish.isCompleted)
        gate.complete(Unit)
        assertEquals(1, finish.await().size)
        c.stop()
        assertEquals(0, c.readySamples)
        assertEquals(listOf(0, null), shown)
    }

    @Test fun failureOnlyDiscardsUnfinishedWorkAndCannotCancelTheParent() = runTest {
        for (cause in listOf(java.io.IOException(), CancellationException(), UnsatisfiedLinkError())) {
            val c = capture { if (it > 0) throw cause }
            c.progress(audio, 60L * rate)
            runCurrent()
            c.stop()
            assertEquals(20 * rate, c.completed().single().end)
        }
    }

    @Test fun cancelAbortsOnlyThisWorker() = runTest {
        val gate = CompletableDeferred<Unit>()
        var aborted = false
        val first = capture { try { gate.await() } finally { aborted = true } }
        first.progress(audio, 30L * rate)
        runCurrent()
        first.cancel()
        val second = capture()
        second.progress(audio, 30L * rate)
        runCurrent()
        second.stop()
        assertTrue(aborted)
        assertTrue(first.completed().isEmpty())
        assertEquals(1, second.completed().size)
    }
}
