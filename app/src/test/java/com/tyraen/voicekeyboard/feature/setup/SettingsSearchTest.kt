package com.tyraen.voicekeyboard.feature.setup

import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.feature.update.UpdateChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTest {
    private val localLinks = settingLinks(GuideMode(true, true), true, UpdateChannel.STABLE,
        supportsLiveDraft = true, supportsRecognition = true, localReady = true) { true }

    private fun search(vararg labels: Pair<Int, String>): SettingsIndex {
        val strings = labels.toMap()
        return SettingsIndex(localLinks, { strings[it].orEmpty() })
    }

    @Test fun wordsMayMatchTheLocalizedLabelOrItsParentInEitherOrder() {
        val index = search(
            R.string.settings_interface_language to "Язык интерфейса",
            R.string.settings_section_keyboard to "Клавиатура и оформление",
            R.string.settings_api_key to "Speech-to-text API key",
            R.string.guide_remote_profiles to "Servers and backup"
        )
        assertEquals(R.id.spinnerLanguage, index.search("  ЯЗЫК   клави ").single().target)
        assertEquals(R.id.editApiKey, index.search("backup key").single().target)
        assertTrue(index.search("backup termux").isEmpty())
        assertEquals(localLinks, index.search("  "))
        assertTrue(index.search("???").isEmpty())
    }

    @Test fun modelGestureAndProviderNamesFindOnlyTheirOwnSettings() {
        val index = search(R.string.search_model_terms to "Офлайн на телефоне", R.string.search_glide_terms to "свайп жесты")
        for (engine in listOf("Whisper", "GigaAM", "Parakeet", "Cohere", "Transcribe", "Nano")) {
            assertEquals(R.string.guide_models, index.search("офлайн $engine").single().title)
        }
        assertEquals(R.id.switchGestureTyping, index.search("СВАЙП").single().target)
        assertTrue(index.search("Gemini").any { it.title == R.string.preset_label })
        assertFalse(index.search("TinyASR").any { it.title == R.string.preset_label })
        val keyLabels = settingKeywords(R.string.settings_api_key) {
            when (it) {
                R.string.server_key_required -> "API key (required)"
                R.string.server_key_conditional -> "API key (if the server requires one)"
                else -> error("Only built-in labels")
            }
        }
        assertEquals("API key (required) API key (if the server requires one)", keyLabels)
    }

    @Test fun currentLabelsLegacyTermsAndEnglishDocumentationReachTheSameServerField() {
        val labels = mapOf(R.string.server_address_required to "Адрес сервера (обязательно)",
            R.string.settings_endpoint to "Адрес API")
        val english = mapOf(R.string.server_address_required to "Server address (required)",
            R.string.settings_endpoint to "API Endpoint")
        val index = SettingsIndex(localLinks, { labels[it].orEmpty() }, { english[it].orEmpty() })
        for (query in listOf("адрес сервера", "АДРЕС API", "Server address",
                "server   address (required)", "API Endpoint", "адрес endpoint")) {
            val hit = index.search(query).single()
            assertEquals(R.id.editEndpoint, hit.target)
            assertEquals(R.id.btnRecognitionDetails, hit.expand)
        }
    }

    @Test fun exactResultsBeatTitleFragmentsWhichBeatParentOnlyMatches() {
        val index = search(
            R.string.guide_speech to "Recording and pauses",
            R.string.settings_recording_sounds to "Recording sounds",
            R.string.settings_recording_sounds_preview to "Preview recording sounds",
            R.string.settings_silence_auto_stop to "Auto-stop on silence",
            R.string.settings_silence_auto_stop_pause to "Pause before stopping",
            R.string.search_pause_terms to "pause duration",
            R.string.search_auto_stop_terms to "autostop stop after a pause",
            R.string.settings_auto_send_after_silence to "Send after a pause"
        )
        assertEquals(R.id.seekSilenceAutoStopPause, index.search("pause").first().target)
        assertEquals(R.id.seekSilenceAutoStopPause, index.search("duration pause").single().target)
        assertEquals(R.id.switchRecordingSounds, index.search("recording sounds").first().target)
        for (q in listOf("AUTO STOP", "auto‑stop", "Auto_stop", "autostop", "silence")) {
            assertEquals(R.id.switchSilenceAutoStop, index.search(q).first().target)
        }
        assertEquals(localLinks, index.search(""))
    }

    @Test fun terminalAndCommonTaskNamesFindTheRelevantControl() {
        val index = search(
            R.string.pp_terminal to "Терминал",
            R.string.terminal_review_dictation to "Подтверждать вставку текста",
            R.string.search_editing_terms to "text editing редактирование текста",
            R.string.search_dictionary_terms to "personal dictionary личный словарь",
            R.string.settings_saved_actions_position to "Расположение кнопок в сохранённых текстах"
        )
        for (q in listOf("терминал", "Termux", "termius", "терминал вставку")) {
            val result = index.search(q).first()
            assertEquals(R.id.btnAdvancedSettings, result.target)
            assertEquals(R.id.switchReviewTerminalDictation, advancedSettingTarget(result.title, false))
        }
        assertEquals(R.id.btnPostProcessing, index.search("text editing").single().target)
        assertEquals(R.id.btnVocabulary, index.search("Personal Dictionary").single().target)
        assertEquals(R.id.spinnerSavedActions, index.search("сохраненных").single().target)
    }

    @Test fun localLanguageAndTrialRequireAnActiveLocalModel() {
        for (local in listOf(null, false, true)) for (ready in listOf(true, false)) {
            val links = settingLinks(GuideMode(local, true), true, UpdateChannel.STABLE, localReady = ready) { true }
            for (id in listOf(R.string.cd_dictation_language, R.string.guide_try)) {
                assertEquals(local == true && ready, links.any { it.title == id && it.page == GuidePage.HOME })
            }
        }
        val ru = mapOf(R.string.cd_dictation_language to "Язык диктовки",
            R.string.settings_language to "Языки диктовки", R.string.guide_models to "Модели на телефоне")
        val en = mapOf(R.string.cd_dictation_language to "Dictation language",
            R.string.settings_language to "Dictation Languages", R.string.guide_models to "On-device models")
        val index = SettingsIndex(localLinks, { ru[it].orEmpty() }, { en[it].orEmpty() })
        for (q in listOf("язык диктовки", "dictation language")) {
            assertEquals(R.string.cd_dictation_language, index.search(q).first().title)
        }
    }

    @Test fun livePreviewOpensTheActiveModelCardOnlyWhenSupported() {
        for (local in listOf(null, false, true)) for (supported in listOf(false, true)) {
            val links = settingLinks(GuideMode(local, serverReady = true), true, UpdateChannel.STABLE,
                supportsLiveDraft = supported, localReady = supported) { true }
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
        val index = search(R.string.live_draft_label to "Черновик",
            R.string.search_live_draft_terms to "предпросмотр в реальном времени")
        for (query in listOf("TinyASR черновик", "ПРЕДПРОСМОТР", "live preview", "draft")) {
            assertEquals(R.string.live_draft, index.search(query).single().title)
        }
        assertFalse(index.search("Whisper").any { it.title == R.string.live_draft })
    }

    @Test fun savedTextButtonsAreSearchableByEitherPhysicalSideOrAutomatic() {
        val index = search(R.string.settings_saved_actions_position to "Расположение кнопок в сохранённых текстах",
            R.string.settings_saved_actions_left to "Слева", R.string.settings_saved_actions_right to "Справа",
            R.string.settings_saved_actions_auto to "Автоматически")
        for (side in listOf("слева", "справа", "автоматически")) {
            val link = index.search("кнопок $side").single()
            assertEquals(GuidePage.KEYBOARD, link.page)
            assertEquals(R.id.spinnerSavedActions, link.target)
        }
    }

    @Test fun revokingLocalEditingRemainsDiscoverableAfterSwitchingToServerDictation() {
        val labels = mapOf(R.string.local_edit_stop to "Stop sending text")
        for (local in listOf(false, true)) for (editing in listOf(false, true)) {
            val links = settingLinks(GuideMode(local, true), true, UpdateChannel.STABLE, localEditing = editing) { true }
            val result = SettingsIndex(links, { labels[it].orEmpty() }).search("stop sending text")
            if (local || editing) {
                assertEquals(R.string.local_pp_send, result.single().title)
                assertEquals(R.id.btnPostProcessing, result.single().target)
            } else assertTrue(result.isEmpty())
        }
    }

    @Test fun foldingAccentsPreservesMeaningfulMarksInOtherScripts() {
        for ((label, different) in listOf("が" to "か", "и" to "й", "у" to "ў", "क" to "का")) {
            val index = search(R.string.settings_theme to label)
            assertEquals(R.id.spinnerTheme, index.search(label).single().target)
            assertTrue(index.search(different).isEmpty())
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
        assertFalse(hidden.any { it.target in setOf(R.id.switchNoApiKey, R.id.editApiKey,
            R.id.btnPrivateCa, R.id.btnOpenRouterModel) })
        assertEquals(R.id.switchSilenceAutoStop,
            hidden.single { it.title == R.string.settings_auto_send_after_silence }.target)
        val shown = settingLinks(mode, true, UpdateChannel.STABLE) { true }
        assertEquals(R.id.btnOpenRouterModel, shown.single { it.title == R.string.stt_openrouter_choose_model }.target)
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
        val index = search(R.string.pp_api_key to "Ключ API")
        assertEquals(R.id.btnPostProcessing, index.search("ключ Claude").single().target)
    }

    @Test fun typingResultsIdentifyTheIndividualSwitches() {
        val links = settingLinks(GuideMode(true, false), true, UpdateChannel.STABLE) { true }
        for ((title, target) in mapOf(
            R.string.qc_beta_title to R.id.switchQuickCorrection,
            R.string.typing_glide to R.id.switchGestureTyping,
            R.string.typing_capitalize to R.id.switchCapitalizeSentences,
            R.string.typing_letters to R.id.switchLettersFirst,
            R.string.clipboard_history_enable to R.id.switchClipboardHistory
        )) {
            val link = links.single { it.title == title }
            assertEquals(GuidePage.KEYBOARD, link.page)
            assertEquals(target, link.target)
        }
    }
}
