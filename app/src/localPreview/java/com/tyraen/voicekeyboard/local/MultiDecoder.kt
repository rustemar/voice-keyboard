package com.tyraen.voicekeyboard.local

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** DimQ1 INT4-v2. Use the export's default language vector, with no streaming caches. */
internal class MultiDecoder(override val directory: File) : GigaAmEngine.Decoder {
    private val env = OrtEnvironment.getEnvironment()
    private val sessions = mutableListOf<OrtSession>()
    private val features: OrtSession
    private val encoder: OrtSession
    private val joint: OrtSession
    private val vocabulary = File(directory, "vocab.txt").readLines().mapIndexed { id, line ->
        check(line.substringAfterLast(' ').toInt() == id)
        line.substringBeforeLast(' ').replace('▁', ' ')
    }

    init {
        check(vocabulary.lastIndex == BLANK && vocabulary.last() == "<blk>")
        try {
            features = open("nemo128.onnx")
            joint = open("decoder_joint-model.onnx")
            encoder = open("encoder-model.onnx", Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    private fun open(name: String, threads: Int = 1): OrtSession =
        OrtSession.SessionOptions().use { options ->
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.NO_OPT)
            options.setSessionLogLevel(ai.onnxruntime.OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR)
            options.setIntraOpNumThreads(threads)
            options.setInterOpNumThreads(1)
            options.setMemoryPatternOptimization(false)
            options.setCPUArenaAllocator(false)
            options.addConfigEntry("session.intra_op.allow_spinning", "0")
            options.addConfigEntry("session.disable_prepacking", "1")
            env.createSession(File(directory, name).path, options).also { sessions += it }
        }

    override fun close() {
        sessions.asReversed().forEach { runCatching { it.close() } }
        sessions.clear()
    }

    override fun segment(samples: FloatBuffer, options: OrtSession.RunOptions, checkActive: () -> Unit): String {
        // Align to 80 ms, as required by the 64-bin feature extractor.
        val count = ((samples.remaining() + 1279) / 1280 * 1280).toLong()
        val padded = directFloats(count.toInt()).apply { put(samples); rewind() }
        OnnxTensor.createTensor(env, padded, longArrayOf(1, count)).use { signal ->
            OnnxTensor.createTensor(env, longArrayOf(count)).use { length ->
                val inputs = mapOf("waveforms" to signal, "waveforms_lens" to length)
                features.run(inputs, setOf("features", "features_lens"), options).use { mel ->
                    val batch = mapOf("audio_signal" to mel.tensor("features"), "length" to mel.tensor("features_lens"))
                    checkActive()
                    // Skip 75 unused key, value and convolution caches on every segment.
                    encoder.run(batch, setOf("outputs", "encoded_lengths"), options).use { output ->
                        return decode(output.tensor("outputs").floatBuffer,
                            output.tensor("encoded_lengths").longBuffer[0].toInt(), options, checkActive)
                    }
                }
            }
        }
    }

    private fun decode(encoded: FloatBuffer, frames: Int, options: OrtSession.RunOptions, checkActive: () -> Unit): String {
        val stride = encoded.remaining() / CHANNELS
        require(frames in 0..stride)
        val frame = directFloats(CHANNELS)
        val target = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).asIntBuffer()
        target.put(0, BLANK)
        val h = directFloats(STATE)
        val c = directFloats(STATE)
        val owned = mutableListOf<OnnxTensor>()
        val inputs = mutableMapOf<String, OnnxTensor>()
        fun input(name: String, tensor: OnnxTensor) {
            owned.add(tensor)
            inputs[name] = tensor
        }
        try {
            input("encoder_outputs", OnnxTensor.createTensor(env, frame, longArrayOf(1, CHANNELS.toLong(), 1)))
            input("targets", OnnxTensor.createTensor(env, target, longArrayOf(1, 1)))
            input("target_length", OnnxTensor.createTensor(env, intArrayOf(1)))
            input("input_states_1", OnnxTensor.createTensor(env, h, longArrayOf(2, 1, 640)))
            input("input_states_2", OnnxTensor.createTensor(env, c, longArrayOf(2, 1, 640)))
            val text = StringBuilder()
            for (time in 0 until frames) {
                checkActive()
                for (i in 0 until CHANNELS) frame.put(i, encoded[i * stride + time])
                for (step in 0 until 3) {
                    val token = joint.run(inputs, options).use { result ->
                        val scores = result.tensor("outputs").floatBuffer
                        var best = 0
                        for (i in 1..BLANK) if (scores[i] > scores[best]) best = i
                        if (best != BLANK) {
                            target.put(0, best)
                            h.clear()
                            h.put(result.tensor("output_states_1").floatBuffer)
                            c.clear()
                            c.put(result.tensor("output_states_2").floatBuffer)
                        }
                        best
                    }
                    if (token == BLANK) break
                    if (token != 0) text.append(vocabulary[token])
                }
            }
            return text.toString()
        } finally {
            owned.forEach { it.close() }
        }
    }

    private fun directFloats(n: Int) = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private fun OrtSession.Result.tensor(name: String) = get(name).get() as OnnxTensor

    private companion object {
        const val STATE = 1280
        const val CHANNELS = 320
        const val BLANK = 4026
    }
}
