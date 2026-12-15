package com.tyraen.voicekeyboard.core.config

import com.tyraen.voicekeyboard.core.network.ApiEndpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderPresetsTest {

    @Test fun `speech and text keys stay only on their own preset origin`() {
        for (presets in listOf(ProviderPresets.speechToText, ProviderPresets.postProcessing)) {
            for (current in presets) for (next in presets) {
                assertEquals(current.name == next.name, ApiEndpoint.sameOrigin(current.endpoint, next.endpoint))
            }
        }
        val gemini = ApiEndpoint.complete("generativelanguage.googleapis.com/v1beta/openai", "/chat/completions")
        assertTrue(ApiEndpoint.sameOrigin(gemini, ProviderPresets.GEMINI_ENDPOINT))
    }

    @Test fun `changing format can change the recipient behind an empty address`() {
        val claude = PostProcessingPreferences(provider = PostProcessingPreferences.PROVIDER_CLAUDE)
        val openAi = claude.copy(provider = PostProcessingPreferences.PROVIDER_OPENAI)
        assertFalse(ApiEndpoint.sameOrigin(claude.resolvedEndpoint(), openAi.resolvedEndpoint()))
        assertTrue(ApiEndpoint.sameOrigin(claude.resolvedEndpoint(), "https://api.anthropic.com:443/v1"))
        assertFalse(ApiEndpoint.sameOrigin("https://custom.example/messages", claude.resolvedEndpoint()))
    }

    @Test fun `a preset is recognised by host regardless of path or scheme`() {
        assertEquals(0, ProviderPresets.indexOf(ProviderPresets.speechToText, "https://api.groq.com/openai/v1/audio/transcriptions"))
        assertEquals(2, ProviderPresets.indexOf(ProviderPresets.speechToText, "api.mistral.ai/v1"))
        assertEquals(3, ProviderPresets.indexOf(ProviderPresets.speechToText, "https://openrouter.ai/api/v1"))
        assertEquals(2, ProviderPresets.indexOf(ProviderPresets.postProcessing, "https://openrouter.ai/api/v1"))
    }

    @Test fun `custom and blank addresses map to no preset`() {
        assertEquals(-1, ProviderPresets.indexOf(ProviderPresets.speechToText, ""))
        assertEquals(-1, ProviderPresets.indexOf(ProviderPresets.speechToText, "https://whisper.example.org/v1/audio/transcriptions"))
        assertEquals(-1, ProviderPresets.indexOf(ProviderPresets.speechToText, "https://openrouter.ai.example.org/api/v1"))
    }

    @Test fun `empty post-processing override shows the built-in service for its API format`() {
        assertEquals(0, ProviderPresets.postProcessingIndexOf("", PostProcessingPreferences.PROVIDER_CLAUDE))
        assertEquals(1, ProviderPresets.postProcessingIndexOf("  ", PostProcessingPreferences.PROVIDER_OPENAI))
    }

    @Test fun `an entered post-processing service takes precedence over the form format`() {
        assertEquals(2, ProviderPresets.postProcessingIndexOf(
            "https://openrouter.ai/api/v1", PostProcessingPreferences.PROVIDER_CLAUDE
        ))
        assertEquals(0, ProviderPresets.postProcessingIndexOf(
            PostProcessingPreferences.DEFAULT_CLAUDE_ENDPOINT, PostProcessingPreferences.PROVIDER_OPENAI
        ))
    }

    @Test fun `custom post-processing service never displays a built-in preset`() {
        assertEquals(-1, ProviderPresets.postProcessingIndexOf(
            "https://my-text-service.example/v1/messages", PostProcessingPreferences.PROVIDER_CLAUDE
        ))
        assertEquals(-1, ProviderPresets.postProcessingIndexOf(
            "https://api.anthropic.com.example/v1/messages", PostProcessingPreferences.PROVIDER_CLAUDE
        ))
    }

    @Test fun `Mistral speech preset uses Mini Transcribe 3 at the file transcription endpoint`() {
        val preset = ProviderPresets.speechToText.single { it.name == "Mistral" }
        assertEquals("https://api.mistral.ai/v1/audio/transcriptions", preset.endpoint)
        assertEquals("voxtral-mini-transcribe-3-0", preset.model)
    }

    @Test fun `OpenRouter speech preset uses a namespaced transcription model`() {
        val preset = ProviderPresets.speechToText.single { it.name == "OpenRouter" }
        assertEquals("openai/whisper-large-v3-turbo", preset.model)
        assertEquals(preset.model, ProviderPresets.openRouterSpeechModels.first().id)
        assertTrue(ProviderPresets.openRouterSpeechModels.all { it.name.isNotBlank() && it.id.contains('/') })
    }

    @Test fun `every preset address is a complete request path for its dialect`() {
        ProviderPresets.speechToText.forEach {
            val expected = if (it.name == "Google Gemini") "/chat/completions" else "/audio/transcriptions"
            assertTrue(it.name, it.endpoint.endsWith(expected))
        }
        ProviderPresets.postProcessing.forEach { p ->
            val expected = if (p.provider == PostProcessingPreferences.PROVIDER_CLAUDE) "/messages" else "/chat/completions"
            assertTrue(p.name, p.endpoint.endsWith(expected))
            assertEquals(p.name, p.provider, PostProcessingPreferences.providerFor(p.endpoint))
        }
    }
}
