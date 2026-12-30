package com.tyraen.voicekeyboard.core.config

import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences.Companion.PROVIDER_CLAUDE
import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences.Companion.PROVIDER_OPENAI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PostProcessingPreferencesTest {

    @Test fun `temperature accepts Persian decimal input and preserves the numeric limits`() {
        for (input in listOf("۰٫۷", "٠٫٧", " ۰.۷ ", "0.7", "0,7")) {
            assertEquals(input, 0.7f, PostProcessingPreferences.parseTemperature(input), 0f)
        }
        assertEquals(2f, PostProcessingPreferences.parseTemperature("۲٫۵"), 0f)
        for (input in listOf("۰٫۷٫۵", "NaN", "")) {
            assertEquals(0.3f, PostProcessingPreferences.parseTemperature(input), 0f)
        }
    }

    @Test fun `blank model on direct OpenAI resolves to Luna and preserves the translation default`() {
        for (endpoint in listOf("", "api.openai.com/v1", PostProcessingPreferences.DEFAULT_OPENAI_ENDPOINT)) {
            val prefs = PostProcessingPreferences(provider = PROVIDER_OPENAI, endpoint = endpoint)
            assertEquals("gpt-6-luna", prefs.resolvedModel())
            assertEquals("gpt-4o", prefs.resolvedTranslateModel())
            assertEquals("gpt-4o-mini", prefs.copy(model = "gpt-4o-mini").resolvedModel())
        }
    }

    @Test fun `compatible endpoints retain their previous defaults and explicit model IDs`() {
        for (endpoint in listOf("https://openrouter.ai/api/v1", "https://api.openai.com.example/v1")) {
            val prefs = PostProcessingPreferences(provider = PROVIDER_OPENAI, endpoint = endpoint)
            assertEquals("gpt-4o-mini", prefs.resolvedModel())
            assertEquals("openai/gpt-4o-mini", prefs.copy(model = "openai/gpt-4o-mini").resolvedModel())
        }
        assertEquals("claude-sonnet-4-6", PostProcessingPreferences(provider = PROVIDER_CLAUDE).resolvedModel())
    }

    @Test fun `blank endpoint resolves to the provider default`() {
        assertEquals(PostProcessingPreferences.DEFAULT_OPENAI_ENDPOINT, PostProcessingPreferences(provider = PROVIDER_OPENAI).resolvedEndpoint())
        assertEquals(PostProcessingPreferences.DEFAULT_CLAUDE_ENDPOINT, PostProcessingPreferences(provider = PROVIDER_CLAUDE).resolvedEndpoint())
    }

    @Test fun `a pasted base url is completed with the provider's request path`() {
        assertEquals(
            "https://openrouter.ai/api/v1/chat/completions",
            PostProcessingPreferences(provider = PROVIDER_OPENAI, endpoint = "https://openrouter.ai/api/v1").resolvedEndpoint()
        )
        assertEquals(
            "https://proxy.example/v1/messages",
            PostProcessingPreferences(provider = PROVIDER_CLAUDE, endpoint = "proxy.example/v1/").resolvedEndpoint()
        )
    }

    @Test fun `the request path names the provider`() {
        assertEquals(PROVIDER_OPENAI, PostProcessingPreferences.providerFor("https://openrouter.ai/api/v1/chat/completions"))
        assertEquals(PROVIDER_CLAUDE, PostProcessingPreferences.providerFor("https://proxy.example/v1/messages"))
    }

    @Test fun `a known host names the provider when the path does not`() {
        assertEquals(PROVIDER_OPENAI, PostProcessingPreferences.providerFor("https://openrouter.ai/api/v1"))
        assertEquals(PROVIDER_OPENAI, PostProcessingPreferences.providerFor("api.groq.com/openai/v1"))
        assertEquals(PROVIDER_CLAUDE, PostProcessingPreferences.providerFor("https://api.anthropic.com/v1"))
    }

    @Test fun `an unknown address or a blank one names nobody`() {
        assertNull(PostProcessingPreferences.providerFor("https://proxy.example/v1"))
        assertNull(PostProcessingPreferences.providerFor(""))
    }

    @Test fun `an explicit translation model always wins`() {
        val p = PostProcessingPreferences(provider = PROVIDER_OPENAI, endpoint = "https://openrouter.ai/api/v1", model = "openai/gpt-4o-mini", translateModel = "anthropic/claude-sonnet-4.6")
        assertEquals("anthropic/claude-sonnet-4.6", p.resolvedTranslateModel())
    }

    @Test fun `on the provider's own api translation uses the stronger default`() {
        assertEquals("gpt-4o", PostProcessingPreferences(provider = PROVIDER_OPENAI, model = "gpt-4o-mini").resolvedTranslateModel())
        assertEquals(
            "gpt-4o",
            PostProcessingPreferences(provider = PROVIDER_OPENAI, endpoint = "https://api.openai.com/v1", model = "gpt-4.1-mini").resolvedTranslateModel()
        )
        assertEquals("claude-sonnet-4-6", PostProcessingPreferences(provider = PROVIDER_CLAUDE).resolvedTranslateModel())
    }

    @Test fun `on a custom endpoint translation reuses the configured model`() {
        val p = PostProcessingPreferences(provider = PROVIDER_OPENAI, endpoint = "https://openrouter.ai/api/v1", model = "openai/gpt-4o-mini")
        assertEquals("openai/gpt-4o-mini", p.resolvedTranslateModel())
    }

    @Test fun `on a custom endpoint with no model at all the default is the only option left`() {
        val p = PostProcessingPreferences(provider = PROVIDER_OPENAI, endpoint = "https://openrouter.ai/api/v1")
        assertEquals("gpt-4o", p.resolvedTranslateModel())
    }

    @Test fun `a prompt equal to the current default is stored blank`() {
        assertEquals("", PostProcessingPreferences.normalizePrompt(PostProcessingPreferences.DEFAULT_PROMPT_FIX, PostProcessingPreferences.DEFAULT_PROMPT_FIX))
        assertEquals("", PostProcessingPreferences.normalizePrompt("  " + PostProcessingPreferences.DEFAULT_PROMPT_EMOJI + "\n", PostProcessingPreferences.DEFAULT_PROMPT_EMOJI))
    }

    @Test fun `a prompt equal to a legacy default is stored blank too`() {
        for (legacy in PostProcessingPreferences.LEGACY_DEFAULT_PROMPTS) {
            assertEquals("", PostProcessingPreferences.normalizePrompt(legacy, PostProcessingPreferences.DEFAULT_PROMPT_FIX))
        }
    }

    @Test fun `a custom prompt survives normalization`() {
        assertEquals("Be brief.", PostProcessingPreferences.normalizePrompt(" Be brief. ", PostProcessingPreferences.DEFAULT_PROMPT_FIX))
        assertEquals("", PostProcessingPreferences.normalizePrompt("", PostProcessingPreferences.DEFAULT_PROMPT_FIX))
    }

    @Test fun `only the unedited old emoji default follows the new rule on upgrade and restore`() {
        val old = "Add relevant emoji to the text sparingly — at most 30% of sentences should get an emoji, but always at least one. " +
            "Place emoji after sentence-ending punctuation (.!?) where they feel most natural and expressive. " +
            "For obvious humor or sarcasm use 2-3 laughing emoji. " +
            "Use only common everyday emoji. Do NOT change, rephrase, or shorten the text — only insert emoji."
        val restored = PostProcessingPreferences(promptEmoji = " $old\n", promptSuffix = old)
        assertEquals(PostProcessingPreferences.DEFAULT_PROMPT_EMOJI, restored.resolvedPromptEmoji())
        val upgraded = restored.withNormalizedPrompts()
        assertEquals("", upgraded.promptEmoji)
        assertEquals(old, upgraded.promptSuffix)
        val custom = old.replace("30%", "15%")
        val edited = restored.copy(promptEmoji = custom)
        assertEquals(custom, edited.resolvedPromptEmoji())
        assertEquals(custom, edited.withNormalizedPrompts().promptEmoji)
    }

    @Test fun `withNormalizedPrompts blanks only the default-repeating slots`() {
        val prefs = PostProcessingPreferences(
            promptFix = PostProcessingPreferences.DEFAULT_PROMPT_FIX,
            promptShorten = "Keep it short.",
            promptEmoji = PostProcessingPreferences.LEGACY_DEFAULT_PROMPTS.first { it.startsWith("Add 1") },
            promptSuffix = PostProcessingPreferences.DEFAULT_PROMPT_SUFFIX
        ).withNormalizedPrompts()
        assertEquals("", prefs.promptFix)
        assertEquals("Keep it short.", prefs.promptShorten)
        assertEquals("", prefs.promptEmoji)
        assertEquals("", prefs.promptSuffix)
        assertEquals(PostProcessingPreferences.DEFAULT_PROMPT_FIX, prefs.resolvedPromptFix())
    }
}
