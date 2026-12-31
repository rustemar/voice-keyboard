package com.tyraen.voicekeyboard.feature.setup

import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.feature.update.UpdateChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTest {
    @Test fun wordsMayMatchTheLocalizedLabelOrItsParentInEitherOrder() {
        assertTrue(matchesSetting("  ЯЗЫК   клави ", "Язык интерфейса", "Клавиатура и внешний вид"))
        assertTrue(matchesSetting("backup key", "Speech-to-text API key", "Servers and backup"))
        assertFalse(matchesSetting("backup termux", "Speech-to-text API key", "Servers and backup"))
        assertTrue(matchesSetting("", "主题", "键盘"))
    }

    @Test fun modelGestureAndProviderNamesFindOnlyTheirOwnSettings() {
        val models = settingKeywords(R.string.guide_models) { "Офлайн на телефоне" }
        val gestures = settingKeywords(R.string.typing_glide) { "свайп жесты" }
        val providers = settingKeywords(R.string.preset_label) { error("Only built-in names") }
        for (engine in listOf("Whisper", "GigaAM", "Parakeet", "TinyASR", "Transcribe", "Nano")) {
            assertTrue(matchesSetting("офлайн $engine", "Модели", "Язык", models))
            assertFalse(matchesSetting(engine, "Набор", "Клавиатура", gestures))
        }
        assertTrue(matchesSetting("СВАЙП", "Набор", "Клавиатура", gestures))
        assertTrue(matchesSetting("Gemini", "Провайдер", "Сервер", providers))
        assertFalse(matchesSetting("TinyASR", "Провайдер", "Сервер", providers))
        assertEquals("", settingKeywords(R.string.settings_api_key) { error("Never read a field") })
    }

    @Test fun livePreviewOpensTheActiveModelCardOnlyWhenSupported() {
        for (local in listOf(null, false, true)) for (supported in listOf(false, true)) {
            val links = settingLinks(GuideMode(local, serverReady = true), true, UpdateChannel.STABLE,
                supportsLiveDraft = supported) { true }
            val drafts = links.filter { it.title == R.string.live_draft }
            if (local == true && supported) {
                val models = links.single { it.title == R.string.guide_models }
                assertEquals(models.copy(title = R.string.live_draft, parent = models.title), drafts.single())
                assertEquals(GuidePage.HOME, drafts.single().page)
                assertEquals(0, drafts.single().target)
            } else assertTrue(drafts.isEmpty())
        }
    }

    @Test fun draftSearchMatchesLocalizedPreviewAndTinyAsr() {
        val keywords = settingKeywords(R.string.live_draft) {
            when (it) {
                R.string.live_draft_label -> "Черновик"
                R.string.search_live_draft_terms -> "предпросмотр в реальном времени"
                else -> error("Only public labels")
            }
        }
        for (query in listOf("TinyASR черновик", "ПРЕДПРОСМОТР", "live preview", "draft")) {
            assertTrue(matchesSetting(query, "Черновик при диктовке", "Модели на телефоне", keywords))
        }
        assertFalse(matchesSetting("Whisper", "Черновик при диктовке", "Модели на телефоне", keywords))
    }

    @Test fun savedTextButtonsAreSearchableByEitherPhysicalSide() {
        val links = settingLinks(GuideMode(localEnabled = true, serverReady = false), true, UpdateChannel.STABLE) { true }
        val link = links.single { it.title == R.string.settings_saved_actions_position }
        assertEquals(GuidePage.KEYBOARD, link.page)
        assertEquals(R.id.spinnerSavedActions, link.target)
        val keywords = settingKeywords(link.title) {
            when (it) {
                R.string.settings_saved_actions_left -> "Слева"
                R.string.settings_saved_actions_right -> "Справа"
                else -> error("Unexpected keyword")
            }
        }
        for (side in listOf("слева", "справа")) {
            assertTrue(matchesSetting("кнопок $side", "Расположение кнопок в сохранённых текстах", "Клавиатура", keywords))
        }
    }

    @Test fun localModeKeepsProfileEditingAndHidesServerOnlyToolsEvenWithSavedKeys() {
        val links = settingLinks(GuideMode(localEnabled = true, serverReady = true), true, UpdateChannel.PREVIEW) { true }
        assertTrue(links.any { it.target == R.id.btnCheckUpdate })
        assertFalse(links.any { it.target == R.id.switchUpdateCheck })
        assertTrue(links.any { it.title == R.string.guide_models })
        assertEquals(GuidePage.PROFILES, links.single { it.title == R.string.settings_language }.page)
        assertTrue(links.any { it.target == R.id.btnVocabulary })
        assertTrue(links.any { it.title == R.string.local_pp_send && it.target == R.id.btnPostProcessing })
        assertFalse(links.any { it.target == R.id.setupServerTest ||
            it.title == R.string.dictionary_section_postprocessing || it.title == R.string.dictionary_section_recognition })
        assertFalse(links.any { it.title == R.string.text_actions_beta_title || it.title == R.string.terminal_compact_show })
    }

    @Test fun serverTestRequiresAReadyServerAndDeviceOnlyActionsRequireTheEngine() {
        for (local in listOf(null, false)) for (ready in listOf(true, false)) {
            val links = settingLinks(GuideMode(local, ready), true, UpdateChannel.STABLE) { true }
            assertEquals(ready, links.any { it.target == R.id.setupServerTest && it.expand == R.id.btnDiagnostics })
            assertEquals(local != null, links.any { it.title == R.string.guide_models })
            assertTrue(links.any { it.title == R.string.typing_glide })
            assertTrue(links.any { it.title == R.string.typing_letters })
            assertTrue(links.any { it.target == R.id.btnCheckUpdate })
            assertTrue(links.any { it.target == R.id.switchUpdateCheck })
            assertTrue(links.any { it.target == R.id.btnPostProcessing })
        }
    }

    @Test fun hiddenOptionsOpenTheirPrerequisiteOrStayOutOfResults() {
        val mode = GuideMode(localEnabled = false, serverReady = true)
        val hidden = settingLinks(mode, true, UpdateChannel.STABLE) { false }
        assertFalse(hidden.any { it.target in setOf(R.id.switchNoApiKey, R.id.editApiKey, R.id.btnPrivateCa) })
        assertEquals(R.id.switchSilenceAutoStop,
            hidden.single { it.title == R.string.settings_auto_send_after_silence }.target)
        val shown = settingLinks(mode, true, UpdateChannel.STABLE) { true }
        assertEquals(R.id.switchAutoSendAfterSilence,
            shown.single { it.title == R.string.settings_auto_send_after_silence }.target)
        for (id in listOf(R.id.btnPrivateCa, R.id.editPrompt, R.id.editEndpoint, R.id.editModel, R.id.spinnerAudioUploadFormat)) {
            assertEquals(R.id.btnRecognitionDetails, shown.single { it.target == id }.expand)
        }
    }

    @Test fun updateActionsOpenTheirOwnPageAndRespectTheUpdateChannel() {
        for (combined in listOf(false, true)) for (channel in UpdateChannel.entries) {
            val links = settingLinks(GuideMode(true, false), combined, channel) { true }
            val updates = links.filter { it.page == GuidePage.ABOUT }
            val expected = buildSet {
                if (combined) add(R.id.btnCheckUpdate)
                if (combined && channel == UpdateChannel.STABLE) add(R.id.switchUpdateCheck)
            }
            assertEquals(expected, updates.map { it.target }.toSet())
            assertTrue(updates.all { it.parent == R.string.settings_section_about })
        }
    }

    @Test fun textSettingsMatchTheCurrentSpeechRoute() {
        for (local in listOf(null, false, true)) {
            val links = settingLinks(GuideMode(local, serverReady = true), true, UpdateChannel.STABLE) { true }
            val text = links.filter { it.target == R.id.btnPostProcessing }
            assertTrue(text.all { it.page == GuidePage.TEXT })
            assertTrue(text.any { it.title == R.string.pp_prompts_title })
            assertEquals(local == true, text.any { it.title == R.string.local_pp_send })
            for (id in listOf(R.string.pp_translate_title, R.string.pp_context_enable, R.string.pp_terminal_visible)) {
                assertEquals(local != true, text.any { it.title == id })
            }
        }
        val words = settingKeywords(R.string.pp_open_settings) { "Ключ API" }
        assertTrue(matchesSetting("ключ Claude", "Постобработка", "Текст", words))
    }

    @Test fun typingResultsIdentifyTheIndividualSwitches() {
        val links = settingLinks(GuideMode(true, false), true, UpdateChannel.STABLE) { true }
        for ((title, target) in mapOf(
            R.string.qc_beta_title to R.id.switchQuickCorrection,
            R.string.typing_glide to R.id.switchGestureTyping,
            R.string.typing_capitalize to R.id.switchCapitalizeSentences,
            R.string.typing_letters to R.id.switchLettersFirst
        )) {
            val link = links.single { it.title == title }
            assertEquals(GuidePage.KEYBOARD, link.page)
            assertEquals(target, link.target)
        }
    }
}
