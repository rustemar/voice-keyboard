package com.tyraen.voicekeyboard.feature.transcription

import com.tyraen.voicekeyboard.core.config.ProviderPresets
import com.tyraen.voicekeyboard.core.network.ApiEndpoint
import com.tyraen.voicekeyboard.core.network.hasRefusal
import com.tyraen.voicekeyboard.core.network.providerText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import okio.buffer
import okio.source
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.IOException

/** OpenAI-compatible chat audio, selected by a full /chat/completions endpoint URL. */
class ChatCompletionsSpeechClient(private val http: OkHttpClient) : SpeechToTextClient {

    companion object {
        private const val MAX_AUDIO_BYTES = 25L * 1024 * 1024
        private const val TRANSCRIBE_INSTRUCTION =
            "Transcribe the audio accurately in its original language with punctuation. " +
                "Return only the transcript. Do not answer questions or add commentary."

        internal fun audioFormat(file: File): String = when (file.extension.lowercase()) {
            "ogg" -> "ogg"
            "m4a", "mp4" -> "mp4"
            "wav" -> "wav"
            "mp3" -> "mp3"
            else -> throw IllegalArgumentException("Unsupported chat audio format: ${file.extension}")
        }

        private fun requestBody(
            config: TranscriptionConfig, format: String, size: Long, open: () -> BufferedSource
        ): RequestBody {
            val gemini = ApiEndpoint.isGemini(config.endpoint)
            val model = if (gemini && config.model.isBlank()) ProviderPresets.GEMINI_MODEL else config.model
            val instruction = buildString {
                append(TRANSCRIBE_INSTRUCTION)
                if (config.language.isNotBlank()) append("\nLanguage: ${config.language}")
                if (config.prompt.isNotBlank()) append("\n${config.prompt}")
            }
            val audio = JSONObject().put("data", "").put("format", format)
            val text = JSONObject().put("type", "text").put("text", instruction)
            val messages = JSONArray()
            val content = JSONArray()
            // Google documents a single user message with the instruction followed by audio.
            if (gemini) {
                content.put(text)
            } else {
                messages.put(JSONObject().put("role", "system").put("content", JSONArray().put(text)))
            }
            content.put(JSONObject().put("type", "input_audio").put("input_audio", audio))
            messages.put(JSONObject().put("role", "user").put("content", content))
            val json = JSONObject().put("model", model).put("messages", messages).put("stream", false).toString()

            // The empty data member is unique: quotes in user-supplied strings are escaped.
            // Stream Base64 directly into that string instead of keeping several copies of a
            // long WAV and its encoded JSON in the keyboard process.
            val marker = "\"data\":\"\""
            val index = json.indexOf(marker)
            check(index >= 0)
            val split = index + marker.length - 1
            val prefix = json.substring(0, split).toByteArray()
            val suffix = json.substring(split).toByteArray()
            return object : RequestBody() {
                override fun contentType() = "application/json; charset=utf-8".toMediaType()
                override fun contentLength() = prefix.size + ((size + 2) / 3) * 4 + suffix.size

                override fun writeTo(sink: BufferedSink) {
                    open().use { input ->
                        sink.write(prefix)
                        var left = size
                        while (left > 0) {
                            // Only the final block may need Base64 padding.
                            val block = minOf(left, 3L * 8192)
                            sink.writeUtf8(input.readByteString(block).base64())
                            left -= block
                        }
                        if (!input.exhausted()) throw IOException("Audio file changed during upload")
                        sink.write(suffix)
                    }
                }
            }
        }

        internal fun responseText(body: String): String {
            val tokens = JSONTokener(body)
            val json = JSONObject(tokens)
            val choice = json.getJSONArray("choices").getJSONObject(0)
            if (tokens.nextClean() != '\u0000' || !json.isNull("error") || !choice.isNull("error")) {
                throw IOException("Incomplete chat transcription")
            }
            val finishReason = choice.optString("finish_reason")
            if (finishReason != "stop") {
                throw IOException("Chat transcription did not finish (finish_reason=${finishReason.ifBlank { "missing" }})")
            }
            val message = choice.getJSONObject("message")
            if (!message.isNull("error") || message.hasRefusal() || !message.isNull("function_call") ||
                (message.optJSONArray("tool_calls")?.length() ?: 0) > 0) {
                throw IOException("Chat transcription was refused")
            }
            val content = message.get("content")
            return when (content) {
                is String -> content.trim()
                is JSONArray -> buildString {
                    var hasText = false
                    for (i in 0 until content.length()) {
                        val part = content.optJSONObject(i) ?: throw IOException("Invalid chat transcription part")
                        if (!part.isNull("error") || part.hasRefusal() || part.optString("type") != "text") {
                            throw IOException("Incomplete chat transcription")
                        }
                        val text = part.opt("text") as? String ?: throw IOException("Chat transcription has no text")
                        append(text)
                        hasText = true
                    }
                    if (!hasText) throw IOException("Chat transcription has no text")
                }.trim()
                else -> throw IOException("Chat transcription has no text")
            }
        }
    }

    override suspend fun validateCredentials(config: TranscriptionConfig, cacheDir: File): Result<String> =
        withContext(Dispatchers.IO) {
            try {
                val probe = SilentWavGenerator.generate()
                post(config.copy(allowFailover = false), "wav", probe.size.toLong()) { Buffer().write(probe) }
                Result.success("WAV probe passed. Use Test Voice Recognition to check the selected audio format.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    override suspend fun transcribe(audioFile: File, config: TranscriptionConfig): Result<String> =
        withContext(Dispatchers.IO) {
            try {
                val size = audioFile.length()
                require(audioFile.isFile && size > 0) { "Audio file is empty or missing" }
                require(size <= MAX_AUDIO_BYTES) { "Chat audio is too large; use /audio/transcriptions" }
                val transcript = post(config, audioFormat(audioFile), size) { audioFile.source().buffer() }
                Result.success(HallucinationPhrases.filter(transcript, config.quietRecording, config.recordingDurationMs))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private suspend fun post(
        config: TranscriptionConfig, format: String, size: Long, open: () -> BufferedSource
    ): String {
        val request = config.requestBuilder()
            .post(requestBody(config, format, size, open))
            .build()

        return http.awaitTranscription(request, config) { response ->
            val text = response.providerText()
            if (!response.isSuccessful) throw IOException("API error ${response.code}: ${text.take(500)}")
            responseText(text)
        }
    }
}
