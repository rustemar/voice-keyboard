package com.tyraen.voicekeyboard.feature.postprocessing

import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences
import com.tyraen.voicekeyboard.core.config.ProviderPresets
import org.junit.Assert.*
import org.junit.Test

class PostProcessingFormTest {
    private val saved = PostProcessingPreferences(
        provider = PostProcessingPreferences.PROVIDER_OPENAI,
        apiKey = "test",
        translateLang = "fa",
        translateModel = "custom",
        localConsent = "existing"
    )

    @Test fun onlyExactPresetsCanHideTheAddressAndFormat() {
        assertEquals(1, saved.exactPresetIndex())
        for ((index, preset) in ProviderPresets.postProcessing.withIndex()) {
            val prefs = saved.copy(provider = checkNotNull(preset.provider), endpoint = preset.endpoint)
            assertEquals(index, prefs.exactPresetIndex())
            for (endpoint in listOf(
                preset.endpoint.replace("https:", "http:"),
                preset.endpoint + "?v=1",
                preset.endpoint.replace("/v1/", "/v1beta/") + "/custom",
                preset.endpoint.replace(".com/", ".com:8000/") + "/"
            )) {
                assertEquals(-1, prefs.copy(endpoint = endpoint).exactPresetIndex())
            }
        }
        assertEquals(-1, saved.copy(endpoint = PostProcessingPreferences.DEFAULT_CLAUDE_ENDPOINT).exactPresetIndex())
    }

    @Test fun restoreDraftAcrossSwitchWritesButNeverAcrossAReplacementConnectionOrMode() {
        val fields = saved.copy(apiKey = "draft-key", endpoint = "https://example.test/v1", model = "draft")
        val draft = PostProcessingForm(saved, false, true, fields, "۰٫")
        assertTrue(draft.canRestore(saved, false))
        assertTrue(draft.canRestore(saved.copy(
            enabled = true, terminalVisible = true, contextEnabled = true, localConsent = ""
        ), false))
        assertFalse(draft.canRestore(saved, true))
        assertFalse(draft.canRestore(saved.copy(apiKey = "imported"), false))
        assertFalse(draft.canRestore(saved.copy(endpoint = "https://other.test/v1"), false))
        assertFalse(draft.canRestore(saved.copy(translateModel = "imported"), false))
        assertEquals("۰٫", draft.temperatureText)
        assertTrue(draft.hasChanges())
    }

    @Test fun visibleDefaultsDoNotCountAsUnsavedOverrides() {
        val fields = saved.copy(
            promptFix = saved.resolvedPromptFix(),
            promptShorten = saved.resolvedPromptShorten(),
            promptEmoji = saved.resolvedPromptEmoji(),
            promptSuffix = saved.resolvedPromptSuffix()
        )
        for (local in listOf(false, true)) {
            val form = PostProcessingForm(saved, local, false, fields, "0,3")
            assertFalse(form.hasChanges())
            assertEquals(saved, form.preferences())
        }
    }

    @Test fun localFormOnlyChangesTheSharedFieldsAndNeverUsesDraftGrantsOrSwitches() {
        val edited = saved.copy(
            apiKey = " new ", model = " new-model ", promptFix = " New fix ",
            enabled = true, terminalVisible = true, contextEnabled = true,
            localConsent = "draft", promptEmoji = "draft", translateLang = "de", translateModel = ""
        )
        val local = PostProcessingForm(saved, true, false, edited, "۰٫۷")
        assertEquals(saved.copy(
            apiKey = "new", model = "new-model", promptFix = "New fix", temperature = .7f
        ), local.preferences())
        assertFalse(saved.permitsLocalRequest(local.preferences()))
        val server = PostProcessingForm(saved, false, false, edited, "۰٫۷")
        assertEquals(local.preferences().copy(
            promptEmoji = "draft", translateLang = "de", translateModel = ""
        ), server.preferences())
    }

    @Test fun clearedPromptAndTranslationOverrideCanBeSavedAfterRotation() {
        val original = saved.copy(promptFix = "my prompt")
        val cleared = original.copy(promptFix = "", translateModel = "")
        val form = PostProcessingForm(original, false, false, cleared, "0.3")
        assertTrue(form.hasChanges())
        assertEquals("", form.fields.promptFix)
        assertEquals(cleared, form.preferences())
    }
}
