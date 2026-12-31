package com.tyraen.voicekeyboard.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiEndpointTest {

    private val chat = "/chat/completions"

    @Test fun `a base url ending in v1 gets the request path`() {
        assertEquals("https://openrouter.ai/api/v1/chat/completions", ApiEndpoint.complete("https://openrouter.ai/api/v1", chat))
        assertEquals("https://api.groq.com/openai/v1/chat/completions", ApiEndpoint.complete("https://api.groq.com/openai/v1", chat))
    }

    @Test fun `a full url is left alone`() {
        assertEquals("https://api.openai.com/v1/chat/completions", ApiEndpoint.complete("https://api.openai.com/v1/chat/completions", chat))
        assertEquals("https://proxy.example/custom/route", ApiEndpoint.complete("https://proxy.example/custom/route", chat))
    }

    @Test fun `trailing slashes and whitespace are dropped`() {
        assertEquals("https://openrouter.ai/api/v1/chat/completions", ApiEndpoint.complete("  https://openrouter.ai/api/v1/  ", chat))
        assertEquals("https://api.openai.com/v1/chat/completions", ApiEndpoint.complete("https://api.openai.com/v1/chat/completions/", chat))
    }

    @Test fun `a missing scheme becomes https`() {
        assertEquals(
            "https://api.mistral.ai/v1/audio/transcriptions",
            ApiEndpoint.complete("api.mistral.ai/v1/audio/transcriptions", "/audio/transcriptions")
        )
        assertEquals("https://api.mistral.ai/v1/audio/transcriptions", ApiEndpoint.complete("api.mistral.ai/v1", "/audio/transcriptions"))
        assertEquals("http://localhost:11434/v1/chat/completions", ApiEndpoint.complete("http://localhost:11434/v1", chat))
    }

    @Test fun `a bare host or a query string is not guessed at`() {
        assertEquals("https://openrouter.ai", ApiEndpoint.complete("https://openrouter.ai", chat))
        assertEquals("https://proxy.example/v1?key=abc", ApiEndpoint.complete("https://proxy.example/v1?key=abc", chat))
    }

    @Test fun `proxy query values preserve slashes and cannot select a chat audio protocol`() {
        val raw = "proxy.example?target=https://server.example/chat/completions/"
        val address = ApiEndpoint.complete(raw, "/audio/transcriptions")
        assertEquals("https://$raw", address)
        assertEquals("", ApiEndpoint.pathOf(address))
        assertEquals(address, ApiEndpoint.complete(address, chat))
        assertFalse(ApiEndpoint.usesChatCompletions(address))
        assertFalse(ApiEndpoint.usesChatCompletions("https://proxy.example#return=/chat/completions"))
        assertTrue(ApiEndpoint.usesChatCompletions("https://proxy.example/v1/chat/completions?route=/other/"))
    }

    @Test fun `completion is idempotent`() {
        val once = ApiEndpoint.complete("openrouter.ai/api/v1/", chat)
        assertEquals(once, ApiEndpoint.complete(once, chat))
    }

    @Test fun `blank input stays blank so callers can fall back to their default`() {
        assertEquals("", ApiEndpoint.complete("", chat))
        assertEquals("", ApiEndpoint.complete("   ", chat))
    }

    @Test fun `only a plain http address counts as unencrypted`() {
        assertTrue(ApiEndpoint.isUnencrypted("http://192.168.1.50:8000/v1/audio/transcriptions"))
        assertTrue(ApiEndpoint.isUnencrypted("  HTTP://nas.local:11434/v1 "))
        assertFalse(ApiEndpoint.isUnencrypted("https://api.groq.com/openai/v1/audio/transcriptions"))
        assertFalse(ApiEndpoint.isUnencrypted(""))
        // A scheme-less address is completed to https, so it is not flagged while being typed.
        assertFalse(ApiEndpoint.isUnencrypted("api.mistral.ai/v1"))
    }

    @Test fun `a server on the phone itself is not flagged`() {
        assertFalse(ApiEndpoint.isUnencrypted("http://localhost:8080/v1"))
        assertFalse(ApiEndpoint.isUnencrypted("http://127.0.0.1:8000/v1/audio/transcriptions"))
        assertFalse(ApiEndpoint.isUnencrypted("http://[::1]:8000/v1"))
        assertTrue(ApiEndpoint.isUnencrypted("http://127.example.org/v1"))
        assertTrue(ApiEndpoint.isUnencrypted("http://127.0.0.1.example.org/v1"))
        assertTrue(ApiEndpoint.isUnencrypted("http://127.0.0.256/v1"))
        assertTrue(ApiEndpoint.isUnencrypted("http://0127.0.0.1/v1"))
        assertTrue(ApiEndpoint.isUnencrypted("http://localhost@proxy.example.org/v1"))
        assertTrue(ApiEndpoint.isUnencrypted("http://10.0.2.2:8765/v1"))
    }

    @Test fun `manual address edits retain a key only for a valid canonical origin`() {
        val original = "https://api.example.com/v1"
        assertTrue(ApiEndpoint.sameOrigin(original, ApiEndpoint.complete("API.example.com:443/v1", chat)))
        assertTrue(ApiEndpoint.sameOrigin(original, "https://api.example.com/other?version=1"))
        assertTrue(ApiEndpoint.sameOrigin("https://[::1]:443/", "https://[0:0:0:0:0:0:0:1]/v1"))
        for (different in listOf(
            "", "https://", "not a URL", "http://api.example.com/v1", "https://api.example.com:444/",
            "https://api.example.com.other.test/", "https://api.example.com@proxy.example.org/v1"
        )) assertFalse(different, ApiEndpoint.sameOrigin(original, different))
        assertFalse(ApiEndpoint.sameOrigin("", ""))
    }

    @Test fun `host and path are split without port credentials or query`() {
        assertEquals("openrouter.ai", ApiEndpoint.hostOf("https://OpenRouter.ai/api/v1"))
        assertEquals("localhost", ApiEndpoint.hostOf("http://user:pw@localhost:11434/v1?x=1"))
        assertEquals("", ApiEndpoint.hostOf("no scheme here"))
        assertEquals("/api/v1", ApiEndpoint.pathOf("https://openrouter.ai/api/v1?x=1#frag"))
        assertEquals("", ApiEndpoint.pathOf("https://openrouter.ai"))
    }

    @Test fun `chat audio is selected only by a complete chat completions url`() {
        assertTrue(ApiEndpoint.usesChatCompletions("https://example.com/v1/chat/completions"))
        assertTrue(ApiEndpoint.usesChatCompletions("https://example.com/v1/chat/completions?api-version=1"))
        assertFalse(ApiEndpoint.usesChatCompletions("https://example.com/v1"))
        assertFalse(ApiEndpoint.usesChatCompletions("https://example.com/v1/audio/transcriptions"))
    }

    @Test fun `OpenRouter hosts are recognized with or without a scheme`() {
        assertTrue(ApiEndpoint.isOpenRouter("https://openrouter.ai/api/v1/audio/transcriptions"))
        assertTrue(ApiEndpoint.isOpenRouter("  OpenRouter.AI/api/v1/  "))
        assertTrue(ApiEndpoint.isOpenRouter("https://eu.openrouter.ai/api/v1"))
        assertTrue(ApiEndpoint.isOpenRouter("eu.openrouter.ai/api/v1/audio/transcriptions"))
        assertTrue(ApiEndpoint.isOpenRouter("https://eu.openrouter.ai./api/v1/audio/transcriptions"))
    }

    @Test fun `OpenRouter detection checks the actual hostname rather than a matching substring`() {
        assertFalse(ApiEndpoint.isOpenRouter("https://evil-openrouter.ai/api/v1"))
        assertFalse(ApiEndpoint.isOpenRouter("https://openrouter.ai.example.org/api/v1"))
        assertFalse(ApiEndpoint.isOpenRouter("https://openrouter.ai@proxy.example.org/api/v1"))
        assertFalse(ApiEndpoint.isOpenRouter("https://proxy.example.org/openrouter.ai/api/v1"))
        assertFalse(ApiEndpoint.isOpenRouter("https://proxy.example.org/api/v1?host=openrouter.ai"))
        assertFalse(ApiEndpoint.isOpenRouter("https://api.groq.com/openai/v1"))
        assertFalse(ApiEndpoint.isOpenRouter(""))
        assertFalse(ApiEndpoint.isOpenRouter("not a url"))
    }
}
