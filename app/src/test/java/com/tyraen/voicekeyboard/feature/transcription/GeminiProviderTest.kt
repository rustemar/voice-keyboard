package com.tyraen.voicekeyboard.feature.transcription

import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences
import com.tyraen.voicekeyboard.core.config.ProviderPresets
import com.tyraen.voicekeyboard.core.config.SpeechAuthMode
import com.tyraen.voicekeyboard.core.network.ApiEndpoint
import com.tyraen.voicekeyboard.feature.postprocessing.PostProcessingClient
import com.tyraen.voicekeyboard.feature.postprocessing.PromptParts
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class GeminiProviderTest {
    private val base = "https://generativelanguage.googleapis.com/v1beta/openai"
    private val endpoint = "$base/chat/completions"
    private val model = "gemini-3.5-flash-lite"
    private val recorded = mutableListOf<JSONObject>()

    private fun http(key: String) = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        assertEquals(endpoint, request.url.toString())
        assertEquals("Bearer $key", request.header("Authorization"))
        val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
        assertFalse(body.contains(key))
        recorded += JSONObject(body)
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body("""{"choices":[{"finish_reason":"stop","message":{"role":"assistant","content":"OK"}}]}""".toResponseBody())
            .build()
    }.build()

    @Test fun `both presets use the Google chat API and a model that accepts audio and text`() {
        val speech = ProviderPresets.speechToText.single { it.name == "Google Gemini" }
        val text = ProviderPresets.postProcessing.single { it.name == speech.name }
        assertEquals(endpoint, speech.endpoint)
        assertEquals(endpoint, text.endpoint)
        assertEquals(model, speech.model)
        assertEquals(model, text.model)
        assertEquals(PostProcessingPreferences.PROVIDER_OPENAI, text.provider)
        assertTrue(ApiEndpoint.usesChatCompletions(speech.endpoint))
        assertFalse(ApiEndpoint.supportsKeylessSpeech(speech.endpoint))
        assertFalse(SpeechAuthMode.NONE.isConfigured(speech.endpoint, ""))
        assertTrue(ApiEndpoint.isGemini("generativelanguage.googleapis.com/v1beta/openai"))
        assertFalse(ApiEndpoint.isGemini("https://generativelanguage.googleapis.com.example/v1beta/openai"))
        assertFalse(ApiEndpoint.isGemini("https://generativelanguage.googleapis.com@other.example/v1beta/openai"))
    }

    @Test fun `pasted Google compatibility base routes audio and text to chat without rewriting proxies`() {
        for (path in listOf(SpeechToTextClient.REQUEST_PATH, PostProcessingPreferences.OPENAI_REQUEST_PATH)) {
            assertEquals(endpoint, ApiEndpoint.complete("$base/", path))
            assertEquals(endpoint, ApiEndpoint.complete(endpoint, path))
            val proxy = "https://private.example/v1beta/openai"
            assertEquals(proxy, ApiEndpoint.complete(proxy, path))
        }
        assertEquals(PostProcessingPreferences.PROVIDER_OPENAI, PostProcessingPreferences.providerFor(base))
    }

    @Test fun `Gemini speech probe and dictation send one user message with instructions and WAV`() = runBlocking {
        val speech = ChatCompletionsSpeechClient(http("speech-test-key"))
        val config = TranscriptionConfig("speech-test-key", endpoint, "", "ru", "Торжок")
        val audio = File.createTempFile("utterance", ".wav").apply { writeBytes(SilentWavGenerator.generate()) }
        try {
            speech.validateCredentials(config, audio.parentFile!!).getOrThrow()
            assertEquals("OK", speech.transcribe(audio, config.copy(model = "custom-model")).getOrThrow())
            assertEquals(listOf(model, "custom-model"), recorded.map { it.getString("model") })
            for (body in recorded) {
                val messages = body.getJSONArray("messages")
                assertEquals(1, messages.length())
                val message = messages.getJSONObject(0)
                assertEquals("user", message.getString("role"))
                val parts = message.getJSONArray("content")
                assertEquals(2, parts.length())
                val instruction = parts.getJSONObject(0)
                assertEquals("text", instruction.getString("type"))
                assertTrue(instruction.getString("text").contains("Language: ru"))
                assertTrue(instruction.getString("text").contains("Торжок"))
                val part = parts.getJSONObject(1)
                assertEquals("input_audio", part.getString("type"))
                val input = part.getJSONObject("input_audio")
                assertEquals("wav", input.getString("format"))
                assertEquals(audio.readBytes().toByteString().base64(), input.getString("data"))
            }
        } finally {
            audio.delete()
        }
    }

    @Test fun `Gemini text and translation use the selected model and the separate text key`() = runBlocking {
        val client = PostProcessingClient(http("text-test-key"))
        val prefs = PostProcessingPreferences(
            provider = PostProcessingPreferences.PROVIDER_OPENAI, apiKey = "text-test-key", endpoint = base
        )
        assertEquals(model, prefs.resolvedTranslateModel())
        assertEquals("manual", prefs.copy(model = "manual").resolvedTranslateModel())
        assertEquals("translation", prefs.copy(translateModel = "translation").resolvedTranslateModel())
        client.validateCredentials(prefs).getOrThrow()
        client.process(PromptParts("Proofread", "hello"), prefs).getOrThrow()
        assertEquals(listOf(model, model), recorded.map { it.getString("model") })
        for (request in recorded) {
            assertFalse(request.has("reasoning_effort"))
            assertFalse(request.toString().contains("input_audio"))
        }
        assertEquals("hello", recorded.last().getJSONArray("messages").getJSONObject(1).getString("content"))
    }
}
