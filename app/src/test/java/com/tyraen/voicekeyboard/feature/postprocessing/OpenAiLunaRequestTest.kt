package com.tyraen.voicekeyboard.feature.postprocessing

import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class OpenAiLunaRequestTest {
    private val direct = PostProcessingPreferences(
        provider = PostProcessingPreferences.PROVIDER_OPENAI,
        apiKey = "test-key",
        temperature = 0.75f
    )
    private val requests = mutableListOf<JSONObject>()
    private val client = PostProcessingClient(OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        requests += JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
        Response.Builder()
            .request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body("""{"choices":[{"message":{"content":"OK"}}]}""".toResponseBody("application/json".toMediaType()))
            .build()
    }.build())

    @Test fun `credential check and dictation use Luna without reasoning and keep the configured temperature`() = runBlocking {
        client.validateCredentials(direct).getOrThrow()
        client.process(PromptParts("Proofread", "hello"), direct).getOrThrow()
        assertEquals(2, requests.size)
        requests.forEach {
            assertEquals("gpt-6-luna", it.getString("model"))
            assertEquals("none", it.getString("reasoning_effort"))
            assertEquals(0.75, it.getDouble("temperature"), 0.0)
        }
    }

    @Test fun `reasoning setting follows the request model and host`() = runBlocking {
        val prompt = PromptParts("Proofread", "hello")
        client.process(prompt, direct, direct.resolvedTranslateModel()).getOrThrow()
        client.process(prompt, direct.copy(endpoint = "https://proxy.example/v1", model = "gpt-6-luna")).getOrThrow()
        assertEquals(listOf("gpt-4o", "gpt-6-luna"), requests.map { it.getString("model") })
        requests.forEach { assertFalse(it.has("reasoning_effort")) }
    }
}
