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

/** Parakeet TDT v3 recognizes all its languages with one head. */
internal object ParakeetEngine {
    private const val ENCODED = 1024
    private const val HIDDEN = 640

    private val lock = Mutex()
    private val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var idle: Job? = null
    private var cached: Sessions? = null

    suspend fun transcribe(model: File, audio: File): String = withContext(Dispatchers.Default) {
        lock.withLock {
            val directory = model.absoluteFile
            require(directory.isDirectory)
            val source = PcmUploadSource.read(audio)
            require(source.sampleCount <= OnDeviceSpeech.MAX_SECONDS * PcmUploadSource.SAMPLE_RATE)
            idle?.cancel()
            try {
                if (cached?.directory != directory) {
                    unload()
                    cached = Sessions(directory) { ensureActive() }
                }
                ensureActive()
                val sessions = checkNotNull(cached)
                suspendCancellableCoroutine<String> { continuation ->
                    val options = OrtSession.RunOptions()
                    var running = true
                    continuation.invokeOnCancellation {
                        synchronized(options) {
                            if (running) runCatching { options.setTerminate(true) }
                        }
                    }
                    val result = runCatching {
                        val checkActive = { continuation.context.ensureActive() }
                        GigaSegments.finish(source, emptyList(), checkActive) {
                            sessions.segment(it, options, checkActive)
                        }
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

    suspend fun release() = withContext(Dispatchers.Default) {
        lock.withLock {
            idle?.cancel()
            unload()
        }
    }

    private fun unload() {
        val old = cached
        cached = null
        old?.close()
    }

    private class Sessions(val directory: File, checkActive: () -> Unit) : AutoCloseable {
        private val env = OrtEnvironment.getEnvironment()
        private val sessions = NemoSessions(directory)
        private val pieces = File(directory, "tokens.txt").readLines().mapIndexed { i, line ->
            ParakeetTdt.piece(line, i)
        }
        private val features: OrtSession
        private val encoder: OrtSession
        private val decoder: OrtSession
        private val joiner: OrtSession

        init {
            check(pieces.size == ParakeetTdt.BLANK + 1)
            try {
                features = sessions.features()
                checkActive()
                decoder = sessions.open("decoder.int8.onnx")
                joiner = sessions.open("joiner.int8.onnx")
                checkActive()
                encoder = sessions.open("encoder.int8.onnx", encoder = true)
            } catch (error: Throwable) {
                close()
                throw error
            }
        }

        override fun close() = sessions.close()

        fun segment(samples: FloatBuffer, options: OrtSession.RunOptions, checkActive: () -> Unit): String {
            val count = samples.remaining().toLong()
            OnnxTensor.createTensor(env, samples, longArrayOf(1, count)).use { signal ->
                OnnxTensor.createTensor(env, longArrayOf(count)).use { length ->
                    features.run(mapOf("waveforms" to signal, "waveforms_lens" to length), options).use { mel ->
                        val batch = mapOf("audio_signal" to mel.tensor("features"), "length" to mel.tensor("features_lens"))
                        checkActive()
                        encoder.run(batch, options).use { output ->
                            val frames = output.tensor("encoded_lengths").longBuffer[0].toInt()
                            return decode(output.tensor("outputs").floatBuffer, frames, options, checkActive)
                        }
                    }
                }
            }
        }

        private fun decode(encoded: FloatBuffer, frames: Int, options: OrtSession.RunOptions, checkActive: () -> Unit): String {
            val stride = encoded.remaining() / ENCODED
            require(frames in 1..stride)
            val frame = directFloats(ENCODED)
            val prediction = directFloats(HIDDEN)
            val scores = directFloats(ParakeetTdt.SCORES)
            val h = directFloats(2 * HIDDEN)
            val c = directFloats(2 * HIDDEN)
            val symbol = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).asIntBuffer()
            val stateShape = longArrayOf(2, 1, HIDDEN.toLong())
            // Pin the 8198 scores. Keep the two recurrent inputs separate from their outputs.
            val owned = mutableListOf<OnnxTensor>()
            fun own(tensor: OnnxTensor) = tensor.also { owned += it }
            fun floats(buffer: FloatBuffer, shape: LongArray) = own(OnnxTensor.createTensor(env, buffer, shape))
            try {
                val predictorInputs = mapOf(
                    "targets" to own(OnnxTensor.createTensor(env, symbol, longArrayOf(1, 1))),
                    "target_length" to own(OnnxTensor.createTensor(env, intArrayOf(1))),
                    "states.1" to floats(h, stateShape),
                    "onnx::Slice_3" to floats(c, stateShape)
                )
                val jointInputs = mapOf(
                    "encoder_outputs" to floats(frame, longArrayOf(1, ENCODED.toLong(), 1)),
                    "decoder_outputs" to floats(prediction, longArrayOf(1, HIDDEN.toLong(), 1))
                )
                val jointOutputs = mapOf("outputs" to floats(scores, longArrayOf(1, 1, 1, ParakeetTdt.SCORES.toLong())))
                var lastFrame = -1
                return ParakeetTdt.decode(frames, pieces, predict = { token ->
                    checkActive()
                    symbol.put(0, token)
                    decoder.run(predictorInputs, options).use { next ->
                        h.duplicate().put(next.tensor("states").floatBuffer)
                        c.duplicate().put(next.tensor("162").floatBuffer)
                        prediction.duplicate().put(next.tensor("outputs").floatBuffer)
                    }
                }, join = { time, row ->
                    checkActive()
                    if (time != lastFrame) {
                        for (channel in 0 until ENCODED) frame.put(channel, encoded[channel * stride + time])
                        lastFrame = time
                    }
                    joiner.run(jointInputs, emptySet(), jointOutputs, options).close()
                    scores.duplicate().get(row)
                })
            } finally {
                owned.forEach { it.close() }
            }
        }

        private fun OrtSession.Result.tensor(name: String) = get(name).get() as OnnxTensor

        private fun directFloats(count: Int): FloatBuffer =
            ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    }
}
