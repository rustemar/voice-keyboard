package com.tyraen.voicekeyboard.feature.recognition

import android.speech.RecognizerIntent
import org.junit.Assert.*
import org.junit.Test

class RecognitionInputTest {
    private val segmented = RecognizerIntent.EXTRA_SEGMENTED_SESSION
    private val silence = RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS
    private val minimum = RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS
    private val sources = listOf(RecognizerIntent.EXTRA_AUDIO_SOURCE, "android.speech.extra.AUDIO_INJECT_SOURCE")

    private fun input(vararg entries: Pair<String, Any?>): RecognitionInput {
        val extras = mapOf(*entries)
        return recognitionInput(extras::containsKey, extras::get)
    }

    @Test fun `ordinary requests and unrelated hints keep both entry points available`() {
        for (request in listOf(input(), input(silence to 1500, RecognizerIntent.EXTRA_PARTIAL_RESULTS to true))) {
            assertTrue(request.allowedInWindow)
            assertTrue(request.allowedInService)
        }
    }

    @Test fun `pause and minimum length hints allow a single result only in the window`() {
        for (key in listOf(silence, minimum)) {
            for (request in listOf(input(segmented to key), input(segmented to key, key to 1500L))) {
                assertEquals(RecognitionInput.TIMING_HINT, request)
                assertTrue(request.allowedInWindow)
                assertFalse(request.allowedInService)
            }
        }
    }

    @Test fun `clients explicitly disabling segmentation can use the window`() {
        for (value in listOf(false, "false")) {
            val request = input(segmented to value)
            assertEquals(RecognitionInput.SEGMENTATION_OFF, request)
            assertTrue(request.allowedInWindow)
            assertFalse(request.allowedInService)
        }
    }

    @Test fun `an external audio selector without a source cannot start the microphone`() {
        for (key in sources) {
            val request = input(segmented to key)
            assertEquals(RecognitionInput.EXTERNAL_AUDIO, request)
            assertFalse(request.allowedInWindow)
            assertFalse(request.allowedInService)
        }
    }

    @Test fun `a supplied source always takes precedence even for a null value`() {
        for (key in sources) {
            for (value in listOf(null, "unavailable", Any())) {
                val requests = listOf(
                    input(key to value),
                    input(key to value, segmented to silence),
                    input(key to value, segmented to false)
                )
                for (request in requests) {
                    assertEquals(RecognitionInput.EXTERNAL_AUDIO, request)
                    assertFalse(request.allowedInWindow)
                    assertFalse(request.allowedInService)
                }
            }
        }
    }

    @Test fun `unknown selectors and wrong types leave both routes closed`() {
        val lookalike = object { override fun toString() = silence }
        for (value in listOf(null, true, "true", 0, "", "unknown", lookalike)) {
            val request = input(segmented to value)
            assertEquals(RecognitionInput.UNSUPPORTED_MODE, request)
            assertFalse(request.allowedInWindow)
            assertFalse(request.allowedInService)
        }
    }

    @Test fun `unreadable extras cannot authorize capture`() {
        val brokenKey = recognitionInput({ error("Unreadable bundle") }, { null })
        val brokenValue = recognitionInput({ it == segmented }, { error("Private value") })
        for (request in listOf(brokenKey, brokenValue)) {
            assertEquals(RecognitionInput.MALFORMED, request)
            assertFalse(request.allowedInWindow)
            assertFalse(request.allowedInService)
        }
    }
}
