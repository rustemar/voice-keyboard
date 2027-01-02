package com.tyraen.voicekeyboard.feature.recognition

import android.app.Activity
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class RecognitionLocalTest {
    private val arabic = OnDeviceSpeech.Language("tinyasr", "ar")
    private val english = OnDeviceSpeech.Language("tinyasr", "en")
    private val outside = OnDeviceSpeech.Language("other", "fr")
    private val file = File("unused.wav")
    private val config = TranscriptionConfig(
        apiKey = "", endpoint = OnDeviceSpeech.ENDPOINT, model = "tinyasr", language = "ar", prompt = "",
        candidates = listOf(arabic, english)
    )

    private class FakeDevice : OnDeviceSpeech {
        override val settingsActivity: Class<out Activity> = Activity::class.java
        override var localEnabled: Boolean = true
        override val localModelTitle: String? = "TinyASR"
        override fun selectedRoute(): OnDeviceSpeech.Route? = null
        var detectCalls = 0
        var detected: OnDeviceSpeech.Language? = null
        val calls = mutableListOf<Pair<File, TranscriptionConfig>>()
        override suspend fun detectLanguage(audio: File, candidates: List<OnDeviceSpeech.Language>): OnDeviceSpeech.Language {
            detectCalls++
            return detected ?: candidates.last()
        }
        override suspend fun transcribe(audioFile: File, config: TranscriptionConfig): Result<String> {
            calls += audioFile to config
            return Result.success("device")
        }
        override suspend fun validateCredentials(config: TranscriptionConfig, cacheDir: File) =
            Result.failure<String>(UnsupportedOperationException())
    }

    private class FakeEarly(
        private val language: OnDeviceSpeech.Language? = null,
        private val result: Result<String> = Result.success("live")
    ) : OnDeviceSpeech.Early {
        override val decodedSamples: Int = 0
        override val draft = MutableStateFlow("")
        var finalized = false
        var cancelled = false
        var selectedCalls = 0
        val events = mutableListOf<String>()
        val calls = mutableListOf<Pair<File, TranscriptionConfig>>()
        override fun progress(file: File, samples: Long) {}
        override fun stop() {}
        override fun finalized() {
            finalized = true
            events += "finalized"
        }
        override suspend fun selectedLanguage(): OnDeviceSpeech.Language? {
            selectedCalls++
            events += "selected"
            return language
        }
        override fun cancel() { cancelled = true }
        override suspend fun transcribe(file: File, config: TranscriptionConfig): Result<String> {
            events += "transcribe"
            calls += file to config
            return result
        }
    }

    @After fun clearWindowDraft() = WindowRecognitionDraft.clear()

    @Test fun `local device endpoint is configured without an API key`() {
        assertTrue(config.speechAuthConfigured)
        assertTrue(TranscriptionConfig("", OnDeviceSpeech.ENDPOINT, "tinyasr", "ar", "").speechAuthConfigured)
        assertFalse(TranscriptionConfig("", "https://speech.example/audio/transcriptions", "test", "en", "")
            .speechAuthConfigured)
    }

    @Test fun `live preview language is reused before consulting the detector`() = runTest {
        val device = FakeDevice()
        val early = FakeEarly(language = english)
        val resolved = resolveLocalTranscription(device, early, file, config)
        assertEquals(english.model, resolved.model)
        assertEquals(english.language, resolved.language)
        assertTrue(resolved.languageResolved)
        assertEquals(OnDeviceSpeech.ENDPOINT, resolved.endpoint)
        assertEquals("", resolved.apiKey)
        assertEquals(1, early.selectedCalls)
        assertEquals(0, device.detectCalls)
    }

    @Test fun `unavailable or unlisted preview language falls back to the recording detector`() = runTest {
        for (preview in listOf(null, outside)) {
            val device = FakeDevice().apply { detected = english }
            val early = FakeEarly(language = preview)
            val resolved = resolveLocalTranscription(device, early, file, config)
            assertEquals("tinyasr", resolved.model)
            assertEquals("en", resolved.language)
            assertTrue(resolved.languageResolved)
            assertEquals(1, device.detectCalls)
            assertEquals(1, early.selectedCalls)
        }
    }

    @Test fun `resolved or single language configuration is returned unchanged`() = runTest {
        val device = FakeDevice()
        val resolved = config.copy(language = "en", languageResolved = true)
        assertSame(resolved, resolveLocalTranscription(device, FakeEarly(language = arabic), file, resolved))
        val single = config.copy(candidates = emptyList())
        assertSame(single, resolveLocalTranscription(device, FakeEarly(language = outside), file, single))
        assertEquals(0, device.detectCalls)
    }

    @Test fun `device language outside the recording choices is rejected`() = runTest {
        val device = FakeDevice().apply { detected = outside }
        try {
            resolveLocalTranscription(device, null, file, config)
            fail("Expected invalid language rejection")
        } catch (_: IllegalArgumentException) {
            // Automatic language selection must stay inside the pinned route.
        }
    }

    @Test fun `local client finalizes the preview and uses only the device engine`() = runTest {
        val device = FakeDevice()
        val early = FakeEarly(language = english)
        val result = localSpeechClient(device) { early }.transcribe(file, config)
        assertEquals("live", result.getOrNull())
        assertTrue(early.finalized)
        assertFalse(early.cancelled)
        assertEquals(0, device.calls.size)
        val (sentFile, sent) = early.calls.single()
        assertEquals(file, sentFile)
        assertEquals(english.model, sent.model)
        assertEquals(english.language, sent.language)
        assertTrue(sent.languageResolved)
        assertEquals(OnDeviceSpeech.ENDPOINT, sent.endpoint)
        assertEquals("", sent.apiKey)
        assertEquals(listOf("finalized", "selected", "transcribe"), early.events)
    }

    @Test fun `local client uses the device file path without a preview and never validates a server`() = runTest {
        val device = FakeDevice().apply { detected = english }
        val client = localSpeechClient(device) { null }
        val result = client.transcribe(file, config)
        assertEquals("device", result.getOrNull())
        val (sentFile, sent) = device.calls.single()
        assertEquals(file, sentFile)
        assertEquals(english.language, sent.language)
        assertTrue(sent.languageResolved)
        assertTrue(client.validateCredentials(config, file).isFailure)
    }

    @Test fun `external dictation draft ignores blank updates and clears`() {
        WindowRecognitionDraft.update("مرحبا")
        assertEquals("مرحبا", WindowRecognitionDraft.text.value)
        WindowRecognitionDraft.update("   ")
        assertNull(WindowRecognitionDraft.text.value)
        WindowRecognitionDraft.update("draft")
        WindowRecognitionDraft.clear()
        assertNull(WindowRecognitionDraft.text.value)
    }
}
