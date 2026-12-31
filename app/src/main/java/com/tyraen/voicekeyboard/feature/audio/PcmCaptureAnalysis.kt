package com.tyraen.voicekeyboard.feature.audio

import com.tyraen.voicekeyboard.core.logging.DiagnosticLog
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** A slow detector must never block microphone reads or writes of the user's recording. */
internal class PcmCaptureAnalysis(
    private val onPcm: (ShortArray, Int, Long) -> Unit,
    private val onClosed: () -> Unit,
    // AudioRecord may return many small frames while both models warm up. Bound
    // both the PCM (8 seconds at 16 kHz) and the number of frame objects.
    capacity: Int = 2048,
    private val sampleLimit: Int = 8 * PcmUploadSource.SAMPLE_RATE
) {
    private data class Frame(val samples: ShortArray, val atMs: Long)
    private val frames = ArrayBlockingQueue<Frame>(capacity)
    private val queuedSamples = AtomicInteger()
    private val closed = AtomicBoolean(false)
    private val worker = Thread({ run() }, "PcmSpeechAnalysis").apply {
        isDaemon = true
        start()
    }

    fun offer(samples: ShortArray, count: Int, atMs: Long) {
        require(count in 0..samples.size)
        if (closed.get() || count == 0) return
        if (queuedSamples.addAndGet(count) > sampleLimit ||
            !frames.offer(Frame(samples.copyOf(count), atMs))) {
            if (closed.compareAndSet(false, true)) {
                DiagnosticLog.record("Capture", "PCM analysis disabled: backlog limit reached")
                frames.clear()
                worker.interrupt()
            }
        }
    }

    /** Does not join an in-flight model call. Its owner closes only after that call returns. */
    fun close() {
        if (closed.compareAndSet(false, true)) {
            frames.clear()
            worker.interrupt()
        }
    }

    private fun run() {
        try {
            while (!closed.get()) {
                val frame = try {
                    frames.take()
                } catch (_: InterruptedException) {
                    if (closed.get()) break else continue
                }
                if (closed.get()) break
                queuedSamples.addAndGet(-frame.samples.size)
                try {
                    onPcm(frame.samples, frame.samples.size, frame.atMs)
                } catch (error: LinkageError) {
                    // A missing or incompatible native runtime must leave manual capture usable.
                    disableAfterFailure(error)
                    break
                } catch (error: Exception) {
                    disableAfterFailure(error)
                    break
                }
            }
        } finally {
            closed.set(true)
            frames.clear()
            try {
                onClosed()
            } catch (error: LinkageError) {
                DiagnosticLog.recordFailure("Capture", "PCM analysis cleanup failed", error)
            } catch (error: Exception) {
                DiagnosticLog.recordFailure("Capture", "PCM analysis cleanup failed", error)
            }
        }
    }

    private fun disableAfterFailure(error: Throwable) {
        if (closed.compareAndSet(false, true)) {
            DiagnosticLog.recordFailure("Capture", "PCM analysis disabled", error)
        }
    }
}
