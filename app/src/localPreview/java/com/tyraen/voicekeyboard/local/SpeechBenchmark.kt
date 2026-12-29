package com.tyraen.voicekeyboard.local

import android.content.Context
import com.tyraen.voicekeyboard.feature.audio.MicrophoneGate
import com.tyraen.voicekeyboard.feature.audio.PcmUploadSource
import com.tyraen.voicekeyboard.local.LocalModels.Model
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A fixed workload, independent of the selected route, capture queue and dictation statistics. */
internal object SpeechBenchmark {
    private const val TIMEOUT_MS = 60_000L
    private val active = AtomicReference<Job?>()

    // Only offer the built-in speed test when the APK contains the matching recording.
    private val clips = setOf("ar", "be", "el", "es", "fa", "fi", "fr", "hi", "ja", "ko", "pl", "ru", "tr", "zh")

    fun supports(model: Model) = LanguagePlan.benchmarkCode(model) in clips

    enum class Rating { EXCELLENT, FAST, FAIR, SLOW }

    data class Result(val durationMs: Long, val coldMs: Long, val repeatMs: Long) {
        val speed: Double get() = durationMs.toDouble() / repeatMs
        val rating: Rating get() = when {
            speed >= 20 -> Rating.EXCELLENT
            speed >= 10 -> Rating.FAST
            speed >= 1 -> Rating.FAIR
            else -> Rating.SLOW
        }
    }

    suspend fun measure(
        durationMs: Long, recognize: suspend (cold: Boolean) -> LocalRecognition.Transcript
    ): Result {
        require(durationMs > 0)
        suspend fun pass(cold: Boolean): Long {
            currentCoroutineContext().ensureActive()
            val transcript = recognize(cold)
            check(transcript.text.isNotBlank() && transcript.elapsedMs > 0)
            return transcript.elapsedMs
        }
        val cold = pass(true)
        val first = pass(false)
        // Avoid two more long runs on slower phones. A cold load alone can be misleading.
        val repeat = if (first * 2 >= durationMs) first
            else listOf(first, pass(false), pass(false)).sorted()[1]
        return Result(durationMs, cold, repeat)
    }

    fun interruptForDictation() {
        active.get()?.cancel()
    }

    /** Null denotes a timeout. Cancellation must never replace a previous successful result. */
    suspend fun run(context: Context, model: Model): Result? = withContext(Dispatchers.IO) {
        require(supports(model))
        val job = currentCoroutineContext().job
        check(active.compareAndSet(null, job))
        try {
            withTimeoutOrNull(TIMEOUT_MS) {
                val file = File.createTempFile("speed-", ".wav", context.cacheDir)
                try {
                    val code = LanguagePlan.benchmarkCode(model)
                    BenchmarkClip.write(context.assets, code, file)
                    val duration = PcmUploadSource.read(file).durationUs / 1000
                    val language = LanguagePlan.route(model, code)
                    measure(duration) { cold ->
                        check(!MicrophoneGate.shared.isBusy)
                        LocalRecognition.run(context, model, file, language, duration, coldStart = cold)
                    }
                } finally {
                    file.delete()
                }
            }
        } finally {
            active.compareAndSet(job, null)
        }
    }

    // Change the namespace with the test clip or protocol. A model revision gets a fresh score.
    private fun scores(context: Context) =
        context.getSharedPreferences("speech_benchmark_v1", Context.MODE_PRIVATE)

    fun save(context: Context, model: Model, result: Result?) {
        val key = model.storageKey
        val editor = scores(context).edit()
        if (result == null) {
            editor.remove("$key.duration").remove("$key.cold").remove("$key.repeat")
        } else {
            editor.putLong("$key.duration", result.durationMs)
                .putLong("$key.cold", result.coldMs)
                .putLong("$key.repeat", result.repeatMs)
        }
        editor.apply()
    }

    fun saved(context: Context, model: Model): Result? {
        val prefs = scores(context)
        val key = model.storageKey
        val duration = prefs.getLong("$key.duration", 0)
        val cold = prefs.getLong("$key.cold", 0)
        val repeat = prefs.getLong("$key.repeat", 0)
        return if (duration > 0 && cold > 0 && repeat > 0) Result(duration, cold, repeat) else null
    }
}
