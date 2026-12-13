package com.tyraen.voicekeyboard.core.config

import com.tyraen.voicekeyboard.feature.vocabulary.TextReplacementRules.Rule
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SettingsTransferCodecTest {
    private val dictionary = TransferDictionary(
        "Майя\nAmélie", "용어 星🌟", listOf(Rule("good morning", "おはよう"), Rule("quote", "\"é\""))
    )
    private val keyboard = TransferKeyboard(
        theme = "dark", interfaceLanguage = "ru", autoRecord = false,
        keepScreenOnWhileRecording = true, recordingSoundsEnabled = false, microphoneHapticsEnabled = true,
        addTrailingSpace = false, singleWordStripPunctuation = true, returnToPreviousKeyboard = false,
        silenceAutoStopEnabled = true, silenceAutoStopPauseMs = 900, autoSendAfterSilenceEnabled = false,
        savedActionsLeft = true, compactTerminal = false, quickCorrectionEnabled = true,
        textActionsEnabled = false, quickCorrectionLayout = "be"
    )
    private val profiles = listOf(
        TransferProfile("Home", "http://192.168.1.5:8080/custom", "voice", AudioUploadFormat.WAV, SpeechAuthMode.NONE),
        TransferProfile("", "https://api.groq.com/openai/v1", "whisper", AudioUploadFormat.AUTO, SpeechAuthMode.API_KEY)
    )
    private val postProcessing = TransferPostProcessing.from(PostProcessingPreferences(
        apiKey = "pp-secret", temperature = 0.3f, promptFix = "a\nb", contextEnabled = true
    ))
    private val connections = TransferConnections(
        profiles, 1, "ru, es-419", "es-419", "A \"quoted\" prompt.", postProcessing,
        PreferenceStore.ToggleStates(fixActive = true, emojiActive = true)
    )
    private val all = SettingsTransfer(dictionary, keyboard, connections)

    private fun encode(transfer: SettingsTransfer) = SettingsTransferCodec.encode(transfer, listOf("pp-secret"))

    @Test fun `selected fields round trip in readable JSON with no API keys or private profile IDs`() {
        val sections = listOf(all, SettingsTransfer(dictionary), SettingsTransfer(keyboard = keyboard),
            SettingsTransfer(connections = connections), SettingsTransfer(TransferDictionary("", "", emptyList())))
        for (settings in sections) {
            val encoded = encode(settings)
            val text = encoded.decodeToString()
            val document = JSONObject(text)
            assertTrue(text.contains('\n'))
            assertEquals(1, document.getInt("version"))
            assertEquals(settings.dictionary != null, document.has("dictionary"))
            assertEquals(settings.keyboard != null, document.has("keyboard"))
            assertEquals(settings.connections != null, document.has("connections"))
            assertFalse(text.contains("pp-secret"))
            assertFalse(text.contains("\"apiKey\""))
            assertFalse(text.contains("\"id\""))
            assertEquals(settings, SettingsTransferCodec.decode(encoded))
        }
    }

    @Test fun `known keys hiding in free text or URL encodings block export`() {
        val key = "test-key\"45\\x"
        val attempts = listOf(
            SettingsTransfer(dictionary.copy(recognitionHints = "A $key!")),
            SettingsTransfer(dictionary.copy(replacements = listOf(Rule("alias", key)))),
            SettingsTransfer(connections = connections.copy(prompt = key)),
            SettingsTransfer(connections = connections.copy(postProcessing = postProcessing.copy(promptEmoji = key))),
            SettingsTransfer(connections = connections.copy(profiles = listOf(
                profiles[0].copy(endpoint = "https://example.test/test-key%2245%5Cx"), profiles[1]
            )))
        )
        for (attempt in attempts) {
            assertThrows(SettingsTransferCodec.UnsafeContentException::class.java) {
                SettingsTransferCodec.encode(attempt, listOf("", "second-profile-key", key))
            }
        }
        // Unselected groups are absent, even when their saved key appears in an omitted prompt.
        assertEquals(SettingsTransfer(dictionary), SettingsTransferCodec.decode(
            SettingsTransferCodec.encode(SettingsTransfer(dictionary), listOf("", connections.prompt))
        ))
    }

    @Test fun `short placeholders do not block words or provider versions but separate tokens still block export`() {
        val template = SettingsTransfer(dictionary.copy(recognitionHints = "Example"), connections = connections.copy(
            profiles = listOf(profiles.last()), activeIndex = 0))
        val keys = listOf("1", "x")
        assertEquals(template, SettingsTransferCodec.decode(SettingsTransferCodec.encode(template, keys)))
        assertThrows(SettingsTransferCodec.UnsafeContentException::class.java) {
            SettingsTransferCodec.encode(template.copy(dictionary = dictionary.copy(recognitionHints = "Label: x")), keys)
        }
    }

    @Test fun `edited speech addresses use setup completion and independent emoji and translate toggles survive`() {
        val local = profiles.first().copy(endpoint = "example.org/v1")
        val settings = SettingsTransfer(connections = connections.copy(
            profiles = listOf(local), activeIndex = 0,
            toggles = PreferenceStore.ToggleStates(terminalActive = true, emojiActive = true, translateActive = true)
        ))
        val restored = SettingsTransferCodec.decode(encode(settings))
        assertEquals(settings, restored)
        val active = restored.connections!!.profiles.first().newProfile()
        assertEquals("https://example.org/v1/audio/transcriptions", active.endpoint)
        assertEquals("", active.apiKey)
    }

    @Test fun `credential bearing addresses are rejected but a versioned API path is portable`() {
        for (address in listOf("https://name:pass@example.org/v1", "name@example.org/v1",
            "https://example.org/v1#secret", "https://example.org/v1?api%5Fkey=secret",
            "https://example.org/v1?sig=secret", "https://example.org/v1?api-version=2024&token=secret")) {
            assertThrows(SettingsTransferCodec.UnsafeContentException::class.java) {
                encode(SettingsTransfer(connections = connections.copy(postProcessing = postProcessing.copy(endpoint = address))))
            }
            rejectImport { getJSONObject("connections").getJSONArray("profiles").getJSONObject(0).put("endpoint", address) }
        }
        val safe = connections.copy(postProcessing = postProcessing.copy(endpoint = "https://example.org/v1?api-version=2024-06-01"))
        assertEquals(safe, SettingsTransferCodec.decode(encode(SettingsTransfer(connections = safe))).connections)
    }

    private fun rejectImport(edit: JSONObject.() -> Unit) {
        val changed = JSONObject(encode(all).decodeToString()).apply(edit)
        assertThrows(IllegalArgumentException::class.java) {
            SettingsTransferCodec.decode(changed.toString().encodeToByteArray())
        }
    }

    @Test fun `wrong schema types unknown fields and incomplete sections fail before import`() {
        rejectImport { put("version", 2) }
        rejectImport { put("version", "1") }
        rejectImport { put("format", "other-app") }
        rejectImport { put("apiKey", "foreign-key") }
        rejectImport { getJSONObject("connections").getJSONArray("profiles").getJSONObject(0).put("apiKey", "foreign-key") }
        rejectImport { getJSONObject("connections").getJSONObject("postProcessing").put("apiKey", "foreign") }
        rejectImport { getJSONObject("dictionary").remove("recognitionHints") }
        rejectImport { getJSONObject("dictionary").put("replacements", JSONObject.NULL) }
        rejectImport { getJSONObject("keyboard").put("autoRecord", "false") }
        rejectImport { getJSONObject("keyboard").put("unknownToggle", true) }
        rejectImport { getJSONObject("connections").getJSONObject("postProcessing").put("temperature", "0.2") }
    }

    @Test fun `invalid ranges enums and duplicate rules are rejected without fallback`() {
        rejectImport { getJSONObject("keyboard").put("silenceAutoStopPauseMs", 950) }
        rejectImport { getJSONObject("keyboard").put("theme", "other") }
        rejectImport { getJSONObject("connections").put("activeIndex", 2) }
        rejectImport { getJSONObject("connections").put("activeLanguage", "ko") }
        rejectImport { getJSONObject("connections").getJSONArray("profiles").getJSONObject(1).put("authMode", "NONE") }
        rejectImport { getJSONObject("connections").getJSONArray("profiles").getJSONObject(0).put("authMode", "NEW") }
        rejectImport { getJSONObject("connections").getJSONArray("profiles").getJSONObject(0).put("audioUploadFormat", "mp3") }
        rejectImport { getJSONObject("connections").getJSONObject("postProcessing").put("temperature", 2.01) }
        rejectImport { getJSONObject("dictionary").put("recognitionHints", "x".repeat(601)) }
        rejectImport {
            val rules = getJSONObject("dictionary").getJSONArray("replacements")
            rules.put(rules.getJSONObject(0))
        }
    }

    @Test fun `malformed files and duplicate field names including escaped ones are rejected`() {
        val valid = JSONObject(encode(SettingsTransfer(dictionary)).decodeToString()).toString()
        val invalid = listOf(
            valid.dropLast(1), valid + "{}", valid.dropLast(1) + ",}", "/*comment*/$valid",
            valid.replace("\"version\":1", "\"version\":01"),
            valid.replace("\"version\"", "'version'"),
            valid.replace("\"source\":", "\"sour\\u0063e\":\"extra\",\"source\":"),
            valid.replace("Amélie", "\\x41"),
            valid.replace("Amélie", "\\uD800"),
            "{\"format\":\"voice-keyboard-settings\",\"version\":1}",
            "{\"deep\":".repeat(1000) + "0" + "}".repeat(1000)
        )
        for (document in invalid) {
            assertThrows(IllegalArgumentException::class.java) { SettingsTransferCodec.decode(document.encodeToByteArray()) }
        }
        assertThrows(IllegalArgumentException::class.java) { SettingsTransferCodec.decode(byteArrayOf(0xc0.toByte())) }
        assertThrows(IllegalArgumentException::class.java) { SettingsTransferCodec.decode(ByteArray(SettingsTransferCodec.MAX_BYTES + 1)) }
    }
}
