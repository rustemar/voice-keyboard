package com.tyraen.voicekeyboard.core.config

import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.network.PrivateCa
import com.tyraen.voicekeyboard.feature.setup.TransferSelection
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
        savedActionsPosition = SavedActionsPosition.LEFT, compactTerminal = false, quickCorrectionEnabled = true,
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

    private val withKeys = all.copy(connections = connections.copy(
        profiles = listOf(profiles[0].copy(apiKey = TransferApiKey("")),
            profiles[1].copy(apiKey = TransferApiKey("speech-\"key\\value"))),
        postProcessing = postProcessing.copy(apiKey = TransferApiKey("pp-secret"))
    ))

    @Test fun `saved button side is optional but both legacy booleans remain explicit in both formats`() {
        for (source in listOf(all, withKeys)) {
            for ((position, expected) in listOf(
                SavedActionsPosition.AUTO to null, SavedActionsPosition.LEFT to true, SavedActionsPosition.RIGHT to false
            )) {
                val settings = source.copy(keyboard = keyboard.copy(interfaceLanguage = "fa", savedActionsPosition = position))
                val bytes = encode(settings)
                val section = JSONObject(bytes.decodeToString()).getJSONObject("keyboard")
                assertEquals(expected != null, section.has("savedActionsLeft"))
                if (expected != null) assertEquals(expected, section.get("savedActionsLeft"))
                assertEquals(settings, SettingsTransferCodec.decode(bytes))
            }
        }
        for (invalid in listOf("false", "auto", 0, JSONObject.NULL)) {
            rejectImport { getJSONObject("keyboard").put("savedActionsLeft", invalid) }
        }
    }

    @Test fun `Persian interface layout dictation and translation survive transfer`() {
        val settings = all.copy(
            keyboard = keyboard.copy(interfaceLanguage = "fa", quickCorrectionLayout = "fa"),
            connections = connections.copy(languages = "fa, en", activeLanguage = "fa",
                postProcessing = postProcessing.copy(translateLang = "fa"))
        )
        assertEquals(settings, SettingsTransferCodec.decode(encode(settings)))
    }

    @Test fun `Dutch and Czech settings round trip independently of regional dictation`() {
        for ((ui, layout) in listOf("nl" to "cs", "cs" to "nl")) {
            val settings = all.copy(
                keyboard = keyboard.copy(interfaceLanguage = ui, quickCorrectionLayout = layout),
                connections = connections.copy(languages = "nl-be, cs", activeLanguage = "nl-be",
                    postProcessing = postProcessing.copy(translateLang = layout))
            )
            assertEquals(settings, SettingsTransferCodec.decode(encode(settings)))
        }
    }

    @Test fun `old selections containing a fullwidth separator must match a whole legacy entry`() {
        for (source in listOf(all, withKeys)) {
            val json = JSONObject(encode(source).decodeToString())
            json.getJSONObject("connections").put("languages", "ru, ZH，en").put("activeLanguage", "zh，en")
            val loaded = SettingsTransferCodec.decode(json.toString().encodeToByteArray())
            assertEquals(source.copy(connections = source.connections!!.copy(
                languages = "ru, ZH，en", activeLanguage = "zh")), loaded)
            assertEquals(loaded, SettingsTransferCodec.decode(encode(loaded)))
        }
        for (invalid in listOf("zh，fr", "ru, zh", "zh,en", "ZH，en", "en，ru")) {
            rejectImport { getJSONObject("connections").put("languages", "ru, ZH，en").put("activeLanguage", invalid) }
        }
    }

    @Test fun `a transfer can neither carry nor grant backup permission even with credentials`() {
        val backup = profiles.first().newProfile()
        val primary = profiles.last().newProfile().copy(backupProfileId = backup.id, apiKey = "speech-secret")
        for (includeKeys in listOf(false, true)) {
            val source = if (includeKeys) withKeys else all
            val group = source.connections!!.copy(profiles = listOf(backup, primary).map {
                TransferProfile.from(it, includeKeys)
            })
            val encoded = encode(source.copy(connections = group))
            assertFalse(encoded.decodeToString().contains("backupProfileId"))
            val reloaded = SettingsTransferCodec.decode(encoded).connections!!
            assertTrue(reloaded.profiles.all { it.newProfile().backupProfileId == null })
            val injected = JSONObject(encoded.decodeToString())
            injected.getJSONObject("connections").getJSONArray("profiles")
                .getJSONObject(1).put("backupProfileId", backup.id)
            assertThrows(IllegalArgumentException::class.java) {
                SettingsTransferCodec.decode(injected.toString().encodeToByteArray())
            }
        }
    }

    @Test fun `only selected connections with explicit keys use version two`() {
        val bytes = encode(withKeys)
        val root = JSONObject(bytes.decodeToString())
        assertEquals(2, root.getInt("version"))
        val providers = root.getJSONObject("connections")
        val speech = providers.getJSONArray("profiles")
        assertEquals("", speech.getJSONObject(0).getString("apiKey"))
        assertEquals("speech-\"key\\value", speech.getJSONObject(1).getString("apiKey"))
        assertEquals("pp-secret", providers.getJSONObject("postProcessing").getString("apiKey"))
        val decoded = SettingsTransferCodec.decode(bytes)
        assertEquals(withKeys, decoded)
        val selected = TransferSelection(connections = false).select(decoded)
        assertNull(selected.connections)
        val plain = encode(selected).decodeToString()
        assertEquals(1, JSONObject(plain).getInt("version"))
        assertFalse(plain.contains("apiKey"))
        assertFalse(plain.contains("pp-secret"))
    }

    @Test fun `credential files reject incomplete or unexpected keys and invalid header values`() {
        fun reject(change: JSONObject.() -> Unit) {
            val edited = JSONObject(encode(withKeys).decodeToString()).apply(change)
            assertThrows(IllegalArgumentException::class.java) {
                SettingsTransferCodec.decode(edited.toString().encodeToByteArray())
            }
        }
        reject { put("version", 1) }
        reject { put("version", 3) }
        reject { remove("connections") }
        reject { put("apiKey", "extra") }
        reject { getJSONObject("connections").getJSONObject("postProcessing").remove("apiKey") }
        reject { getJSONObject("connections").getJSONArray("profiles").getJSONObject(0).remove("apiKey") }
        reject { getJSONObject("connections").getJSONArray("profiles").getJSONObject(0).put("apiKey", "keyless") }
        for (invalid in listOf(42, true, "part1\r\npart2", "k".repeat(8193))) {
            reject { getJSONObject("connections").getJSONArray("profiles").getJSONObject(1).put("apiKey", invalid) }
            reject { getJSONObject("connections").getJSONObject("postProcessing").put("apiKey", invalid) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            encode(all.copy(connections = connections.copy(profiles = withKeys.connections!!.profiles)))
        }
    }

    @Test fun `custom URLs with credentials require opt-in and never appear in error details`() {
        val address = "https://example.test/speech?token=sample-secret"
        fun custom(settings: SettingsTransfer): SettingsTransfer {
            val group = settings.connections!!
            return settings.copy(connections = group.copy(
                profiles = listOf(group.profiles.first(), group.profiles.last().copy(endpoint = address))
            ))
        }
        val error = assertThrows(SettingsTransferCodec.UnsafeContentException::class.java) { encode(custom(all)) }
        assertEquals(R.string.settings_endpoint, error.field)
        assertEquals(2, error.position)
        assertFalse(error.toString().contains("sample-secret"))
        val optedIn = custom(withKeys)
        assertFalse(optedIn.toString().contains("sample-secret"))
        val bytes = SettingsTransferCodec.encode(optedIn, listOf("sample-secret"))
        assertEquals(optedIn, SettingsTransferCodec.decode(bytes))
        val unsafePrompt = all.copy(connections = connections.copy(prompt = "pp-secret"))
        val issue = assertThrows(SettingsTransferCodec.UnsafeContentException::class.java) { encode(unsafePrompt) }
        assertEquals(R.string.settings_prompt, issue.field)
        assertNull(issue.position)
        assertFalse(issue.toString().contains("pp-secret"))
        val unsafeRule = dictionary.copy(replacements = dictionary.replacements + Rule("alias", "pp-secret"))
        val rule = assertThrows(SettingsTransferCodec.UnsafeContentException::class.java) {
            encode(SettingsTransfer(dictionary = unsafeRule))
        }
        assertEquals(R.string.dictionary_replacement_to, rule.field)
        assertEquals(3, rule.position)
    }

    @Test fun `ordinary language parameters and heading links pass without exporting keys`() {
        val safe = all.copy(
            dictionary = dictionary.copy(recognitionHints = "https://example.org/help#section"),
            connections = connections.copy(postProcessing = postProcessing.copy(endpoint = "https://example.org/v1?lang=en"))
        )
        assertEquals(safe, SettingsTransferCodec.decode(encode(safe)))
        for (suffix in listOf("#access_token=secret", "#token", "?api_key=secret", "#pp-secret")) {
            assertThrows(SettingsTransferCodec.UnsafeContentException::class.java) {
                encode(SettingsTransfer(dictionary.copy(recognitionHints = "https://example.org/help$suffix")))
            }
        }
    }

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

    @Test fun `neither transfer format carries or accepts local certificate trust`() {
        val ca = PrivateCa("https://speech.test:443", "c".repeat(64))
        val profile = profiles.first().newProfile().copy(endpoint = "https://speech.test/v1", privateCa = ca)
        for (source in listOf(all, withKeys)) {
            val group = source.connections!!
            val local = TransferProfile.from(profile, group.includesApiKeys)
            val encoded = encode(source.copy(connections = group.copy(profiles = listOf(local, group.profiles.last()))))
            assertFalse(encoded.decodeToString().contains(ca.sha256))
            val imported = SettingsTransferCodec.decode(encoded).connections!!.profiles.first().newProfile()
            assertNull(imported.privateCa)
            assertNotEquals(profile.id, imported.id)

            val forged = JSONObject(encoded.decodeToString())
            forged.getJSONObject("connections").getJSONArray("profiles").getJSONObject(0).put("privateCa", ca.toJson())
            assertThrows(IllegalArgumentException::class.java) {
                SettingsTransferCodec.decode(forged.toString().encodeToByteArray())
            }
        }
    }
}
