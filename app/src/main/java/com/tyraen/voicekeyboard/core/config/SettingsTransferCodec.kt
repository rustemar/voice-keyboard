package com.tyraen.voicekeyboard.core.config

import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import com.tyraen.voicekeyboard.core.network.ApiEndpoint
import com.tyraen.voicekeyboard.feature.ime.QuickCorrectionLayouts
import com.tyraen.voicekeyboard.feature.vocabulary.TextReplacementRules
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.nio.charset.CharacterCodingException

/** V1 contains only explicitly selected, portable fields. An absent section stays absent. */
internal object SettingsTransferCodec {
    const val MAX_BYTES = 2 * 1024 * 1024
    private const val FORMAT = "voice-keyboard-settings"
    private const val VERSION = 1
    private const val MAX_PROFILES = 128

    class UnsafeContentException : IllegalArgumentException("Settings may contain credentials")

    fun encode(settings: SettingsTransfer, secrets: List<String>): ByteArray {
        validate(settings, secrets)
        val root = JSONObject().put("format", FORMAT).put("version", VERSION)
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
            require(take<String>("format") == FORMAT && take<Int>("version") == VERSION)
            SettingsTransfer(
                dictionary = if (has("dictionary")) decodeDictionary(take("dictionary")) else null,
                keyboard = if (has("keyboard")) decodeKeyboard(take("keyboard")) else null,
                connections = if (has("connections")) decodeConnections(take("connections")) else null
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
        fun text(value: String, limit: Int) {
            require(value.length <= limit && utf8.canEncode(value))
            require(value.none { it < ' ' && it !in "\r\n\t" })
            // Compare before JSON escaping, including keys containing quotes or backslashes.
            if (keys.any { containsCredential(value, it) }) throw UnsafeContentException()
            if ('%' in value && keys.isNotEmpty()) {
                val decoded = escapedBytes.replace(value) { URLDecoder.decode(it.value, "UTF-8") }
                if (keys.any { containsCredential(decoded, it) }) throw UnsafeContentException()
            }
            for (url in embeddedUrl.findAll(value)) checkAddress(url.value, endpoint = false)
        }
        settings.dictionary?.let {
            text(it.recognitionHints, TextDictionaryPreferences.MAX_RECOGNITION_CHARS)
            text(it.postProcessingVocabulary, TextDictionaryPreferences.MAX_POSTPROCESSING_CHARS)
            require(it.replacements.size <= TextReplacementRules.MAX_RULES)
            for (rule in it.replacements) {
                text(rule.source, TextReplacementRules.MAX_SOURCE_CHARS)
                text(rule.target, TextReplacementRules.MAX_TARGET_CHARS)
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
        require(connections.profiles.size in 1..MAX_PROFILES && connections.activeIndex in connections.profiles.indices)
        for (profile in connections.profiles) {
            text(profile.name, EndpointProfile.MAX_NAME_LENGTH)
            text(profile.model, 1024)
            text(profile.endpoint, 4096)
            checkAddress(profile.endpoint, endpoint = true)
            require(profile.authMode != SpeechAuthMode.NONE || ApiEndpoint.supportsKeylessSpeech(profile.endpoint))
        }
        text(connections.languages, 2048)
        text(connections.activeLanguage, 64)
        val codes = TranscriptionLocale.parseCodes(connections.languages)
        require(codes.all { it.length <= 64 })
        require(connections.activeLanguage.isEmpty() || connections.activeLanguage in codes)
        text(connections.prompt, 100_000)
        with(connections.postProcessing) {
            require(provider == PostProcessingPreferences.PROVIDER_OPENAI || provider == PostProcessingPreferences.PROVIDER_CLAUDE)
            require(temperature in 0f..2f && TranscriptionLocale.resolve(translateLang) != null)
            text(endpoint, 4096)
            if (endpoint.isNotEmpty()) checkAddress(endpoint, endpoint = true)
            text(model, 1024)
            text(translateModel, 1024)
            for (prompt in listOf(promptFix, promptShorten, promptEmoji, promptSuffix)) text(prompt, 100_000)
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
    private val apiVersion = Regex("api-version=[a-zA-Z0-9._-]{1,64}")
    private val credentialParam = Regex("key|token|password|passwd|secret|auth|bearer|signature|credential|jwt|^sig$",
        RegexOption.IGNORE_CASE)

    /** Endpoints may use a custom path or an API version, but query values often carry keys. */
    private fun checkAddress(raw: String, endpoint: Boolean) {
        val address = ApiEndpoint.complete(raw, "")
        val authority = address.substringAfter("://").substringBefore('/').substringBefore('?')
        if ('@' in authority || '#' in address) throw UnsafeContentException()
        val url = address.toHttpUrlOrNull()
        if (endpoint) require(url != null && raw.none { it.isWhitespace() || it == '\\' })
        if (url == null) return
        if (url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.queryParameterNames.any(credentialParam::containsMatchIn)
        ) throw UnsafeContentException()
        val query = url.encodedQuery
        if (endpoint && query != null && !apiVersion.matches(query)) throw UnsafeContentException()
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

    private fun decodeConnections(json: JSONObject) = json.fields {
        val profiles = take<JSONArray>("profiles")
        require(profiles.length() <= MAX_PROFILES)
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
                        authMode = requireNotNull(SpeechAuthMode.entries.find { it.name == mode })
                    )
                }
            },
            activeIndex = take("activeIndex"),
            languages = take("languages"),
            activeLanguage = take("activeLanguage"),
            prompt = take("prompt"),
            postProcessing = decodePostProcessing(take("postProcessing")),
            toggles = decodeToggles(take("toggles"))
        )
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
        put("savedActionsLeft", value.savedActionsLeft)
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
            savedActionsLeft = take("savedActionsLeft"),
            compactTerminal = take("compactTerminal"),
            quickCorrectionEnabled = take("quickCorrectionEnabled"),
            textActionsEnabled = take("textActionsEnabled"),
            quickCorrectionLayout = take("quickCorrectionLayout")
        )
    }

    private fun encodePostProcessing(value: TransferPostProcessing) = JSONObject().apply {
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

    private fun decodePostProcessing(json: JSONObject) = json.fields {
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
            contextEnabled = take("contextEnabled")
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
