package com.tyraen.voicekeyboard.core.config

import org.junit.Assert.assertEquals
import org.junit.Test

class DictationModeTest {
    @Test fun labelMatchesTheActualOriginOnly() {
        assertEquals("Groq", DictationMode.serverLabel("https://api.groq.com/openai/v1/audio/transcriptions"))
        assertEquals("api.groq.com.example", DictationMode.serverLabel("https://api.groq.com.example/x"))
        assertEquals("api.groq.com:9443", DictationMode.serverLabel("https://api.groq.com:9443/x"))
        assertEquals("http://api.groq.com", DictationMode.serverLabel("http://api.groq.com/x"))
    }

    @Test fun labelNeverContainsSecrets() {
        assertEquals("speech.example", DictationMode.serverLabel("https://name:key@speech.example/token?key=123#secret"))
        assertEquals("http://[::1]:8000", DictationMode.serverLabel("http://[::1]:8000/upload"))
        assertEquals("", DictationMode.serverLabel("invalid#secret"))
    }
}
