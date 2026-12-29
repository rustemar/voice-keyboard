package com.tyraen.voicekeyboard.local

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.tyraen.voicekeyboard.feature.audio.PcmUploadSource
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.ShortBuffer
import java.security.MessageDigest

/** Own one segmented recognizer at a time, including cancellation and idle cleanup. */
object GigaAmEngine {
    private const val RATE = PcmUploadSource.SAMPLE_RATE
    private const val LIMIT = GigaSegments.LIMIT
    private const val BLANK = 1024
    private const val ENCODED = 768
    private const val HIDDEN = 320
    private const val MAX_SYMBOLS = 10
    // Unmodified feature extractor in the onnx-asr 0.13.0 wheel. See third_party/gigaam.txt.
    private const val FEATURES_SHA256 = "0196a5ba14af53db9ed37b8647d2c8f10ecdedaf643c758e30fbd9f1fa84b56f"
    private val lock = Mutex()
    private val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var idle: Job? = null
    private var cached: Decoder? = null

    internal interface Decoder : AutoCloseable {
        val directory: File
        fun segment(samples: FloatBuffer, options: OrtSession.RunOptions, checkActive: () -> Unit): String
    }

    internal suspend fun transcribe(
        model: File, audio: File, ready: List<GigaSegments.Piece>, engine: Engine
    ): String = runModel(model, engine) { session, options, checkActive ->
        val source = PcmUploadSource.read(audio)
        require(source.sampleCount <= OnDeviceSpeech.MAX_SECONDS * RATE)
        GigaSegments.finish(source, ready, checkActive, nano = engine == Engine.NANO) {
            session.segment(it, options, checkActive)
        }
    }

    internal suspend fun next(
        model: File, audio: File, offset: Int, available: Int, engine: Engine
    ): GigaSegments.Piece = runModel(model, engine) { session, options, checkActive ->
        GigaSegments.next(audio, offset, available) { session.segment(it, options, checkActive) }
    }

    private suspend fun <T> runModel(
        model: File, engine: Engine, run: (Decoder, OrtSession.RunOptions, () -> Unit) -> T
    ): T = withContext(Dispatchers.Default) {
        lock.withLock {
            val directory = model.absoluteFile
            require(directory.isDirectory)
            idle?.cancel()
            try {
                if (cached?.directory != directory) {
                    unload()
                    cached = when (engine) {
                        Engine.GIGA -> Sessions(directory)
                        Engine.MULTI -> MultiDecoder(directory)
                        Engine.NANO -> NanoDecoder(directory) { ensureActive() }
                        else -> error("Unsupported segmented recognizer")
                    }
                }
                ensureActive()
                val sessions = checkNotNull(cached)
                // Cancellation can arrive on the UI thread during a blocking encoder call.
                // Keep the mutex until ORT returns. Never terminate a closed or reused handle.
                suspendCancellableCoroutine<T> { continuation ->
                    val options = OrtSession.RunOptions()
                    var running = true
                    continuation.invokeOnCancellation {
                        synchronized(options) {
                            if (running) runCatching { options.setTerminate(true) }
                        }
                    }
                    val result = runCatching {
                        run(sessions, options) { continuation.context.ensureActive() }
                    }
                    synchronized(options) {
                        running = false
                        options.close()
                    }
                    continuation.resumeWith(result)
                }
            } finally {
                if (cached != null) {
                    idle = cleanup.launch {
                        delay(30_000)
                        lock.withLock { unload() }
                    }
                }
            }
        }
    }

    suspend fun release(model: File? = null) = withContext(Dispatchers.Default) {
        lock.withLock {
            if (model == null || cached?.directory == model.absoluteFile) {
                idle?.cancel()
                unload()
            }
        }
    }

    private fun unload() {
        val old = cached
        cached = null
        old?.close()
    }

    /** Prefer the quietest 160 ms in the last eight seconds. Leave at least one second for the tail. */
    internal fun splitAt(samples: ShortBuffer, remaining: Int): Int {
        if (remaining <= LIMIT) return remaining
        val window = RATE * 160 / 1000
        val latest = minOf(LIMIT - window / 2, remaining - RATE)
        var cut = latest
        var best = Long.MAX_VALUE
        for (center in latest downTo 16 * RATE step RATE / 50) {
            var power = 0L
            for (i in center - window / 2 until center + window / 2) {
                val value = samples[i].toLong()
                power += value * value
            }
            if (power < best) {
                cut = center
                best = power
                if (power == 0L) break
            }
        }
        return cut
    }

    private class Sessions(override val directory: File) : Decoder {
        private val env = OrtEnvironment.getEnvironment()
        private val sessions = mutableListOf<OrtSession>()
        private val pieces = File(directory, "vocab.txt").readLines().mapIndexed { id, line ->
            check(line.substringAfterLast(' ').toInt() == id)
            line.substringBeforeLast(' ').replace('▁', ' ')
        }
        private val features: OrtSession
        private val encoder: OrtSession
        private val decoder: OrtSession
        private val joint: OrtSession

        init {
            check(pieces.size == BLANK + 1 && pieces.last() == "<blk>")
            try {
                features = session { opts ->
                    val graph = checkNotNull(GigaAmEngine::class.java.getResourceAsStream("/gigaam_v4.onnx"))
                        .use { it.readBytes() }
                    val digest = MessageDigest.getInstance("SHA-256").digest(graph)
                        .joinToString("") { "%02x".format(it.toInt() and 0xff) }
                    check(digest == FEATURES_SHA256) { "Unexpected GigaAM feature extractor" }
                    env.createSession(graph, opts)
                }
                decoder = session { env.createSession(File(directory, "decoder.onnx").path, it) }
                joint = session { env.createSession(File(directory, "joint.onnx").path, it) }
                // Load the large encoder by path so the weights never occupy the JVM heap.
                encoder = session(Runtime.getRuntime().availableProcessors().coerceIn(1, 4)) {
                    env.createSession(File(directory, "encoder.int8.onnx").path, it)
                }
            } catch (error: Throwable) {
                close()
                throw error
            }
        }

        private fun session(threads: Int = 1, create: (OrtSession.SessionOptions) -> OrtSession): OrtSession =
            OrtSession.SessionOptions().use { options ->
                // Extended optimizations can introduce fused operators outside the pinned CPU profile.
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
                options.setIntraOpNumThreads(threads)
                options.setInterOpNumThreads(1)
                options.setMemoryPatternOptimization(false)
                options.setCPUArenaAllocator(false)
                options.addConfigEntry("session.intra_op.allow_spinning", "0")
                create(options).also { sessions += it }
            }

        override fun close() {
            sessions.asReversed().forEach { runCatching { it.close() } }
            sessions.clear()
        }

        override fun segment(samples: FloatBuffer, options: OrtSession.RunOptions, checkActive: () -> Unit): String {
            val count = samples.remaining().toLong()
            OnnxTensor.createTensor(env, samples, longArrayOf(1, count)).use { signal ->
                OnnxTensor.createTensor(env, longArrayOf(count)).use { length ->
                    val inputs = mapOf("waveforms" to signal, "waveforms_lens" to length)
                    features.run(inputs, options).use { mel ->
                        val batch = mapOf("audio_signal" to mel.tensor("features"), "length" to mel.tensor("features_lens"))
                        checkActive()
                        encoder.run(batch, options).use { output ->
                            val frames = output.tensor("encoded_len").intBuffer[0]
                            val encoded = output.tensor("encoded").floatBuffer
                            return decode(encoded, frames, options, checkActive)
                        }
                    }
                }
            }
        }

        /** Each blank advances audio by one frame, each emitted token advances the predictor. */
        private fun decode(encoded: FloatBuffer, frames: Int, options: OrtSession.RunOptions, checkActive: () -> Unit): String {
            val stride = encoded.remaining() / ENCODED
            require(frames in 1..stride)
            val text = StringBuilder()
            val frame = directFloats(ENCODED)
            val prediction = directFloats(HIDDEN)
            val scores = directFloats(BLANK + 1)
            val h = directFloats(HIDDEN)
            val c = directFloats(HIDDEN)
            val symbol = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder()).asLongBuffer()
            val stateShape = longArrayOf(1, 1, HIDDEN.toLong())
            // The input buffers are shared with ORT. Only the predictor needs fresh outputs
            // because its h/c inputs and outputs must never alias.
            Tensors(env).use { tensors ->
                val predictorInputs = mapOf(
                    "x" to tensors.token(symbol),
                    "h.1" to tensors.floats(h, stateShape),
                    "c.1" to tensors.floats(c, stateShape)
                )
                val jointInputs = mapOf(
                    "enc" to tensors.floats(frame, longArrayOf(1, ENCODED.toLong(), 1)),
                    "dec" to tensors.floats(prediction, longArrayOf(1, HIDDEN.toLong(), 1))
                )
                val jointOutputs = mapOf("joint" to tensors.floats(scores, longArrayOf(1, 1, 1, BLANK + 1L)))
                fun predict(token: Int) {
                    symbol.put(0, token.toLong())
                    decoder.run(predictorInputs, options).use { next ->
                        h.duplicate().put(next.tensor("h").floatBuffer)
                        c.duplicate().put(next.tensor("c").floatBuffer)
                        prediction.duplicate().put(next.tensor("dec").floatBuffer)
                    }
                }
                predict(BLANK)
                for (time in 0 until frames) {
                    checkActive()
                    for (channel in 0 until ENCODED) frame.put(channel, encoded[channel * stride + time])
                    for (emission in 0 until MAX_SYMBOLS) {
                        joint.run(jointInputs, emptySet(), jointOutputs, options).close()
                        var token = 0
                        for (i in 1..BLANK) if (scores[i] > scores[token]) token = i
                        if (token == BLANK) break
                        if (token != 0) text.append(pieces[token])
                        predict(token)
                    }
                }
            }
            return text.toString()
        }

        private fun OrtSession.Result.tensor(name: String) = get(name).get() as OnnxTensor

        private fun directFloats(count: Int): FloatBuffer =
            ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

        private class Tensors(private val env: OrtEnvironment) : AutoCloseable {
            private val owned = mutableListOf<OnnxTensor>()

            fun floats(buffer: FloatBuffer, shape: LongArray) =
                OnnxTensor.createTensor(env, buffer, shape).also { owned += it }

            fun token(buffer: LongBuffer) =
                OnnxTensor.createTensor(env, buffer, longArrayOf(1, 1)).also { owned += it }

            override fun close() = owned.forEach { it.close() }
        }
    }
}
