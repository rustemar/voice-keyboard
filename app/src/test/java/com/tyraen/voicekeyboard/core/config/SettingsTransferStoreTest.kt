package com.tyraen.voicekeyboard.core.config

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.tyraen.voicekeyboard.feature.vocabulary.TextDictionary
import com.tyraen.voicekeyboard.feature.vocabulary.TextReplacementRules
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class SettingsTransferStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private val speechKey = stringPreferencesKey("api_key")
    private val registry = stringPreferencesKey("speech_endpoint_profiles")
    private val ppKey = stringPreferencesKey("pp_api_key")
    private val hints = stringPreferencesKey("vocabulary")
    private val update = booleanPreferencesKey("update_check_enabled")

    @Test fun `hiding the terminal clears active mode and revealing a legacy hidden toggle stays off`() {
        val visible = booleanPreferencesKey("pp_terminal_visible")
        val active = booleanPreferencesKey("pp_terminal_active")
        val data = mutablePreferencesOf(visible to true, active to true)
        PreferenceStore.writeTerminalVisibility(data, false)
        assertEquals(false, data[active])
        data[active] = true // Old versions could store an active mode with no button.
        PreferenceStore.writeTerminalVisibility(data, true)
        assertEquals(false, data[active])
    }

    @Test fun `import cannot turn on a hidden terminal`() {
        val data = mutablePreferencesOf()
        val connections = connections().copy(toggles = PreferenceStore.ToggleStates(terminalActive = true))
        PreferenceStore.writeTransfer(data, SettingsTransfer(connections = connections))
        assertEquals(false, data[booleanPreferencesKey("pp_terminal_active")])
    }

    private val dictionary = TransferDictionary(
        "Лея", "OpenStreetMap", listOf(TextReplacementRules.Rule("лес", "Лес"))
    )

    private fun connections(): TransferConnections {
        val first = TransferProfile("", "http://192.168.0.2:8000/v1/audio/transcriptions",
            "small", AudioUploadFormat.AUTO, SpeechAuthMode.API_KEY)
        val second = first.copy(name = "Local", model = "large", audioUploadFormat = AudioUploadFormat.WAV,
            authMode = SpeechAuthMode.NONE)
        val pp = PostProcessingPreferences(enabled = true, apiKey = "old-pp", promptFix = "Original prompt",
            translateLang = "de", contextEnabled = true)
        return TransferConnections(
            profiles = listOf(first, second),
            activeIndex = 1,
            languages = "en, ru",
            activeLanguage = "ru",
            prompt = "Style",
            postProcessing = TransferPostProcessing.from(pp),
            toggles = PreferenceStore.ToggleStates(fixActive = true, translateActive = true)
        )
    }

    private val keyboard = TransferKeyboard(
        theme = "dark", interfaceLanguage = "ru", autoRecord = true, keepScreenOnWhileRecording = false,
        recordingSoundsEnabled = false, microphoneHapticsEnabled = true, addTrailingSpace = false,
        singleWordStripPunctuation = true, returnToPreviousKeyboard = true, silenceAutoStopEnabled = true,
        silenceAutoStopPauseMs = 900, autoSendAfterSilenceEnabled = false, savedActionsPosition = SavedActionsPosition.LEFT,
        compactTerminal = false, quickCorrectionEnabled = true, textActionsEnabled = true, quickCorrectionLayout = "de"
    )

    @Test fun savingAServerDraftKeepsTheLatestKeyboardOptionsAndLanguage() {
        val data = mutablePreferencesOf()
        PreferenceStore.writeTransfer(data, SettingsTransfer(keyboard = keyboard, connections = connections()))
        val profiles = EndpointProfiles.decode(data[registry]!!)
        val current = profiles.active
        val draft = UserPreferences(
            endpointProfileId = current.id, authMode = current.authMode, apiKey = "", endpoint = current.endpoint,
            model = "new-model", prompt = "new prompt", languages = "en, ru", activeLanguage = "en",
            autoRecord = false, addTrailingSpace = true, autoSendAfterSilenceEnabled = true
        )
        val language = stringPreferencesKey("active_language")
        val editedKeys = setOf(registry, stringPreferencesKey("prompt"))
        val before = data.asMap().filterKeys { it !in editedKeys }
        assertEquals("ru", PreferenceStore.writeConnection(data, profiles, draft))
        assertEquals(before, data.asMap().filterKeys { it !in editedKeys })
        assertEquals("new-model", EndpointProfiles.decode(data[registry]!!).active.model)
        assertEquals("new prompt", data[stringPreferencesKey("prompt")])

        // When the keyboard's choice is removed, follow the first remaining language or Auto.
        for ((codes, expected) in listOf("fr, en" to "fr", "" to "")) {
            PreferenceStore.writeConnection(data, profiles, draft.copy(languages = codes))
            assertEquals(expected, data[language])
        }
    }

    @Test fun localEditingRequiresExplicitConfirmationEvenAfterImportOfIdenticalKeys() {
        val data = mutablePreferencesOf()
        val request = PostProcessingPreferences(enabled = false, apiKey = "test-key", promptFix = "Edit this")
        PreferenceStore.writePostProcessing(data, request.copy(localConsent = "forged"))
        assertEquals("", PreferenceStore.postProcessing(data).localConsent)
        assertFalse(PreferenceStore.confirmLocalEditing(data, request, request.copy(apiKey = "")))
        assertTrue(PreferenceStore.confirmLocalEditing(data, request, request))
        val granted = PreferenceStore.postProcessing(data)
        assertTrue(granted.permitsLocalRequest(granted))
        assertFalse(granted.enabled)
        val exported = TransferPostProcessing.from(granted, includeApiKeys = true)
        assertEquals("", exported.toPreferences().localConsent)
        PreferenceStore.writeTransfer(data, SettingsTransfer(dictionary = dictionary, keyboard = keyboard))
        assertTrue(PreferenceStore.postProcessing(data).permitsLocalRequest(granted))
        val base = connections()
        PreferenceStore.writeTransfer(data, SettingsTransfer(connections = base.copy(
            profiles = base.profiles.map { TransferProfile.from(it.newProfile(), includeApiKeys = true) },
            postProcessing = exported
        )))
        assertFalse(PreferenceStore.postProcessing(data).permitsLocalRequest(granted))
        assertFalse(PreferenceStore.confirmLocalEditing(data, granted, granted))
        assertTrue(PreferenceStore.confirmLocalEditing(data, request, request))
        assertFalse(PreferenceStore.postProcessing(data).permitsLocalRequest(granted))
    }

    @Test fun localEditingKeepsTheTranslationOverrideOnlyForTheOriginalService() {
        val data = mutablePreferencesOf()
        val a = PostProcessingPreferences(apiKey = "test-key", endpoint = "https://a.test/v1/messages",
            translateModel = "private-model")
        PreferenceStore.writePostProcessing(data, a)
        assertTrue(PreferenceStore.confirmLocalEditing(data, a, a.copy(promptFix = "Edit")))
        val same = PreferenceStore.postProcessing(data)
        assertEquals("private-model", same.resolvedTranslateModel())
        val b = same.copy(endpoint = "https://b.test/v1/messages", model = "second")
        assertTrue(PreferenceStore.confirmLocalEditing(data, same, b))
        val switched = PreferenceStore.postProcessing(data)
        assertEquals("", switched.translateModel)
        assertEquals("second", switched.resolvedTranslateModel())
    }

    @Test fun changingAndRestoringSharedFieldsCannotReactivateAnOldCapture() {
        val p = PostProcessingPreferences(apiKey = "test-key", endpoint = "https://text.test/v1/messages")
        for (changed in listOf(p.copy(model = "other"), p.copy(endpoint = p.endpoint + "/path"),
            p.copy(provider = "openai"), p.copy(apiKey = "another"), p.copy(promptFix = "other"),
            p.copy(temperature = .8f))) {
            val data = mutablePreferencesOf()
            assertTrue(PreferenceStore.confirmLocalEditing(data, PostProcessingPreferences(), p))
            val granted = PreferenceStore.postProcessing(data)
            assertFalse(changed.copy(localConsent = granted.localConsent).permitsLocalRequest(granted))
            PreferenceStore.writePostProcessing(data, granted.copy(enabled = true, contextEnabled = true))
            assertTrue(PreferenceStore.postProcessing(data).permitsLocalRequest(granted))
            PreferenceStore.writePostProcessing(data, changed)
            PreferenceStore.writePostProcessing(data, granted)
            assertEquals("", PreferenceStore.postProcessing(data).localConsent)
        }
    }

    @Test fun `automatic placement clears a previous physical override and partial transfers leave it alone`() {
        val key = booleanPreferencesKey("saved_actions_left")
        val data = mutablePreferencesOf()
        assertEquals(SavedActionsPosition.AUTO, SavedActionsPosition.fromOverride(data[key]))
        for ((left, side) in listOf(false to SavedActionsPosition.RIGHT, true to SavedActionsPosition.LEFT)) {
            data[key] = left
            assertEquals(side, SavedActionsPosition.fromOverride(data[key]))
            PreferenceStore.writeTransfer(data, SettingsTransfer(dictionary = dictionary))
            assertEquals(left, data[key])
            PreferenceStore.writeTransfer(data, SettingsTransfer(keyboard = keyboard.copy(
                savedActionsPosition = SavedActionsPosition.AUTO
            )))
            assertNull(data[key])
            PreferenceStore.writeTransfer(data, SettingsTransfer(keyboard = keyboard.copy(savedActionsPosition = side)))
            assertEquals(left, data[key])
        }
    }

    @Test fun `dictionary and keyboard imports preserve unselected values and local consent`() {
        val data = mutablePreferencesOf(speechKey to "legacy", registry to "untouched", ppKey to "pp",
            update to false, booleanPreferencesKey("mic_disclosure_accepted") to true)
        val initial = data.asMap().toMap()
        PreferenceStore.writeTransfer(data, SettingsTransfer(dictionary = dictionary)) {
            error("A dictionary import must leave connection checks alone")
        }
        assertEquals(dictionary.recognitionHints, data[hints])
        assertEquals(dictionary.postProcessingVocabulary, data[stringPreferencesKey("postprocessing_vocabulary")])
        val encodedRules = data[stringPreferencesKey("text_replacements")]!!
        assertEquals(dictionary.replacements, TextDictionary.decodeRules(encodedRules))
        assertEquals(initial, data.asMap().filterKeys { it in initial })
        assertNull(data[booleanPreferencesKey("auto_record")])

        val afterDictionary = data.asMap().toMap()
        PreferenceStore.writeTransfer(data, SettingsTransfer(keyboard = keyboard))
        assertEquals(afterDictionary, data.asMap().filterKeys { it in afterDictionary })
        assertEquals(900, data[intPreferencesKey("silence_auto_stop_pause_ms")])
        assertEquals(true, data[booleanPreferencesKey("saved_actions_left")])
        assertEquals(false, data[RecordingFeedbackMigration.SOUNDS_ENABLED])
        assertEquals(true, data[RecordingFeedbackMigration.HAPTICS_ENABLED])
    }

    @Test fun `transfer omits keys by default and never includes dormant keyless credentials`() {
        val profile = connections().profiles.first().newProfile().copy(apiKey = "speech-secret")
        val pp = PostProcessingPreferences(apiKey = "text-secret")
        assertNull(TransferProfile.from(profile).apiKey)
        assertNull(TransferPostProcessing.from(pp).apiKey)
        assertFalse(connections().includesApiKeys)

        val keyless = profile.copy(authMode = SpeechAuthMode.NONE)
        val exported = TransferProfile.from(keyless, includeApiKeys = true)
        assertEquals(TransferApiKey(""), exported.apiKey)
        assertEquals("", exported.newProfile().apiKey)
    }

    @Test fun `opted in import restores keys with their own providers and creates fresh IDs`() {
        val base = connections()
        val active = base.profiles.first().newProfile().copy(apiKey = "active-secret")
        val inactive = active.copy(id = "inactive", name = "Other", apiKey = "inactive-secret")
        val keyless = base.profiles.last().newProfile().copy(apiKey = "dormant-secret")
        val source = listOf(inactive, active, keyless)
        val settings = SettingsTransfer(connections = base.copy(
            profiles = source.map { TransferProfile.from(it, includeApiKeys = true) },
            activeIndex = 1,
            postProcessing = TransferPostProcessing.from(
                PostProcessingPreferences(enabled = true, apiKey = "text-secret"), includeApiKeys = true
            )
        ))
        assertTrue(settings.connections!!.includesApiKeys)
        assertFalse(settings.toString().contains("-secret"))
        val existing = source.map { it.copy(apiKey = "unrelated-key") }
        val data = mutablePreferencesOf(
            registry to EndpointProfiles(existing, active.id).encode(),
            speechKey to "old-legacy", ppKey to "old-pp"
        )
        val pending = mutableListOf<String>()
        PreferenceStore.writeTransfer(data, settings) { ids ->
            assertEquals(active.id, EndpointProfiles.decode(data[registry]!!).activeId)
            pending.addAll(ids)
        }
        val imported = EndpointProfiles.decode(data[registry]!!)
        assertEquals(imported.profiles.map { it.id }, pending)
        assertEquals("active-secret", imported.active.apiKey)
        assertEquals(listOf("inactive-secret", "active-secret", ""), imported.profiles.map { it.apiKey })
        assertEquals(SpeechAuthMode.NONE, imported.profiles.last().authMode)
        assertEquals("text-secret", data[ppKey])
        assertNull(data[speechKey])
        assertTrue(imported.profiles.none { profile -> source.any { it.id == profile.id } })
    }

    @Test fun `connection import without keys clears every credential and old queue identity even on repeat`() {
        val transfer = SettingsTransfer(connections = connections())
        val original = transfer.connections!!.profiles.first().newProfile()
            .copy(id = EndpointProfile.DEFAULT_ID, apiKey = "old-active")
        val inactive = original.copy(id = "inactive", apiKey = "old-inactive")
        val profiles = EndpointProfiles(listOf(original, inactive), original.id)
        val data = mutablePreferencesOf(registry to profiles.encode(), speechKey to "old-legacy",
            ppKey to "old-pp", hints to "keep", update to true)
        val oldIds = profiles.profiles.map { it.id }.toMutableSet()
        repeat(2) {
            PreferenceStore.writeTransfer(data, transfer)
            val imported = EndpointProfiles.decode(data[registry]!!)
            assertEquals(2, imported.profiles.size)
            for (profile in imported.profiles) {
                assertTrue(oldIds.add(profile.id))
                assertEquals("", profile.apiKey)
            }
            assertEquals("Local", imported.active.name)
            assertEquals(SpeechAuthMode.NONE, imported.active.authMode)
            assertEquals(AudioUploadFormat.WAV, imported.active.audioUploadFormat)
            assertEquals(SpeechAuthMode.API_KEY, imported.profiles.first().authMode)
            assertFalse(data[registry]!!.contains("old-"))
            assertNull(data[speechKey])
            assertEquals("", data[ppKey])
            assertEquals("ru", data[stringPreferencesKey("active_language")])
            assertEquals("Original prompt", data[stringPreferencesKey("pp_prompt_fix")])
            assertEquals(true, data[booleanPreferencesKey("pp_translate_active")])
            assertEquals("keep", data[hints])
            assertEquals(true, data[update])
        }
    }

    @Test fun `damaged stored profiles block replacement before any import side effects`() {
        val transfer = SettingsTransfer(dictionary = dictionary, keyboard = keyboard, connections = connections())
        val legacy = mutablePreferencesOf(speechKey to "old-key")
        assertNull(PreferenceStore.storedEndpointProfiles(legacy))
        for (data in listOf(
            mutablePreferencesOf(registry to "{", speechKey to "old-key", hints to "old words"),
            mutablePreferencesOf(booleanPreferencesKey(registry.name) to false)
        )) {
            val before = data.asMap().toMap()
            assertThrows(IOException::class.java) { PreferenceStore.storedEndpointProfiles(data) }
            assertThrows(IOException::class.java) {
                PreferenceStore.writeTransfer(data, transfer) { error("Unexpected pending check") }
            }
            assertEquals(before, data.asMap())
        }
    }

    @Test fun `failed pending check persistence aborts the whole import`() = runTest {
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope,
            produceFile = { temporary.root.resolve("settings.preferences_pb") })
        val before = store.edit {
            it[hints] = "original"
            it[speechKey] = "original-key"
        }
        val transfer = SettingsTransfer(dictionary = dictionary, connections = connections())
        val failure = IllegalStateException("Cannot save pending checks")
        val error = runCatching {
            store.edit { data -> PreferenceStore.writeTransfer(data, transfer) { throw failure } }
        }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
        assertEquals(failure.message, error?.message)
        assertEquals(before, store.data.first())
    }

    @Test fun `a bad connection section cannot overwrite the dictionary in the same import`() = runTest {
        val store = PreferenceDataStoreFactory.create(scope = backgroundScope,
            produceFile = { temporary.root.resolve("settings.preferences_pb") })
        val before = store.edit {
            it[hints] = "original"
            it[speechKey] = "original-key"
        }
        val transfer = SettingsTransfer(dictionary = dictionary, connections = connections().copy(activeIndex = 2))
        val error = runCatching { store.edit { PreferenceStore.writeTransfer(it, transfer) } }.exceptionOrNull()
        assertTrue(error is IllegalArgumentException)
        assertEquals(before, store.data.first())
    }
}
