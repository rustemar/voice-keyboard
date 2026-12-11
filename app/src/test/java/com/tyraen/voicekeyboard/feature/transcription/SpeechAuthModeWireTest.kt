package com.tyraen.voicekeyboard.feature.transcription

import com.tyraen.voicekeyboard.core.config.SpeechAuthMode
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SpeechAuthModeWireTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun `validation and dictation omit Authorization only for explicit keyless mode in both dialects`() = runBlocking {
        val audio = files.newFile("dictation.wav").apply { writeBytes(SilentWavGenerator.generate()) }
        MockWebServer().use { server ->
            val http = OkHttpClient()
            val clients = listOf(
                "/v1/audio/transcriptions" to WhisperApiClient(http),
                "/v1/chat/completions" to ChatCompletionsSpeechClient(http)
            )
            for ((path, client) in clients) {
                val response = if (path.endsWith("transcriptions")) "test words" else
                    """{"choices":[{"finish_reason":"stop","message":{"content":"test words"}}]}"""
                for (mode in SpeechAuthMode.entries) {
                    val config = TranscriptionConfig("existing-key", server.url(path).toString(), "model", "", "", authMode = mode)
                    server.enqueue(MockResponse().setBody(response))
                    server.enqueue(MockResponse().setBody(response))
                    client.validateCredentials(config, files.root).getOrThrow()
                    client.transcribe(audio, config).getOrThrow()
                    repeat(2) {
                        val request = server.takeRequest()
                        assertEquals(path, request.path)
                        assertEquals(if (mode == SpeechAuthMode.API_KEY) "Bearer existing-key" else null,
                            request.getHeader("Authorization"))
                    }
                }
            }
        }
    }

    @Test fun `blank key and keyless on known cloud fail before HTTP`() = runBlocking {
        val audio = files.newFile("dictation.wav").apply { writeBytes(SilentWavGenerator.generate()) }
        val http = OkHttpClient.Builder().addInterceptor { throw AssertionError("Unexpected HTTP request") }.build()
        for (client in listOf(WhisperApiClient(http), ChatCompletionsSpeechClient(http))) {
            for (host in listOf("api.groq.com", "api.openai.com", "api.mistral.ai", "openrouter.ai", "eu.openrouter.ai.")) {
                val base = TranscriptionConfig("", "https://$host/v1/audio/transcriptions", "model", "", "")
                for (config in listOf(base, base.copy(apiKey = "old", authMode = SpeechAuthMode.NONE))) {
                    assertTrue(client.validateCredentials(config, files.root).isFailure)
                    assertTrue(client.transcribe(audio, config).isFailure)
                }
            }
        }
    }
}
