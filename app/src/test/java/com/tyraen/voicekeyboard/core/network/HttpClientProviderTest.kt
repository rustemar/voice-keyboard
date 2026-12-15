package com.tyraen.voicekeyboard.core.network

import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class HttpClientProviderTest {
    @Test fun `provider redirects never forward an API key or POST body to another origin`() {
        val client = HttpClientProvider.create()
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        MockWebServer().use { source ->
            MockWebServer().use { other ->
                val destination = other.url("/other")
                val request = Request.Builder().url(source.url("/api"))
                    .header("x-api-key", "test-only")
                    .post("synthetic text".toRequestBody())
                    .build()
                for (code in listOf(301, 302, 303, 307, 308)) {
                    source.enqueue(MockResponse().setResponseCode(code).setHeader("Location", destination))
                    other.enqueue(MockResponse())
                    client.newCall(request).execute().use { assertEquals(code, it.code) }
                }
                assertEquals(5, source.requestCount)
                assertEquals(0, other.requestCount)
            }
        }
    }
}
