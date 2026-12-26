package com.tyraen.voicekeyboard.feature.transcription

import com.tyraen.voicekeyboard.core.network.HttpClientProvider
import com.tyraen.voicekeyboard.core.network.PrivateCa
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.SSLException

class SpeechConnectionTest {
    @get:Rule val files = TemporaryFolder()
    private val audio by lazy { files.newFile("speech.wav").apply { writeBytes(SilentWavGenerator.generate()) } }
    private val http = HttpClientProvider.create().newBuilder().proxy(Proxy.NO_PROXY).build()
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val config = TranscriptionConfig("test", "http://speech.test/audio", "test", "", "", allowFailover = true)

    @After fun shutdown() {
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    private fun clients(client: OkHttpClient) = listOf(WhisperApiClient(client), ChatCompletionsSpeechClient(client))

    private fun resolving(lookup: () -> List<InetAddress>) = http.newBuilder().dns(object : Dns {
        override fun lookup(hostname: String) = lookup()
    }).build()

    private fun server() = MockWebServer().apply { start(loopback, 0) }
    private fun endpoint(server: MockWebServer) = "http://127.0.0.1:${server.port}/speech"
    private fun unavailable(result: Result<String>): Throwable {
        val error = result.exceptionOrNull()
        assertTrue("Expected a complete pre-upload failure, got $result", error is PrimaryUnavailableException)
        return error!!.cause!!
    }

    @Test fun `only opted-in dictations signal refused connections and failed DNS`() = runBlocking {
        val refused = config.copy(endpoint = server().use(::endpoint))
        for (attempt in listOf(config, refused)) {
            val dnsFailure = attempt === config
            val expected = if (dnsFailure) UnknownHostException::class.java else ConnectException::class.java
            for (client in clients(if (dnsFailure) resolving { throw UnknownHostException() } else http)) {
                assertTrue(expected.isInstance(unavailable(client.transcribe(audio, attempt))))
                val ordinary = client.transcribe(audio, attempt.copy(allowFailover = false))
                assertTrue(expected.isInstance(ordinary.exceptionOrNull()))
                val probe = client.validateCredentials(attempt, files.root)
                assertTrue(probe.isFailure && probe.exceptionOrNull() !is PrimaryUnavailableException)
            }
        }
    }

    @Test fun `a failed first address can still reach the same server on its second address`() = runBlocking {
        server().use { server ->
            val route = config.copy(endpoint = "http://speech.test:${server.port}/speech")
            val client = resolving { listOf(InetAddress.getByName("127.0.0.2"), loopback) }
            server.enqueue(MockResponse().setBody("First sentence."))
            assertEquals("First sentence.", WhisperApiClient(client).transcribe(audio, route).getOrThrow())
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `only definite socket connection errors can authorize failover`() = runBlocking {
        for (error in listOf(NoRouteToHostException(), SocketTimeoutException(), SocketException(), IOException())) {
            val client = http.newBuilder().socketFactory(object : TestSockets() {
                override fun createSocket() = object : Socket() {
                    override fun connect(endpoint: SocketAddress?, timeout: Int) { throw error }
                }
            }).build()
            val result = WhisperApiClient(client).transcribe(audio, config.copy(endpoint = "http://127.0.0.1/speech"))
            if (error is NoRouteToHostException || error is SocketTimeoutException) {
                assertEquals(error.javaClass, unavailable(result).javaClass)
            } else assertEquals(error.javaClass, result.exceptionOrNull()?.javaClass)
        }

        // An exception's name alone cannot identify the phase of a request.
        val unknown = http.newBuilder().addInterceptor { throw ConnectException() }.build()
        assertTrue(WhisperApiClient(unknown).transcribe(audio, config).exceptionOrNull() is ConnectException)
    }

    @Test fun `a failed proxy lookup does not prove that the speech server is down`() = runBlocking {
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("proxy.test", 8080))
        val client = resolving { throw UnknownHostException() }.newBuilder().proxy(proxy).build()
        assertTrue(WhisperApiClient(client).transcribe(audio, config).exceptionOrNull() is UnknownHostException)
    }

    @Test fun `a connection deadline waits for the underlying attempt to finish`() = runBlocking {
        val closed = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val client = http.newBuilder().socketFactory(object : TestSockets() {
            override fun createSocket() = object : Socket() {
                override fun connect(endpoint: SocketAddress?, timeout: Int) {
                    closed.await(8, TimeUnit.SECONDS)
                    finish.await(8, TimeUnit.SECONDS)
                    throw SocketException("Socket closed")
                }

                override fun close() {
                    super.close()
                    closed.countDown()
                }
            }
        }).build()
        val attempt = async(Dispatchers.IO) {
            WhisperApiClient(client).transcribe(audio, config.copy(endpoint = "http://127.0.0.1/speech"))
        }
        try {
            assertTrue(closed.await(6, TimeUnit.SECONDS))
            assertFalse(attempt.isCompleted)
        } finally {
            finish.countDown()
        }
        unavailable(attempt.await())
        Unit
    }

    @Test fun `HTTP errors timeouts and disconnects after sending stay with the original provider`() = runBlocking {
        server().use { server ->
            val route = config.copy(endpoint = endpoint(server))
            val client = http.newBuilder().readTimeout(300, TimeUnit.MILLISECONDS).build()
            for (speech in clients(client)) {
                for (response in listOf(
                    MockResponse().setResponseCode(401),
                    MockResponse().setResponseCode(503),
                    MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST),
                    MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                )) {
                    server.enqueue(response)
                    val result = speech.transcribe(audio, route)
                    assertTrue(result.isFailure && result.exceptionOrNull() !is PrimaryUnavailableException)
                }
            }
            assertEquals(8, server.requestCount)
        }
    }

    @Test fun `a later refusal cannot override a previous exchange within one call`() = runBlocking {
        server().use { server ->
            val refused = server().use(::endpoint)
            val client = http.newBuilder().addInterceptor { chain ->
                chain.proceed(chain.request()).close()
                chain.proceed(chain.request().newBuilder().url(refused).build())
            }.build()
            server.enqueue(MockResponse())
            val result = WhisperApiClient(client).transcribe(audio, config.copy(endpoint = endpoint(server)))
            assertTrue(result.exceptionOrNull() is ConnectException)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `invalid private trust and certificate failures forbid switching`() = runBlocking {
        MockWebServer().use { server ->
            val cert = HeldCertificate.Builder().addSubjectAlternativeName("127.0.0.1").build()
            val tls = HandshakeCertificates.Builder().heldCertificate(cert).build()
            server.useHttps(tls.sslSocketFactory(), false)
            server.start(loopback, 0)
            val route = config.copy(endpoint = endpoint(server).replace("http:", "https:"))
            val mismatched = PrivateCa("https://elsewhere.test:443", "0".repeat(64))
            for (speech in clients(http)) {
                assertTrue(speech.transcribe(audio, route).exceptionOrNull() is SSLException)
                assertTrue(speech.transcribe(audio, route.copy(privateCa = mismatched))
                    .exceptionOrNull() is CertificateException)
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `a socket timeout during the TLS handshake is not a connection timeout`() = runBlocking {
        server().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.STALL_SOCKET_AT_START))
            val client = http.newBuilder().readTimeout(300, TimeUnit.MILLISECONDS).build()
            val route = config.copy(endpoint = endpoint(server).replace("http:", "https:"))
            assertTrue(WhisperApiClient(client).transcribe(audio, route).exceptionOrNull() is SocketTimeoutException)
        }
    }

    @Test fun `a stalled resolver cannot upload after the deadline and a live response may take longer`() = runBlocking {
        server().use { server ->
            val release = CountDownLatch(1)
            val exited = CountDownLatch(1)
            val slow = resolving {
                // Simulate a platform DNS call that cannot be interrupted.
                while (true) {
                    try {
                        release.await(10, TimeUnit.SECONDS)
                        break
                    } catch (_: InterruptedException) { }
                }
                exited.countDown()
                listOf(loopback)
            }
            server.enqueue(MockResponse().setBody("A slow answer.").setHeadersDelay(3500, TimeUnit.MILLISECONDS))
            val valid = async { WhisperApiClient(http).transcribe(audio, config.copy(endpoint = endpoint(server))) }
            val delayed = config.copy(endpoint = "http://speech.test:${server.port}/speech")
            try {
                withTimeout(6_000) { unavailable(ChatCompletionsSpeechClient(slow).transcribe(audio, delayed)) }
            } finally {
                release.countDown()
            }
            assertTrue(exited.await(2, TimeUnit.SECONDS))
            assertEquals("A slow answer.", valid.await().getOrThrow())
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `cancelling while awaiting the transcript never returns a failover result`() = runBlocking {
        server().use { server ->
            for (speech in clients(http)) {
                server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
                var returned = false
                val job = async(Dispatchers.IO) {
                    speech.transcribe(audio, config.copy(endpoint = endpoint(server)))
                    returned = true
                }
                try {
                    assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                } finally {
                    withTimeout(2_000) { job.cancelAndJoin() }
                }
                assertFalse(returned)
            }
        }
    }

    private abstract class TestSockets : SocketFactory() {
        override fun createSocket(host: String?, port: Int): Socket = error("Unexpected socket")
        override fun createSocket(host: InetAddress?, port: Int): Socket = error("Unexpected socket")
        override fun createSocket(host: String?, port: Int, local: InetAddress?, localPort: Int): Socket =
            error("Unexpected socket")
        override fun createSocket(host: InetAddress?, port: Int, local: InetAddress?, localPort: Int): Socket =
            error("Unexpected socket")
    }
}
