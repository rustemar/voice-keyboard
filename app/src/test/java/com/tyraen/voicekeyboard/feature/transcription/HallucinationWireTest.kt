package com.tyraen.voicekeyboard.feature.transcription

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HallucinationWireTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun `multipart plain text honors the recording evidence`() =
        checkResponses(::WhisperApiClient, "/v1/audio/transcriptions", "text/plain") { it }

    @Test fun `multipart JSON honors the recording evidence after extracting the transcript`() =
        checkResponses(::WhisperApiClient, "/v1/audio/transcriptions", "application/json") {
            JSONObject().put("text", it).toString()
        }

    @Test fun `chat audio honors the recording evidence after extracting the transcript`() =
        checkResponses(::ChatCompletionsSpeechClient, "/v1/chat/completions", "application/json") {
            """{"choices":[{"finish_reason":"stop","message":{"content":${JSONObject.quote(it)}}}]}"""
        }

    private fun checkResponses(
        createClient: (OkHttpClient) -> SpeechToTextClient,
        path: String,
        contentType: String,
        responseBody: (String) -> String
    ): Unit = runBlocking {
        val audio = files.newFile("dictation.wav").apply { writeBytes(SilentWavGenerator.generate()) }
        MockWebServer().use { server ->
            server.start()
            val http = OkHttpClient()
            try {
                val client = createClient(http)
                val config = TranscriptionConfig("test-key", server.url(path).toString(), "audio-model", "", "")
                val quiet = config.copy(quietRecording = true)
                fun respond(text: String) {
                    server.enqueue(MockResponse().setHeader("Content-Type", "$contentType; charset=utf-8")
                        .setBody(responseBody(text)))
                }
                suspend fun checkText(requestConfig: TranscriptionConfig, text: String, expected: String) {
                    respond(text)
                    assertEquals("$path, quiet=${requestConfig.quietRecording}, input=$text", expected,
                        client.transcribe(audio, requestConfig).getOrThrow())
                }

                val fema = "For more information, visit www.fema.org."
                for (text in listOf(fema, "ご視聴ありがとうございました。")) {
                    checkText(config, text, text)
                    checkText(quiet, text, "")
                }
                val ordinary = "I found the document on www.fema.org yesterday."
                checkText(config, ordinary, ordinary)
                checkText(quiet, ordinary, ordinary)

                respond(fema)
                client.validateCredentials(quiet, files.root).getOrThrow()
            } finally {
                http.connectionPool.evictAll()
                http.dispatcher.executorService.shutdown()
            }
        }
    }
}
