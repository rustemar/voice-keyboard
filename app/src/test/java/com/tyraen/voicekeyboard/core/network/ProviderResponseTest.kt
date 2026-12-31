package com.tyraen.voicekeyboard.core.network

import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class ProviderResponseTest {
    private val limit = 4L * 1024 * 1024
    private var bytesRead = 0L

    private fun response(length: Long, status: Int = 200): Response {
        val endless = object : Source {
            private val bytes = ByteArray(8192)
            override fun read(sink: Buffer, byteCount: Long): Long {
                check(bytesRead <= limit) { "Continued reading beyond the limit" }
                val count = minOf(byteCount, bytes.size.toLong()).toInt()
                sink.write(bytes, 0, count)
                bytesRead += count
                return count.toLong()
            }
            override fun close() = Unit
            override fun timeout() = Timeout.NONE
        }
        return Response.Builder().request(Request.Builder().url("https://example.org").build())
            .protocol(Protocol.HTTP_1_1).code(status).message("test")
            .body(endless.buffer().asResponseBody(contentLength = length)).build()
    }

    @Test fun `large declared bodies fail before reading payload`() {
        response(limit + 1).use { assertThrows(IOException::class.java) { it.providerText() } }
        assertEquals(0L, bytesRead)
    }

    @Test fun `unknown length bodies are bounded after decoding`() {
        response(-1).use { assertThrows(IOException::class.java) { it.providerText() } }
        assertTrue(bytesRead in (limit + 1)..(limit + 8192))
    }

    @Test fun `large error pages do not obscure the HTTP status`() {
        response(-1, status = 403).use { assertEquals("", it.providerText()) }
    }
}
