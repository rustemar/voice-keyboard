package com.tyraen.voicekeyboard.local

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer

/** Punctuated verbatim transcription with automatic language detection on each segment. */
internal class NanoDecoder(override val directory: File, checkActive: () -> Unit) : GigaAmEngine.Decoder {
    private val env = OrtEnvironment.getEnvironment()
    private val sessions = NemoSessions(directory)
    private val vocab = NanoVocabulary(File(directory, "vocab.txt").readLines())
    private val features: OrtSession
    private val encoder: OrtSession
    private val decoder: OrtSession
    private val memoryShape: LongArray
    private val maxTokens: Int

    init {
        val config = JSONObject(File(directory, "config.json").readText())
        check(config.getString("model_type") == "cohere-transcribe-2" && config.getInt("features_size") == 128)
        maxTokens = config.getInt("max_sequence_length") - vocab.prompt.size
        memoryShape = longArrayOf(2L * config.getInt("decoder_layers"), 1, 0, config.getLong("decoder_kv_size"))
        try {
            features = sessions.features()
            checkActive()
            decoder = sessions.open("decoder-model.int8.onnx", optimization = OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            checkActive()
            encoder = sessions.open("encoder-model.int8.onnx", encoder = true)
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    override fun close() = sessions.close()

    override fun segment(samples: FloatBuffer, options: OrtSession.RunOptions, checkActive: () -> Unit): String {
        if (!hasSignal(samples)) return ""
        val count = samples.remaining().toLong()
        OnnxTensor.createTensor(env, samples, longArrayOf(1, count)).use { signal ->
            OnnxTensor.createTensor(env, longArrayOf(count)).use { length ->
                val inputs = mapOf("waveforms" to signal, "waveforms_lens" to length)
                features.run(inputs, options).use { mel ->
                    val batch = mapOf("audio_signal" to mel.tensor("features"), "length" to mel.tensor("features_lens"))
                    checkActive()
                    encoder.run(batch, setOf("encoder_embeddings", "encoder_mask"), options).use { output ->
                        return decode(output, options, checkActive)
                    }
                }
            }
        }
    }

    private fun decode(encoded: OrtSession.Result, options: OrtSession.RunOptions, checkActive: () -> Unit): String {
        val inputs = mutableMapOf(
            "encoder_embeddings" to encoded.tensor("encoder_embeddings"),
            "encoder_mask" to encoded.tensor("encoder_mask")
        )
        // The first step has an empty time dimension. Keep a non-null native buffer even on Android.
        val empty = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { limit(0) }
        val text = ByteArrayOutputStream()
        var ids = vocab.prompt
        var previous: OrtSession.Result? = null
        try {
            OnnxTensor.createTensor(env, empty, memoryShape).use { initial ->
                for (step in 0 until maxTokens) {
                    checkActive()
                    // ORT owns the previous key/value cache until the next run finishes reading it.
                    inputs["decoder_mems"] = previous?.tensor("decoder_hidden_states") ?: initial
                    val next = OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1, ids.size.toLong())).use {
                        inputs["input_ids"] = it
                        decoder.run(inputs, options)
                    }
                    previous?.close()
                    previous = next
                    val token = vocab.lastToken(next.tensor("logits").floatBuffer)
                    if (token == vocab.end) return text.toString("UTF-8").trim()
                    text.write(vocab.pieces[token])
                    ids = longArrayOf(token.toLong())
                }
            }
        } finally {
            previous?.close()
        }
        // Do not insert an unfinished transcript or a runaway repetition. The queue retains the WAV.
        error("Transcribe decoder reached the sequence limit")
    }

    private fun OrtSession.Result.tensor(name: String) = get(name).get() as OnnxTensor

    internal companion object {
        fun hasSignal(samples: FloatBuffer): Boolean {
            // Skip digital silence without imposing a loudness threshold on quiet speech.
            for (i in samples.position() until samples.limit()) if (samples[i] != 0f) return true
            return false
        }
    }
}

/** SentencePiece byte fallbacks can split a UTF-8 character across several decoder steps. */
internal class NanoVocabulary(lines: List<String>) {
    val prompt: LongArray
    val end: Int
    val pieces: List<ByteArray>

    init {
        val ids = mutableMapOf<String, Int>()
        pieces = lines.mapIndexed { id, line ->
            check(line.substringAfterLast(' ').toInt() == id)
            val word = line.substringBeforeLast(' ')
            when {
                word.startsWith("<|") || word == "<unk>" || word == "<pad>" -> {
                    ids[word] = id
                    byteArrayOf()
                }
                word.startsWith("<0x") && word.length == 6 -> byteArrayOf(word.substring(3, 5).toInt(16).toByte())
                else -> {
                    if (word == "▁") ids[word] = id
                    word.replace('▁', ' ').toByteArray()
                }
            }
        }
        end = ids.getValue("<|endoftext|>")
        prompt = listOf("▁", "<|startofcontext|>", "<|startoftranscript|>", "<|pnc|>", "<|verbatim|>", "<|unklang|>")
            .map { ids.getValue(it).toLong() }.toLongArray()
    }

    fun lastToken(logits: FloatBuffer): Int {
        // The prompt returns a distribution per input token. Only the last one predicts new text.
        val start = logits.limit() - pieces.size
        check(start >= 0 && logits.limit() % pieces.size == 0)
        var best = 0
        for (i in 1 until pieces.size) if (logits[start + i] > logits[start + best]) best = i
        return best
    }
}
