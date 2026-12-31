package com.tyraen.voicekeyboard.core.config

import androidx.annotation.StringRes
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import com.tyraen.voicekeyboard.core.network.ApiEndpoint
import com.tyraen.voicekeyboard.feature.ime.QuickCorrectionLayouts
import com.tyraen.voicekeyboard.feature.vocabulary.TextReplacementRules
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.nio.charset.CharacterCodingException

/** Keep the v1 schema for ordinary exports. Only explicit key exports use version 2. */
internal object SettingsTransferCodec {
    const val MAX_BYTES = 2 * 1024 * 1024
    private const val FORMAT = "voice-keyboard-settings"
    private const val WITHOUT_KEYS = 1
    private const val WITH_KEYS = 2
    private const val MAX_PROFILES = 128

    // Only resource IDs and positions can reach the error dialog, never the rejected values.
    class UnsafeContentException(@StringRes val field: Int, val position: Int? = null) :
        IllegalArgumentException("Settings may contain credentials")

    fun encode(settings: SettingsTransfer, secrets: List<String>): ByteArray {
        validate(settings, secrets)
        val version = if (settings.connections?.includesApiKeys == true) WITH_KEYS else WITHOUT_KEYS
        val root = JSONObject().put("format", FORMAT).put("version", version)
        settings.dictionary?.let { root.put("dictionary", encodeDictionary(it)) }
        settings.keyboard?.let { root.put("keyboard", encodeKeyboard(it)) }
        settings.connections?.let { root.put("connections", encodeConnections(it)) }
        val bytes = root.toString(2).encodeToByteArray()
        require(bytes.size <= MAX_BYTES)
        return bytes
    }

    fun decode(bytes: ByteArray): SettingsTransfer {
        require(bytes.size in 1..MAX_BYTES)
        val json = try {
            bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
        } catch (_: CharacterCodingException) {
            throw IllegalArgumentException("Invalid UTF-8")
        }
        val settings = SettingsJsonReader(json).read().fields {
            require(take<String>("format") == FORMAT)
            val version = take<Int>("version")
            require(version == WITHOUT_KEYS || (version == WITH_KEYS && has("connections")))
            SettingsTransfer(
                dictionary = if (has("dictionary")) decodeDictionary(take("dictionary")) else null,
                keyboard = if (has("keyboard")) decodeKeyboard(take("keyboard")) else null,
                connections = if (has("connections")) decodeConnections(take("connections"), version == WITH_KEYS) else null
            )
        }
        validate(settings)
        return settings
    }

    fun validate(settings: SettingsTransfer) = validate(settings, emptyList())

    private fun validate(settings: SettingsTransfer, secrets: List<String>) {
        require(settings.dictionary != null || settings.keyboard != null || settings.connections != null)
        val keys = secrets.map(String::trim).filter(String::isNotEmpty).distinct()
        val utf8 = Charsets.UTF_8.newEncoder()
        fun text(value: String, limit: Int, @StringRes field: Int, position: Int? = null, endpoint: Boolean = false) {
            require(value.length <= limit && utf8.canEncode(value))
            require(value.none { it < ' ' && it !in "\r\n\t" })
            fun unsafe(): Nothing = throw UnsafeContentException(field, position)
            // Only a connection export with keys may carry credentials in custom server URLs.
            if (endpoint && settings.connections?.includesApiKeys == true) {
                if (!safeAddress(value, endpoint = true, allowCredentials = true)) unsafe()
                return
            }
            // Compare before JSON escaping, including keys containing quotes or backslashes.
            if (keys.any { containsCredential(value, it) }) unsafe()
            if ('%' in value && keys.isNotEmpty()) {
                val decoded = escapedBytes.replace(value) { URLDecoder.decode(it.value, "UTF-8") }
                if (keys.any { containsCredential(decoded, it) }) unsafe()
            }
            if (endpoint) {
                if (!safeAddress(value, endpoint = true)) unsafe()
            } else {
                for (url in embeddedUrl.findAll(value)) if (!safeAddress(url.value, endpoint = false)) unsafe()
            }
        }
        settings.dictionary?.let {
            text(it.recognitionHints, TextDictionaryPreferences.MAX_RECOGNITION_CHARS, R.string.dictionary_section_recognition)
            text(it.postProcessingVocabulary, TextDictionaryPreferences.MAX_POSTPROCESSING_CHARS,
                R.string.dictionary_section_postprocessing)
            require(it.replacements.size <= TextReplacementRules.MAX_RULES)
            for ((index, rule) in it.replacements.withIndex()) {
                text(rule.source, TextReplacementRules.MAX_SOURCE_CHARS, R.string.dictionary_replacement_from, index + 1)
                text(rule.target, TextReplacementRules.MAX_TARGET_CHARS, R.string.dictionary_replacement_to, index + 1)
            }
            require(TextReplacementRules.validate(it.replacements).isEmpty())
        }
        settings.keyboard?.let {
            require(it.theme in setOf(ThemeManager.THEME_AUTO, ThemeManager.THEME_DARK, ThemeManager.THEME_LIGHT))
            require(TranscriptionLocale.resolve(it.interfaceLanguage) != null)
            require(it.quickCorrectionLayout.isEmpty() || QuickCorrectionLayouts.resolve(it.quickCorrectionLayout) != null)
            require(SilenceAutoStopSettings.normalizePauseMs(it.silenceAutoStopPauseMs) == it.silenceAutoStopPauseMs)
        }
        val connections = settings.connections ?: return
        fun validateKey(key: TransferApiKey?) {
            require((key != null) == connections.includesApiKeys)
            // Keys go into HTTP headers. Reject control characters and unreasonable sizes before writing.
            if (key != null) require(key.value.length <= 8192 && key.value.all { it in ' '..'~' })
        }
        require(connections.profiles.size in 1..MAX_PROFILES && connections.activeIndex in connections.profiles.indices)
        for ((index, profile) in connections.profiles.withIndex()) {
            validateKey(profile.apiKey)
            text(profile.name, EndpointProfile.MAX_NAME_LENGTH, R.string.endpoint_profile_name, index + 1)
            text(profile.model, 1024, R.string.settings_model, index + 1)
            text(profile.endpoint, 4096, R.string.settings_endpoint, index + 1, endpoint = true)
            if (profile.authMode == SpeechAuthMode.NONE) {
                require(profile.apiKey?.value.isNullOrEmpty() && ApiEndpoint.supportsKeylessSpeech(profile.endpoint))
            }
        }
        text(connections.languages, 2048, R.string.settings_language)
        text(connections.activeLanguage, 64, R.string.settings_language)
        val codes = TranscriptionLocale.parseCodes(connections.languages)
        require(codes.all { it.length <= 64 })
        require(connections.activeLanguage.isEmpty() || connections.activeLanguage in codes)
        text(connections.prompt, 100_000, R.string.settings_prompt)
        with(connections.postProcessing) {
            require(provider == PostProcessingPreferences.PROVIDER_OPENAI || provider == PostProcessingPreferences.PROVIDER_CLAUDE)
            require(temperature in 0f..2f && TranscriptionLocale.resolve(translateLang) != null)
            validateKey(apiKey)
            if (endpoint.isNotEmpty()) text(endpoint, 4096, R.string.pp_endpoint, endpoint = true)
            text(model, 1024, R.string.pp_model)
            text(translateModel, 1024, R.string.pp_translate_model)
            text(promptFix, 100_000, R.string.pp_prompt_fix_label)
            text(promptShorten, 100_000, R.string.pp_prompt_shorten_label)
            text(promptEmoji, 100_000, R.string.pp_prompt_emoji_label)
            text(promptSuffix, 100_000, R.string.pp_prompt_suffix_label)
        }
        with(connections.toggles) {
            // Emoji and Translate can be toggled independently after selecting Terminal.
            require(listOf(fixActive, shortenActive, rhymeActive, terminalActive).count { it } <= 1)
        }
    }

    // Older self-hosted setups often used a one-character placeholder such as "x" or "1".
    // Match short values as whole tokens so a normal hostname or "/v1" remains exportable.
    private fun containsCredential(text: String, key: String): Boolean {
        if (key.length >= 4) return key in text
        var index = text.indexOf(key)
        while (index >= 0) {
            if (text.getOrNull(index - 1)?.isLetterOrDigit() != true &&
                text.getOrNull(index + key.length)?.isLetterOrDigit() != true) return true
            index = text.indexOf(key, index + 1)
        }
        return false
    }

    private val escapedBytes = Regex("(?:%[0-9A-Fa-f]{2})++")
    private val embeddedUrl = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private val portableQuery = Regex("api-version=[a-zA-Z0-9._-]{1,64}|(?:lang|language)=[a-zA-Z]{2,3}(?:-[a-zA-Z0-9]{2,4})?")
    private val linkAnchor = Regex("[a-zA-Z][a-zA-Z0-9_-]{0,31}")
    private val credentialParam = Regex("key|token|password|passwd|secret|auth|bearer|signature|credential|jwt|^sig$",
        RegexOption.IGNORE_CASE)

    private fun safeAddress(raw: String, endpoint: Boolean, allowCredentials: Boolean = false): Boolean {
        val address = ApiEndpoint.complete(raw, "")
        val authority = address.substringAfter("://").substringBefore('/').substringBefore('?')
        if ('@' in authority) return false
        val url = address.toHttpUrlOrNull()
        if (endpoint && (url == null || raw.any { it.isWhitespace() || it == '\\' })) return false
        if (url == null) return '#' !in address
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) return false
        // A link in a dictionary can point to a heading. Fragments have no purpose on API endpoints.
        url.encodedFragment?.let {
            if (endpoint || !linkAnchor.matches(it) || credentialParam.containsMatchIn(it)) return false
        }
        val query = url.encodedQuery ?: return true
        if (allowCredentials) return true
        if (endpoint) return query.split('&').all(portableQuery::matches)
        return url.queryParameterNames.none(credentialParam::containsMatchIn)
    }

    /** Consume required fields by type. Reject leftovers, including injected credential fields. */
    private inline fun <reified T> JSONObject.take(name: String): T =
        requireNotNull(remove(name) as? T) { "Missing or invalid $name" }

    private inline fun <T> JSONObject.fields(read: JSONObject.() -> T): T {
        val result = read()
        require(length() == 0) { "Unknown settings field" }
        return result
    }

    private fun encodeDictionary(value: TransferDictionary) = JSONObject().apply {
        put("recognitionHints", value.recognitionHints)
        put("postProcessingVocabulary", value.postProcessingVocabulary)
        put("replacements", JSONArray().apply {
            for (rule in value.replacements) put(JSONObject().put("source", rule.source).put("target", rule.target))
        })
    }

    private fun decodeDictionary(json: JSONObject) = json.fields {
        val rules = take<JSONArray>("replacements")
        TransferDictionary(
            recognitionHints = take("recognitionHints"),
            postProcessingVocabulary = take("postProcessingVocabulary"),
            replacements = List(rules.length()) { index ->
                rules.getJSONObject(index).fields { TextReplacementRules.Rule(take("source"), take("target")) }
            }
        )
    }

    private fun encodeConnections(value: TransferConnections) = JSONObject().apply {
        put("profiles", JSONArray().apply {
            value.profiles.forEach { profile ->
                put(JSONObject().apply {
                    put("name", profile.name)
                    put("endpoint", profile.endpoint)
                    put("model", profile.model)
                    put("audioUploadFormat", profile.audioUploadFormat.storageValue)
                    put("authMode", profile.authMode.name)
                    profile.apiKey?.let { put("apiKey", it.value) }
                })
            }
        })
        put("activeIndex", value.activeIndex)
        put("languages", value.languages)
        put("activeLanguage", value.activeLanguage)
        put("prompt", value.prompt)
        put("postProcessing", encodePostProcessing(value.postProcessing))
        put("toggles", encodeToggles(value.toggles))
    }

    private fun decodeConnections(json: JSONObject, withKeys: Boolean) = json.fields {
        val profiles = take<JSONArray>("profiles")
        require(profiles.length() <= MAX_PROFILES)
        val languages = take<String>("languages")
        val active = take<String>("activeLanguage")
        TransferConnections(
            profiles = List(profiles.length()) { index ->
                profiles.getJSONObject(index).fields {
                    val format = take<String>("audioUploadFormat")
                    val mode = take<String>("authMode")
                    TransferProfile(
                        name = take("name"),
                        endpoint = take("endpoint"),
                        model = take("model"),
                        audioUploadFormat = requireNotNull(AudioUploadFormat.entries.find { it.storageValue == format }),
                        authMode = requireNotNull(SpeechAuthMode.entries.find { it.name == mode }),
                        apiKey = if (withKeys) TransferApiKey(take("apiKey")) else null
                    )
                }
            },
            activeIndex = take("activeIndex"),
            languages = languages,
            activeLanguage = importedLanguage(languages, active),
            prompt = take("prompt"),
            postProcessing = decodePostProcessing(take("postProcessing"), withKeys),
            toggles = decodeToggles(take("toggles"))
        )
    }

    /** Older exports could treat e.g. "zh，en" as one selected code. Only split an exact
     * legacy selection from the same list. Normal validation still rejects unrelated codes. */
    private fun importedLanguage(languages: String, active: String): String {
        require(languages.length <= 2048 && active.length <= 64)
        val first = TranscriptionLocale.parseCodes(active).firstOrNull() ?: return active
        if (first == active) return active
        val legacy = languages.split(',', ';', '،', '؛', ' ', '\n')
        return if (legacy.any { it.trim().lowercase() == active }) first else active
    }

    private fun encodeKeyboard(value: TransferKeyboard) = JSONObject().apply {
        put("theme", value.theme)
        put("interfaceLanguage", value.interfaceLanguage)
        put("autoRecord", value.autoRecord)
        put("keepScreenOnWhileRecording", value.keepScreenOnWhileRecording)
        put("recordingSoundsEnabled", value.recordingSoundsEnabled)
        put("microphoneHapticsEnabled", value.microphoneHapticsEnabled)
        put("addTrailingSpace", value.addTrailingSpace)
        put("singleWordStripPunctuation", value.singleWordStripPunctuation)
        put("returnToPreviousKeyboard", value.returnToPreviousKeyboard)
        put("silenceAutoStopEnabled", value.silenceAutoStopEnabled)
        put("silenceAutoStopPauseMs", value.silenceAutoStopPauseMs)
        put("autoSendAfterSilenceEnabled", value.autoSendAfterSilenceEnabled)
        // Preserve the choice across interface changes. Only manual overrides have a physical side.
        value.savedActionsPosition.leftOverride?.let { put("savedActionsLeft", it) }
        put("compactTerminal", value.compactTerminal)
        put("quickCorrectionEnabled", value.quickCorrectionEnabled)
        put("textActionsEnabled", value.textActionsEnabled)
        put("quickCorrectionLayout", value.quickCorrectionLayout)
    }

    private fun decodeKeyboard(json: JSONObject) = json.fields {
        TransferKeyboard(
            theme = take("theme"),
            interfaceLanguage = take("interfaceLanguage"),
            autoRecord = take("autoRecord"),
            keepScreenOnWhileRecording = take("keepScreenOnWhileRecording"),
            recordingSoundsEnabled = take("recordingSoundsEnabled"),
            microphoneHapticsEnabled = take("microphoneHapticsEnabled"),
            addTrailingSpace = take("addTrailingSpace"),
            singleWordStripPunctuation = take("singleWordStripPunctuation"),
            returnToPreviousKeyboard = take("returnToPreviousKeyboard"),
            silenceAutoStopEnabled = take("silenceAutoStopEnabled"),
            silenceAutoStopPauseMs = take("silenceAutoStopPauseMs"),
            autoSendAfterSilenceEnabled = take("autoSendAfterSilenceEnabled"),
            savedActionsPosition = if (has("savedActionsLeft")) {
                SavedActionsPosition.fromOverride(take<Boolean>("savedActionsLeft"))
            } else SavedActionsPosition.AUTO,
            compactTerminal = take("compactTerminal"),
            quickCorrectionEnabled = take("quickCorrectionEnabled"),
            textActionsEnabled = take("textActionsEnabled"),
            quickCorrectionLayout = take("quickCorrectionLayout")
        )
    }

    private fun encodePostProcessing(value: TransferPostProcessing) = JSONObject().apply {
        value.apiKey?.let { put("apiKey", it.value) }
        put("enabled", value.enabled)
        put("provider", value.provider)
        put("endpoint", value.endpoint)
        put("model", value.model)
        put("temperature", value.temperature)
        put("promptFix", value.promptFix)
        put("promptShorten", value.promptShorten)
        put("promptEmoji", value.promptEmoji)
        put("promptSuffix", value.promptSuffix)
        put("translateLang", value.translateLang)
        put("translateModel", value.translateModel)
        put("terminalVisible", value.terminalVisible)
        put("contextEnabled", value.contextEnabled)
    }

    private fun decodePostProcessing(json: JSONObject, withKeys: Boolean) = json.fields {
        val temperature = take<Number>("temperature").toDouble()
        require(temperature in 0.0..2.0)
        TransferPostProcessing(
            enabled = take("enabled"),
            provider = take("provider"),
            endpoint = take("endpoint"),
            model = take("model"),
            temperature = temperature.toFloat(),
            promptFix = take("promptFix"),
            promptShorten = take("promptShorten"),
            promptEmoji = take("promptEmoji"),
            promptSuffix = take("promptSuffix"),
            translateLang = take("translateLang"),
            translateModel = take("translateModel"),
            terminalVisible = take("terminalVisible"),
            contextEnabled = take("contextEnabled"),
            apiKey = if (withKeys) TransferApiKey(take("apiKey")) else null
        )
    }

    private fun encodeToggles(value: PreferenceStore.ToggleStates) = JSONObject().apply {
        put("fixActive", value.fixActive)
        put("shortenActive", value.shortenActive)
        put("emojiActive", value.emojiActive)
        put("rhymeActive", value.rhymeActive)
        put("translateActive", value.translateActive)
        put("terminalActive", value.terminalActive)
    }

    private fun decodeToggles(json: JSONObject) = json.fields {
        PreferenceStore.ToggleStates(
            fixActive = take("fixActive"),
            shortenActive = take("shortenActive"),
            emojiActive = take("emojiActive"),
            rhymeActive = take("rhymeActive"),
            translateActive = take("translateActive"),
            terminalActive = take("terminalActive")
        )
    }
}

/**
 * Android's JSONObject accepts comments, duplicate fields and trailing junk. Read only the
 * v1 grammar: objects, arrays of objects, strings, numbers and booleans. Bound allocation
 * and nesting independently of file size, including for data with no valid settings.
 */
private class SettingsJsonReader(private val input: String) {
    private var cursor = 0
    private var objectCount = 0
    private val number = Regex("""-?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?""")

    fun read(): JSONObject {
        val root = readObject(0)
        require(peek() == null)
        return root
    }

    private fun peek(): Char? {
        while (cursor < input.length && input[cursor] in " \t\r\n") cursor++
        return input.getOrNull(cursor)
    }

    private fun consume(char: Char): Boolean {
        if (peek() != char) return false
        cursor++
        return true
    }

    private fun readObject(depth: Int): JSONObject {
        require(depth <= 4 && ++objectCount <= TextReplacementRules.MAX_RULES + 256)
        require(consume('{'))
        val obj = JSONObject()
        if (consume('}')) return obj
        do {
            val name = readString()
            require(obj.length() < 32 && !obj.has(name) && consume(':'))
            val value = when (peek()) {
                '{' -> readObject(depth + 1)
                '[' -> readArray(depth + 1)
                '"' -> readString()
                else -> readLiteral()
            }
            obj.put(name, value)
        } while (consume(','))
        require(consume('}'))
        return obj
    }

    private fun readArray(depth: Int): JSONArray {
        require(consume('['))
        val values = JSONArray()
        if (consume(']')) return values
        do {
            require(values.length() < TextReplacementRules.MAX_RULES)
            values.put(readObject(depth))
        } while (consume(','))
        require(consume(']'))
        return values
    }

    private fun readString(): String {
        require(consume('"'))
        val start = cursor - 1
        while (cursor < input.length) {
            val char = input[cursor++]
            if (char == '"') {
                // Both Android and JVM JSONTokener unescape validated strings identically.
                return org.json.JSONTokener(input.substring(start, cursor)).nextValue() as String
            }
            require(char >= ' ')
            if (char == '\\') {
                require(cursor < input.length)
                val escape = input[cursor++]
                if (escape == 'u') {
                    repeat(4) {
                        require(cursor < input.length && input[cursor++] in "0123456789abcdefABCDEF")
                    }
                } else require(escape in "\\\"/bfnrt")
            }
        }
        throw IllegalArgumentException("Unterminated string")
    }

    private fun readLiteral(): Any {
        val start = cursor
        while (cursor < input.length && input[cursor] !in ",} \t\r\n") cursor++
        require(cursor - start <= 64)
        return when (val value = input.substring(start, cursor)) {
            "true" -> true
            "false" -> false
            else -> {
                require(number.matches(value))
                value.toIntOrNull() ?: value.toDouble().also { require(it.isFinite()) }
            }
        }
    }
}
