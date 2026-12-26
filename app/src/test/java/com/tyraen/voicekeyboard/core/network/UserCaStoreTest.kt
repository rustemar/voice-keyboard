package com.tyraen.voicekeyboard.core.network

import com.tyraen.voicekeyboard.feature.transcription.ChatCompletionsSpeechClient
import com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig
import com.tyraen.voicekeyboard.feature.transcription.WhisperApiClient
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.security.cert.CertificateException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

class UserCaStoreTest {
    @get:Rule val files = TemporaryFolder()

    private val http = OkHttpClient()
    private val ca = HeldCertificate.Builder().commonName("Speech CA").certificateAuthority(0).build()
    private val other = HeldCertificate.Builder().commonName("Speech CA").certificateAuthority(0).build()
    private val installed = listOf(other.certificate, ca.certificate)

    private fun leaf() = HeldCertificate.Builder().signedBy(ca).addSubjectAlternativeName("127.0.0.1")

    private fun server(cert: HeldCertificate = leaf().build()) = MockWebServer().apply {
        val tls = HandshakeCertificates.Builder().heldCertificate(cert).build()
        useHttps(tls.sslSocketFactory(), false)
        start(InetAddress.getByName("127.0.0.1"), 0)
    }

    private fun request(port: Int) = Request.Builder().url("https://127.0.0.1:$port/speech").build()

    private fun selection(port: Int, root: HeldCertificate = ca) =
        PrivateCa("https://127.0.0.1:$port", PrivateCa.fingerprint(root.certificate))

    @Test fun `only the selected CA works and removing it prevents further calls`() {
        server().use { server ->
            val request = request(server.port)
            val chosen = selection(server.port)
            server.enqueue(MockResponse().setBody("ok"))
            http.newSpeechCall(request, chosen) { installed }.execute().use {
                assertEquals("ok", it.body!!.string())
            }
            assertThrows(CertificateException::class.java) {
                http.newSpeechCall(request, chosen) { listOf(other.certificate) }
            }
            assertThrows(SSLHandshakeException::class.java) {
                http.newSpeechCall(request, selection(server.port, other)) { installed }.execute().close()
            }
            assertThrows(SSLHandshakeException::class.java) {
                http.newSpeechCall(request, null) { error("Unexpected CA lookup") }.execute().close()
            }
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun `hostname and leaf certificate dates are still verified`() {
        val wrongName = HeldCertificate.Builder().signedBy(ca).addSubjectAlternativeName("other.test").build()
        server(wrongName).use { server ->
            assertThrows(SSLPeerUnverifiedException::class.java) {
                http.newSpeechCall(request(server.port), selection(server.port)) { installed }.execute().close()
            }
        }
        server(leaf().validityInterval(1_000L, 2_000L).build()).use { server ->
            assertThrows(SSLHandshakeException::class.java) {
                http.newSpeechCall(request(server.port), selection(server.port)) { installed }.execute().close()
            }
        }
    }

    @Test fun `invalid trust anchors are rejected before a call can start`() {
        val now = System.currentTimeMillis()
        for (invalid in listOf(
            leaf().build(),
            HeldCertificate.Builder().certificateAuthority(0).validityInterval(1_000L, 2_000L).build(),
            HeldCertificate.Builder().certificateAuthority(0).validityInterval(now + 60_000, now + 90_000).build()
        )) {
            assertThrows(CertificateException::class.java) {
                http.newSpeechCall(request(443), selection(443, invalid)) { listOf(invalid.certificate) }
            }
        }
    }

    @Test fun `a different port is refused and a private CA request cannot follow redirects`() {
        server().use { source ->
            server().use { target ->
                val selected = selection(source.port)
                assertThrows(CertificateException::class.java) {
                    http.newSpeechCall(request(target.port), selected) { error("Unexpected CA lookup") }
                }
                source.enqueue(MockResponse().setResponseCode(307).setHeader("Location", request(target.port).url))
                target.enqueue(MockResponse())
                http.newSpeechCall(request(source.port), selected) { installed }.execute().use {
                    assertEquals(307, it.code)
                }
                assertEquals(0, target.requestCount)
            }
        }
    }

    @Test fun `both speech clients check the binding for validation and dictation`() = runBlocking {
        val audio = files.newFile("audio.wav").apply { writeBytes(ByteArray(48)) }
        MockWebServer().use { server ->
            repeat(4) { server.enqueue(MockResponse()) }
            val config = TranscriptionConfig(
                "test", server.url("/speech").toString(), "model", "", "", privateCa = selection(server.port)
            )
            for (client in listOf(WhisperApiClient(http), ChatCompletionsSpeechClient(http))) {
                assertTrue(client.validateCredentials(config, files.root).exceptionOrNull() is CertificateException)
                assertTrue(client.transcribe(audio, config).exceptionOrNull() is CertificateException)
            }
            assertEquals(0, server.requestCount)
        }
    }
}
