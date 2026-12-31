package com.tyraen.voicekeyboard.feature.postprocessing

import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences
import com.tyraen.voicekeyboard.core.network.awaitResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Exercise the real transport on loopback, including OkHttp's own retry and wait paths. */
class LocalTextRequestTest {
    private val http = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()
    private val text = "CURRENT_ONLY Привет, «мир»!\nعربي"
    private val edited = """{"choices":[{"message":{"content":"Edited."}}]}"""
    private val rejected = """{"error":{"message":"Unsupported parameter","param":"temperature"}}"""
    private val providers = listOf(PostProcessingPreferences.PROVIDER_OPENAI, PostProcessingPreferences.PROVIDER_CLAUDE)

    private fun server() = MockWebServer().apply { start(InetAddress.getByName("127.0.0.1"), 0) }

    private fun preferences(server: MockWebServer, provider: String = providers.first()) = PostProcessingPreferences(
        provider = provider, enabled = false, localConsent = "device-grant", contextEnabled = true,
        endpoint = "http://127.0.0.1:${server.port}/v1", apiKey = "fixture-key", model = "chosen-model",
        promptFix = "MY_INSTRUCTION «исправь»", promptEmoji = "NO_EMOJI", promptShorten = "NO_SHORTEN",
        promptSuffix = "NO_SUFFIX", translateModel = "NO_TRANSLATION", terminalVisible = true
    )

    @Test fun `only the visible instruction and final text reach either dialect even on temperature retry`() = runBlocking {
        for (provider in providers) server().use { server ->
            val prefs = preferences(server, provider)
            val claude = provider == PostProcessingPreferences.PROVIDER_CLAUDE
            val reply = if (claude) """{"content":[{"type":"text","text":"Edited."}]}""" else edited
            server.enqueue(MockResponse().setResponseCode(400).setBody(rejected))
            server.enqueue(MockResponse().setBody(reply))
            assertEquals("Edited.", PostProcessingClient(http) { prefs }.processLocal(text, prefs).getOrThrow())
            assertEquals(2, server.requestCount)
            repeat(2) { index ->
                val request = server.takeRequest()
                assertEquals("POST", request.method)
                assertEquals(if (claude) "/v1/messages" else "/v1/chat/completions", request.path)
                assertEquals(if (claude) null else "Bearer fixture-key", request.getHeader("Authorization"))
                assertEquals(if (claude) "fixture-key" else null, request.getHeader("x-api-key"))
                val data = JSONObject(request.body.readUtf8())
                val fields = mutableSetOf("model", "messages")
                if (claude) fields += listOf("max_tokens", "system")
                if (index == 0) fields += "temperature"
                assertEquals(fields, data.keys().asSequence().toSet())
                assertEquals(prefs.model, data.getString("model"))
                val messages = data.getJSONArray("messages")
                assertEquals(if (claude) 1 else 2, messages.length())
                if (claude) assertEquals(prefs.promptFix, data.getString("system"))
                repeat(messages.length()) { i ->
                    val message = messages.getJSONObject(i)
                    val user = i == messages.length() - 1
                    assertEquals(setOf("role", "content"), message.keys().asSequence().toSet())
                    assertEquals(if (user) "user" else "system", message.getString("role"))
                    assertEquals(if (user) text else prefs.promptFix, message.getString("content"))
                }
            }
        }
    }

    @Test fun `server edits reject unfinished answers before replacement or automatic send`() = runBlocking {
        for (provider in providers) server().use { server ->
            val prefs = preferences(server, provider).copy(enabled = true)
            val client = PostProcessingClient(http)
            val prompt = PromptParts("Edit", text)
            val claude = provider == PostProcessingPreferences.PROVIDER_CLAUDE
            val partial = if (claude) """{"stop_reason":"max_tokens","content":[{"type":"text","text":"Part"}]}"""
                else """{"choices":[{"finish_reason":"length","message":{"content":"Part"}}]}"""
            val full = if (claude) """{"content":[{"type":"text","text":"Done"}]}"""
                else """{"choices":[{"message":{"content":"Done","refusal":""}}]}"""
            server.enqueue(MockResponse().setBody(partial))
            assertTrue(client.process(prompt, prefs).isFailure)
            for (code in listOf(202, 206)) {
                server.enqueue(MockResponse().setResponseCode(code).setBody(full))
                assertTrue(client.process(prompt, prefs).isFailure)
            }
            server.enqueue(MockResponse().setBody(full))
            assertEquals("Done", client.process(prompt, prefs).getOrThrow())
        }
    }

    @Test fun `an absent stale or unreadable local grant makes no request`() = runBlocking {
        server().use { server ->
            val prefs = preferences(server)
            server.enqueue(MockResponse().setBody(edited))
            assertTrue(PostProcessingClient(http).processLocal(text, prefs).isFailure)
            assertTrue(PostProcessingClient(http) { error("Unavailable") }.processLocal(text, prefs).isFailure)
            assertTrue(PostProcessingClient(http) { prefs }.processLocal("  ", prefs).isFailure)
            val legacy = prefs.copy(localConsent = "", enabled = true)
            assertTrue(PostProcessingClient(http) { legacy }.processLocal(text, legacy).isFailure)
            assertTrue(PostProcessingClient(http) { prefs }.processLocal(text, legacy).isFailure)
            for (changed in listOf(legacy, prefs.copy(localConsent = "granted-again"),
                prefs.copy(apiKey = "other"), prefs.copy(provider = providers.last()),
                prefs.copy(endpoint = "${prefs.endpoint}/changed"), prefs.copy(model = "other"),
                prefs.copy(promptFix = "new instruction"))) {
                assertTrue(PostProcessingClient(http) { changed }.processLocal(text, prefs).isFailure)
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `grant must survive the OkHttp dispatcher queue`() = runBlocking {
        server().use { server ->
            val prefs = preferences(server)
            val live = AtomicReference(prefs)
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            server.enqueue(MockResponse().setBody(edited))
            http.dispatcher.maxRequests = 1
            val busy = launch(Dispatchers.IO) {
                val request = Request.Builder().url(server.url("/busy")).build()
                http.newCall(request).awaitResponse {}
            }
            try {
                assertNotNull(server.takeRequest(4, TimeUnit.SECONDS))
                val waiting = async(Dispatchers.Default) { PostProcessingClient(http) { live.get() }.processLocal(text, prefs) }
                withTimeout(4_000) { while (http.dispatcher.queuedCallsCount() == 0) delay(5) }
                live.set(prefs.copy(localConsent = ""))
                busy.cancelAndJoin()
                assertTrue(waiting.await().isFailure)
                assertEquals(1, server.requestCount) // Only the unrelated GET.
            } finally {
                busy.cancelAndJoin()
            }
        }
    }

    @Test fun `revocation during connection setup prevents the first POST`() = runBlocking {
        server().use { server ->
            val prefs = preferences(server)
            val live = AtomicReference(prefs)
            server.enqueue(MockResponse().setBody(edited))
            val slow = http.newBuilder().addNetworkInterceptor { chain ->
                live.set(prefs.copy(localConsent = ""))
                chain.proceed(chain.request())
            }.build()
            assertTrue(PostProcessingClient(slow) { live.get() }.processLocal(text, prefs).isFailure)
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `a revoked grant rejects late replies and blocks the temperature retry`() = runBlocking {
        for (provider in providers) for (code in listOf(200, 400)) server().use { server ->
            val prefs = preferences(server, provider)
            val live = AtomicReference(prefs)
            val reply = if (provider == providers.last()) """{"content":[{"text":"Edited."}]}""" else edited
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    live.set(prefs.copy(localConsent = "granted-again"))
                    return MockResponse().setResponseCode(code).setBody(if (code == 400) rejected else reply)
                }
            }
            assertTrue(PostProcessingClient(http) { live.get() }.processLocal(text, prefs).isFailure)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `no implicit replay or redirection of a local transcript`() = runBlocking {
        for (code in listOf(307, 308, 408, 503, 400)) server().use { server ->
            val prefs = preferences(server)
            val response = MockResponse().setResponseCode(code).setHeader("Retry-After", "0")
                .setHeader("Location", server.url("/other"))
                .setBody("""{"error":{"message":"Invalid model"},"echo":{"temperature":0.3}}""")
            server.enqueue(response)
            server.enqueue(MockResponse().setBody(edited))
            assertTrue(PostProcessingClient(http) { prefs }.processLocal(text, prefs).isFailure)
            assertEquals("HTTP $code", 1, server.requestCount)
        }
    }

    @Test fun `retry only an explicit temperature rejection and at most once`() = runBlocking {
        for ((error, attempts) in listOf(
            "temperature unsupported" to 2,
            """{"error":{"message":"This model does not support temperature"}}""" to 2,
            """{"error":{"message":"Unsupported value: 'temperature' does not support 0.3"}}""" to 2,
            """{"error":{"message":"`temperature` is deprecated for this model."}}""" to 2,
            """{"error":{"message":"Invalid model temperature-test"}}""" to 1,
            """{"error":{"message":"Unsupported parameter: temperature-test"}}""" to 1,
            """Invalid request: {"temperature":0.3}""" to 1,
            """{"error":{"message":"Invalid request: {\"temperature\":0.3}"}}""" to 1,
            """{"error":{"param":"model","message":"Unsupported model temperature-test"}}""" to 1,
            "The authenticated request contained the word temperature" to 1,
            "<html>Malformed request. Original JSON includes temperature</html>" to 1
        )) server().use { server ->
            val prefs = preferences(server)
            repeat(2) { server.enqueue(MockResponse().setResponseCode(400).setBody(error)) }
            server.enqueue(MockResponse().setBody(edited))
            assertTrue(PostProcessingClient(http) { prefs }.processLocal(text, prefs).isFailure)
            assertEquals(attempts, server.requestCount)
        }
    }

    @Test fun `a missing stop flag is compatible but a null one never replaces the local text`() = runBlocking {
        server().use { server ->
            for (provider in providers) {
                val prefs = preferences(server, provider)
                val client = PostProcessingClient(http) { prefs }
                val unfinished = if (provider == providers.first()) {
                    """{"choices":[{"finish_reason":null,"message":{"content":"cut"}}]}"""
                } else """{"stop_reason":null,"content":[{"type":"text","text":"cut"}]}"""
                server.enqueue(MockResponse().setBody(unfinished))
                assertTrue(client.processLocal(text, prefs).isFailure)
                val complete = if (provider == providers.first()) edited else """{"content":[{"text":"Edited."}]}"""
                server.enqueue(MockResponse().setBody(complete))
                assertEquals("Edited.", client.processLocal(text, prefs).getOrThrow())
            }
            assertEquals(4, server.requestCount)
        }
    }

    @Test fun `a malformed or refused part makes the entire local edit unusable`() = runBlocking {
        server().use { server ->
            val bad = listOf("null", """{"type":"text","text":null}""", """{"type":"text"}""",
                """{"type":"refusal","refusal":"No"}""", """{"type":null,"text":"bad"}""")
            for (provider in providers) {
                val prefs = preferences(server, provider)
                val client = PostProcessingClient(http) { prefs }
                for (tail in bad + """{"type":"text","text":"ed."}""") {
                    val parts = """[{"type":"text","text":"Edit"},$tail]"""
                    val body = if (provider == providers.first()) {
                        """{"choices":[{"finish_reason":"stop","message":{"content":$parts}}]}"""
                    } else """{"stop_reason":"end_turn","content":$parts}"""
                    server.enqueue(MockResponse().setBody(body))
                    val result = client.processLocal(text, prefs)
                    if (tail in bad) assertTrue(result.isFailure) else assertEquals("Edited.", result.getOrThrow())
                }
            }
            assertEquals(2 * (bad.size + 1), server.requestCount)
        }
    }

    @Test fun `HTTP errors malformed refusals and truncated or blank completions fail without returning provider text`() = runBlocking {
        server().use { server ->
            val prefs = preferences(server)
            val client = PostProcessingClient(http) { prefs }
            val failures = listOf(
                MockResponse().setResponseCode(500).setBody(text),
                MockResponse().setBody("not JSON $text"),
                MockResponse().setBody("$edited invalid trailing output"),
                MockResponse().setBody("""{"choices":[{"message":{"content":null}}]}"""),
                MockResponse().setBody("""{"choices":[{"message":{"content":" "}}]}"""),
                MockResponse().setBody("""{"choices":[{"message":{"content":"bad","refusal":"No"}}]}"""),
                MockResponse().setBody("""{"choices":[{"error":{"message":"failed"},"message":{"content":"cut"}}]}"""),
                MockResponse().setBody("""{"choices":[{"message":{"content":"cut","error":"failed"}}]}"""),
                MockResponse().setBody("""{"choices":[{"message":{"content":"cut","tool_calls":[{}]}}]}"""),
                MockResponse().setBody("""{"choices":[{"message":{"content":[{"text":"cut","error":"failed"}]}}]}"""),
                MockResponse().setBody("""{"choices":[{"finish_reason":"length","message":{"content":"cut"}}]}"""),
                MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
            )
            for (response in failures) {
                server.enqueue(response)
                val result = client.processLocal(text, prefs)
                assertTrue(result.isFailure)
                assertFalse(result.exceptionOrNull().toString().contains("CURRENT_ONLY"))
            }
            val claude = preferences(server, providers.last())
            server.enqueue(MockResponse().setBody("""{"stop_reason":"max_tokens","content":[{"text":"cut"}]}"""))
            assertTrue(PostProcessingClient(http) { claude }.processLocal(text, claude).isFailure)
            assertEquals(failures.size + 1, server.requestCount)
        }
    }

    @Test fun `cancel while waiting for a provider response never returns a failure result or retries`() = runBlocking {
        server().use { server ->
            val prefs = preferences(server)
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val returned = AtomicBoolean()
            val request = launch(Dispatchers.Default) {
                PostProcessingClient(http) { prefs }.processLocal(text, prefs)
                returned.set(true)
            }
            try {
                assertNotNull(server.takeRequest(4, TimeUnit.SECONDS))
                withTimeout(2_000) { request.cancelAndJoin() }
                assertFalse(returned.get())
                assertEquals(1, server.requestCount)
            } finally {
                request.cancelAndJoin()
            }
        }
    }
}
