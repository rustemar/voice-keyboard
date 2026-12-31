package com.tyraen.voicekeyboard.core.config

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.tyraen.voicekeyboard.BuildConfig
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.locale.InterfaceLanguageManager
import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import com.tyraen.voicekeyboard.feature.setup.LocalSpeechSupport
import com.tyraen.voicekeyboard.feature.vocabulary.TextDictionary
import com.tyraen.voicekeyboard.feature.vocabulary.TextReplacementRules
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

private val Context.store: DataStore<Preferences> by preferencesDataStore(
    name = "settings",
    produceMigrations = { context ->
        // Snapshot independent options before asynchronous DataStore initialization, so a new
        // theme choice during that initialization cannot reclassify a freshly installed app.
        // InterfaceLanguageManager automatically writes locale_prefs even on a fresh install.
        val hasOtherSavedSettings =
            context.getSharedPreferences("theme_prefs", Context.MODE_PRIVATE).contains("app_theme") ||
                context.getSharedPreferences("advanced_options", Context.MODE_PRIVATE).all.isNotEmpty()
        buildList {
            add(RecordingFeedbackMigration { hasOtherSavedSettings })
            add(MistralTranscribe3Migration)
            // Leave this choice unset on an older OS. If an OS upgrade makes local speech
            // available later, migrate the server the user actually configured in the meantime.
            if (LocalSpeechSupport.expectsEngine(context) && BuildConfig.APPLICATION_ID == "com.tyraen.voicekeyboard") {
                val options = context.getSharedPreferences("local_dictation", Context.MODE_PRIVATE)
                add(InitialDictationMode(
                    hasChoice = { options.contains("localEnabled") },
                    activeProfile = { PreferenceStore(context).endpointProfiles(it).active },
                    save = { options.edit().putBoolean("localEnabled", it).apply() }
                ))
            }
        }
    }
)

/** Read the existing profile before the IME or wizard can use a default route.
 * Keep the stable preferences intact for a manual return to the stable APK. */
internal class InitialDictationMode(
    private val hasChoice: () -> Boolean,
    private val activeProfile: (Preferences) -> EndpointProfile,
    private val save: (Boolean) -> Unit
) : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences) = !hasChoice()

    override suspend fun migrate(currentData: Preferences): Preferences {
        val configured = activeProfile(currentData).configuredForFailover
        if (!hasChoice()) save(!configured)
        return currentData
    }

    override suspend fun cleanUp() = Unit
}

class PreferenceStore(private val context: Context) {

    private val transferLock = Mutex()

    @Volatile
    private var pendingEndpointWrite: Job? = null

    /** A return to the keyboard can race a profile change admitted by the settings screen. */
    internal fun trackEndpointWrite(write: Job) {
        pendingEndpointWrite = write
    }

    private object Keys {
        val API_KEY = stringPreferencesKey("api_key")
        val ENDPOINT = MistralTranscribe3Migration.ENDPOINT
        val MODEL = MistralTranscribe3Migration.MODEL
        val AUDIO_UPLOAD_FORMAT = stringPreferencesKey("audio_upload_format")
        val ENDPOINT_PROFILES = stringPreferencesKey("speech_endpoint_profiles")
        val LANGUAGE = stringPreferencesKey("language")
        val ACTIVE_LANGUAGE = stringPreferencesKey("active_language")
        val AUTO_RECORD = booleanPreferencesKey("auto_record")
        val KEEP_SCREEN_ON_WHILE_RECORDING = booleanPreferencesKey("keep_screen_on_while_recording")
        val RECORDING_SOUNDS_ENABLED = RecordingFeedbackMigration.SOUNDS_ENABLED
        val MICROPHONE_HAPTICS_ENABLED = RecordingFeedbackMigration.HAPTICS_ENABLED
        val SAVED_ACTIONS_LEFT = booleanPreferencesKey("saved_actions_left")
        val ADD_TRAILING_SPACE = booleanPreferencesKey("add_trailing_space")
        val PROMPT = stringPreferencesKey("prompt")
        val SINGLE_WORD_STRIP_PUNCT = booleanPreferencesKey("single_word_strip_punct")
        val RETURN_TO_PREVIOUS_KEYBOARD = booleanPreferencesKey("return_to_previous_keyboard")
        val SILENCE_AUTO_STOP_ENABLED = booleanPreferencesKey("silence_auto_stop_enabled")
        val SILENCE_AUTO_STOP_PAUSE_MS = intPreferencesKey("silence_auto_stop_pause_ms")
        val AUTO_SEND_AFTER_SILENCE_ENABLED = booleanPreferencesKey("auto_send_after_silence_enabled")
        val VOCABULARY = stringPreferencesKey("vocabulary")
        val POSTPROCESSING_VOCABULARY = stringPreferencesKey("postprocessing_vocabulary")
        val TEXT_REPLACEMENTS = stringPreferencesKey("text_replacements")

        // Post-processing config
        val PP_ENABLED = booleanPreferencesKey("pp_enabled")
        val LOCAL_TEXT_CONSENT = stringPreferencesKey("local_text_consent")
        val PP_PROVIDER = stringPreferencesKey("pp_provider")
        val PP_API_KEY = stringPreferencesKey("pp_api_key")
        val PP_ENDPOINT = stringPreferencesKey("pp_endpoint")
        val PP_MODEL = stringPreferencesKey("pp_model")
        val PP_TEMPERATURE = floatPreferencesKey("pp_temperature")
        val PP_PROMPT_FIX = stringPreferencesKey("pp_prompt_fix")
        val PP_PROMPT_SHORTEN = stringPreferencesKey("pp_prompt_shorten")
        val PP_PROMPT_EMOJI = stringPreferencesKey("pp_prompt_emoji")
        val PP_PROMPT_SUFFIX = stringPreferencesKey("pp_prompt_suffix")
        val PP_TRANSLATE_LANG = stringPreferencesKey("pp_translate_lang")
        val PP_TRANSLATE_MODEL = stringPreferencesKey("pp_translate_model")
        val PP_TERMINAL_VISIBLE = booleanPreferencesKey("pp_terminal_visible")
        val PP_CONTEXT_ENABLED = booleanPreferencesKey("pp_context_enabled")

        // Prominent disclosure for microphone use (shown once before requesting RECORD_AUDIO)
        val MIC_DISCLOSURE_ACCEPTED = booleanPreferencesKey("mic_disclosure_accepted")
        // GitHub update check. Off until the user turns it on: downloading an APK outside the
        // store the app came from needs explicit, informed consent (F-Droid inclusion policy).
        val UPDATE_CHECK_ENABLED = booleanPreferencesKey("update_check_enabled")
        val UPDATE_CONSENT_SHOWN = booleanPreferencesKey("update_consent_shown")

        // Set after an explicit denial with the rationale gone ("Don't ask again"). Android reports
        // "never asked" and that state identically; this flag tells them apart.
        val MIC_PERMISSION_DENIED_FOREVER = booleanPreferencesKey("mic_permission_denied_forever")

        // Post-processing toggle states (persist between sessions)
        val PP_FIX_ACTIVE = booleanPreferencesKey("pp_fix_active")
        val PP_SHORTEN_ACTIVE = booleanPreferencesKey("pp_shorten_active")
        val PP_EMOJI_ACTIVE = booleanPreferencesKey("pp_emoji_active")
        val PP_RHYME_ACTIVE = booleanPreferencesKey("pp_rhyme_active")
        val PP_TRANSLATE_ACTIVE = booleanPreferencesKey("pp_translate_active")
        val PP_TERMINAL_ACTIVE = booleanPreferencesKey("pp_terminal_active")
    }

    suspend fun load(): UserPreferences {
        val prefs = readEndpointSettings()
        return userPreferences(prefs, endpointProfiles(prefs))
    }

    internal data class KeyboardSnapshot(
        val prefs: UserPreferences,
        val postProcessing: PostProcessingPreferences?,
        val toggles: ToggleStates,
        val vocabulary: String,
        val dictionary: TextDictionaryPreferences
    )

    /** Keep the active server, Terminal visibility, modes and local consent on one revision. */
    internal suspend fun loadForKeyboard(): KeyboardSnapshot {
        val data = readEndpointSettings()
        return KeyboardSnapshot(
            userPreferences(data, endpointProfiles(data)), currentPostProcessing(data),
            toggleStates(data), data[Keys.VOCABULARY].orEmpty(), textDictionary(data)
        )
    }

    /** A single successful read gates the initial form, microphone prompt and update check. */
    internal class SetupSnapshot(
        val user: UserPreferences,
        val profiles: EndpointProfiles,
        val actionsPosition: SavedActionsPosition,
        val updatesEnabled: Boolean,
        val updateConsentShown: Boolean,
        val micDisclosed: Boolean
    )

    internal suspend fun loadForSetup(): SetupSnapshot {
        val prefs = readEndpointSettings()
        val profiles = endpointProfiles(prefs)
        return SetupSnapshot(
            userPreferences(prefs, profiles), profiles,
            SavedActionsPosition.fromOverride(prefs[Keys.SAVED_ACTIONS_LEFT]),
            updatesEnabled = prefs[Keys.UPDATE_CHECK_ENABLED] == true,
            updateConsentShown = prefs[Keys.UPDATE_CONSENT_SHOWN] == true,
            micDisclosed = prefs[Keys.MIC_DISCLOSURE_ACCEPTED] == true
        )
    }

    suspend fun loadEndpointProfiles(): EndpointProfiles = endpointProfiles(readEndpointSettings())

    /** Always scan for saved keys, but copy them into the transfer only on explicit request. */
    internal suspend fun snapshotForTransfer(includeApiKeys: Boolean = false): ExportSource = withContext(Dispatchers.IO) {
        pendingEndpointWrite?.join()
        transferLock.withLock {
            val prefs = context.store.data.first()
            val profiles = endpointProfiles(prefs)
            val user = userPreferences(prefs, profiles)
            val advanced = AdvancedPreferences(context)
            val keyboard = TransferKeyboard(
                theme = ThemeManager.current(context),
                interfaceLanguage = InterfaceLanguageManager.resolveActive(context),
                autoRecord = user.autoRecord,
                keepScreenOnWhileRecording = user.keepScreenOnWhileRecording,
                recordingSoundsEnabled = user.recordingSoundsEnabled,
                microphoneHapticsEnabled = user.microphoneHapticsEnabled,
                addTrailingSpace = user.addTrailingSpace,
                singleWordStripPunctuation = user.singleWordStripPunctuation,
                returnToPreviousKeyboard = user.returnToPreviousKeyboard,
                silenceAutoStopEnabled = user.silenceAutoStopEnabled,
                silenceAutoStopPauseMs = user.silenceAutoStopPauseMs,
                autoSendAfterSilenceEnabled = user.autoSendAfterSilenceEnabled,
                savedActionsPosition = SavedActionsPosition.fromOverride(prefs[Keys.SAVED_ACTIONS_LEFT]),
                compactTerminal = advanced.compactTerminal,
                quickCorrectionEnabled = advanced.quickCorrectionEnabled,
                textActionsEnabled = advanced.textActionsEnabled,
                quickCorrectionLayout = advanced.quickCorrectionLayout
            )
            val encodedRules = prefs[Keys.TEXT_REPLACEMENTS].orEmpty()
            val rules = TextDictionary.decodeRules(encodedRules)
            // The live matcher tolerates damaged storage by returning no rules. Such an
            // export could erase a valid dictionary on the destination device.
            check(encodedRules.isBlank() || encodedRules.trim() == "[]" || rules.isNotEmpty())
            val dictionary = TransferDictionary(
                recognitionHints = prefs[Keys.VOCABULARY].orEmpty(),
                postProcessingVocabulary = prefs[Keys.POSTPROCESSING_VOCABULARY].orEmpty(),
                replacements = rules
            )
            val pp = postProcessing(prefs)
            val connections = TransferConnections(
                profiles = profiles.profiles.map { TransferProfile.from(it, includeApiKeys) },
                activeIndex = profiles.profiles.indexOfFirst { it.id == profiles.activeId },
                languages = user.languages,
                activeLanguage = user.effectiveLanguage,
                prompt = user.prompt,
                postProcessing = TransferPostProcessing.from(pp, includeApiKeys),
                toggles = toggleStates(prefs)
            )
            val secrets = profiles.profiles.map { it.apiKey } + prefs[Keys.API_KEY].orEmpty() + pp.apiKey
            ExportSource(SettingsTransfer(dictionary, keyboard, connections), secrets.filter(String::isNotBlank).distinct())
        }
    }

    internal suspend fun importSettings(transfer: SettingsTransfer) {
        pendingEndpointWrite?.join()
        transferLock.withLock {
            // Complete the associated appearance writes once DataStore commits, even if the
            // importing activity is destroyed. Its replacement can then apply the new theme.
            withContext(Dispatchers.IO + NonCancellable) {
                context.store.edit { data ->
                    writeTransfer(data, transfer) { ids ->
                        if (BuildConfig.COMBINED_KEYBOARD) ConnectionChecks(context).requireChecks(ids)
                    }
                }
                transfer.keyboard?.let { keyboard ->
                    ThemeManager.store(context, keyboard.theme)
                    InterfaceLanguageManager.persist(context, keyboard.interfaceLanguage)
                    AdvancedPreferences(context).importKeyboard(keyboard)
                }
            }
        }
    }

    private suspend fun readEndpointSettings(): Preferences {
        pendingEndpointWrite?.join()
        return context.store.data.first()
    }

    private fun userPreferences(prefs: Preferences, profiles: EndpointProfiles): UserPreferences {
        val profile = profiles.active
        val systemLang = Locale.getDefault().language
        val systemEntry = TranscriptionLocale.resolve(systemLang)
        val defaultLang = systemEntry?.code ?: context.getString(R.string.default_language)
        val defaultPrompt = systemEntry?.defaultPrompt ?: context.getString(R.string.default_prompt)

        return UserPreferences(
            apiKey = profile.apiKey,
            endpoint = profile.endpoint,
            model = profile.model,
            audioUploadFormat = profile.audioUploadFormat,
            endpointProfileId = profile.id,
            authMode = profile.authMode,
            privateCa = profile.privateCa,
            backupProfile = profiles.backupFor(profile.id),
            languages = prefs[Keys.LANGUAGE] ?: defaultLang,
            activeLanguage = prefs[Keys.ACTIVE_LANGUAGE] ?: "",
            autoRecord = prefs[Keys.AUTO_RECORD] ?: false,
            keepScreenOnWhileRecording = prefs[Keys.KEEP_SCREEN_ON_WHILE_RECORDING] ?: true,
            recordingSoundsEnabled = prefs[Keys.RECORDING_SOUNDS_ENABLED] ?: false,
            microphoneHapticsEnabled = prefs[Keys.MICROPHONE_HAPTICS_ENABLED] ?: false,
            addTrailingSpace = prefs[Keys.ADD_TRAILING_SPACE] ?: true,
            prompt = prefs[Keys.PROMPT] ?: defaultPrompt,
            singleWordStripPunctuation = prefs[Keys.SINGLE_WORD_STRIP_PUNCT] ?: false,
            returnToPreviousKeyboard = prefs[Keys.RETURN_TO_PREVIOUS_KEYBOARD] ?: false,
            silenceAutoStopEnabled = prefs[Keys.SILENCE_AUTO_STOP_ENABLED] ?: false,
            silenceAutoStopPauseMs = SilenceAutoStopSettings.normalizePauseMs(
                prefs[Keys.SILENCE_AUTO_STOP_PAUSE_MS] ?: SilenceAutoStopSettings.DEFAULT_PAUSE_MS
            ),
            autoSendAfterSilenceEnabled = prefs[Keys.AUTO_SEND_AFTER_SILENCE_ENABLED] ?: false
        )
    }

    internal data class SavedConnection(val checkToken: String?, val activeLanguage: String)

    internal suspend fun save(prefs: UserPreferences, requireCheck: Boolean): SavedConnection {
        lateinit var language: String
        val write: (MutablePreferences) -> Unit = { data ->
            language = writeConnection(data, endpointProfiles(data), prefs)
        }
        val token = if (requireCheck) {
            withContext(Dispatchers.IO + NonCancellable) {
                ConnectionChecks(context).writes(context.store).save(prefs.endpointProfileId, write)
            }
        } else {
            context.store.edit { write(it) }
            null
        }
        return SavedConnection(token, language)
    }

    internal suspend fun finishConnectionCheck(id: String, token: String, success: Boolean): Boolean =
        withContext(Dispatchers.IO) {
            ConnectionChecks(context).writes(context.store).finish(id, token, success)
        }

    suspend fun selectEndpointProfile(id: String): EndpointProfiles = editEndpointProfiles { current ->
        require(current.profiles.any { it.id == id })
        current.copy(activeId = id)
    }

    suspend fun createEndpointProfile(name: String): EndpointProfiles {
        val profile = newEndpointProfile(UUID.randomUUID().toString(), profileName(name))
        return editEndpointProfiles { current ->
            EndpointProfiles(current.profiles + profile, profile.id)
        }
    }

    suspend fun renameEndpointProfile(id: String, name: String): EndpointProfiles =
        editEndpointProfiles { current ->
            val profile = current.profiles.first { it.id == id }
            current.withProfile(profile.copy(name = profileName(name)))
        }

    suspend fun deleteEndpointProfile(id: String): EndpointProfiles =
        editEndpointProfiles { it.withoutProfile(id) }

    suspend fun setBackupProfile(primary: EndpointProfile, backup: EndpointProfile?): EndpointProfiles =
        editEndpointProfiles {
            it.withBackup(primary, backup, ConnectionChecks(context)::needsCheck)
        }

    private fun profileName(name: String): String = name.trim().also {
        require(it.isNotBlank() && it.length <= EndpointProfile.MAX_NAME_LENGTH)
    }

    private fun newEndpointProfile(id: String, name: String) = EndpointProfile(
        id = id,
        name = name,
        apiKey = "",
        endpoint = context.getString(R.string.default_endpoint),
        model = context.getString(R.string.default_model),
        audioUploadFormat = AudioUploadFormat.AUTO
    )

    internal fun endpointProfiles(data: Preferences): EndpointProfiles {
        storedEndpointProfiles(data)?.let { return it }
        // Existing settings become the first profile after the normal DataStore migrations.
        val default = newEndpointProfile(EndpointProfile.DEFAULT_ID, "")
        val original = default.copy(
            apiKey = data[Keys.API_KEY] ?: default.apiKey,
            endpoint = data[Keys.ENDPOINT] ?: default.endpoint,
            model = data[Keys.MODEL] ?: default.model,
            audioUploadFormat = AudioUploadFormat.fromStorage(data[Keys.AUDIO_UPLOAD_FORMAT])
        )
        return EndpointProfiles(listOf(original), original.id)
    }

    private suspend fun editEndpointProfiles(
        transform: (EndpointProfiles) -> EndpointProfiles
    ): EndpointProfiles = endpointProfiles(context.store.edit { data ->
        writeEndpointProfiles(data, transform(endpointProfiles(data)))
    })

    /**
     * Persists only the language picked on the keyboard. Kept separate from [save] so the IME
     * can switch language without round-tripping (and possibly clobbering) the whole settings
     * object, which the settings screen may be editing at the same time.
     */
    suspend fun saveActiveLanguage(code: String) {
        context.store.edit { data ->
            data[Keys.ACTIVE_LANGUAGE] = code
        }
    }

    /** A stale chooser must not overwrite edits made in another settings window. */
    internal suspend fun selectDictationLanguage(previous: String, languages: String, code: String) {
        context.store.edit { data ->
            check(data[Keys.LANGUAGE] == null || data[Keys.LANGUAGE] == previous)
            data[Keys.LANGUAGE] = languages
            data[Keys.ACTIVE_LANGUAGE] = code
        }
    }

    suspend fun loadVocabulary(): String {
        val prefs = context.store.data.first()
        return prefs[Keys.VOCABULARY] ?: ""
    }

    suspend fun saveVocabulary(value: String) {
        context.store.edit { data ->
            data[Keys.VOCABULARY] = value
        }
    }

    private fun textDictionary(data: Preferences) = TextDictionaryPreferences(
        data[Keys.POSTPROCESSING_VOCABULARY].orEmpty(), data[Keys.TEXT_REPLACEMENTS].orEmpty()
    )

    suspend fun loadTextDictionary(): TextDictionaryPreferences = textDictionary(context.store.data.first())

    suspend fun loadPostProcessingVocabulary(): String = loadTextDictionary().postProcessingVocabulary

    suspend fun savePostProcessingVocabulary(value: String) {
        val normalized = TextDictionary.normalizeVocabulary(value)
        require(normalized.length <= TextDictionaryPreferences.MAX_POSTPROCESSING_CHARS)
        context.store.edit { it[Keys.POSTPROCESSING_VOCABULARY] = normalized }
    }

    suspend fun loadTextReplacements(): List<TextReplacementRules.Rule> =
        TextDictionary.decodeRules(loadTextDictionary().replacementRules)

    suspend fun saveTextReplacements(rules: List<TextReplacementRules.Rule>) {
        val encoded = TextDictionary.encodeRules(rules)
        context.store.edit { it[Keys.TEXT_REPLACEMENTS] = encoded }
    }

    internal val postProcessingSettings = context.store.data.map { postProcessing(it) }.distinctUntilChanged()

    private val pendingRevocations = AtomicInteger()

    suspend fun loadPostProcessing(): PostProcessingPreferences = currentPostProcessing(context.store.data.first())

    private fun currentPostProcessing(data: Preferences): PostProcessingPreferences {
        val saved = postProcessing(data)
        return if (pendingRevocations.get() == 0) saved else saved.copy(localConsent = "")
    }

    /** Only an explicit confirmation of the displayed settings can issue a fresh grant. */
    internal suspend fun saveAndEnableLocalEditing(
        previous: PostProcessingPreferences, prefs: PostProcessingPreferences
    ): Boolean {
        var saved = false
        context.store.edit { saved = confirmLocalEditing(it, previous, prefs) }
        return saved
    }

    /** Block requests immediately, even when the durable revoke waits behind an earlier save. */
    internal fun revokeLocalEditing(): suspend () -> Unit {
        pendingRevocations.incrementAndGet()
        return {
            try {
                context.store.edit { it.remove(Keys.LOCAL_TEXT_CONSENT) }
            } finally {
                pendingRevocations.decrementAndGet()
            }
        }
    }

    suspend fun savePostProcessing(prefs: PostProcessingPreferences) {
        context.store.edit { writePostProcessing(it, prefs) }
    }

    suspend fun setPostProcessingEnabled(value: Boolean) {
        context.store.edit { data ->
            data[Keys.PP_ENABLED] = value
        }
    }

    suspend fun setPostProcessingTerminalVisible(value: Boolean) {
        context.store.edit { data -> writeTerminalVisibility(data, value) }
    }

    suspend fun setPostProcessingContextEnabled(value: Boolean) {
        context.store.edit { data ->
            data[Keys.PP_CONTEXT_ENABLED] = value
        }
    }

    /**
     * One-time repair for prompts that were saved as overrides although they only repeated the
     * shipped default of some version; blanking them lets default improvements reach those users.
     */
    suspend fun normalizeStoredPrompts() {
        context.store.edit { data ->
            val current = postProcessing(data)
            val normalized = current.withNormalizedPrompts()
            if (normalized != current) writePostProcessing(data, normalized)
        }
    }

    suspend fun isMicDisclosureAccepted(): Boolean {
        val prefs = context.store.data.first()
        return prefs[Keys.MIC_DISCLOSURE_ACCEPTED] ?: false
    }

    suspend fun setMicDisclosureAccepted() {
        context.store.edit { data ->
            data[Keys.MIC_DISCLOSURE_ACCEPTED] = true
        }
    }

    /** Whether the app may poll GitHub Releases on its own. Default false. */
    suspend fun isUpdateCheckEnabled(): Boolean {
        val prefs = context.store.data.first()
        return prefs[Keys.UPDATE_CHECK_ENABLED] ?: false
    }

    suspend fun setUpdateCheckEnabled(value: Boolean) {
        context.store.edit { data ->
            data[Keys.UPDATE_CHECK_ENABLED] = value
            data[Keys.UPDATE_CONSENT_SHOWN] = true
        }
    }

    val savedActionsPosition = context.store.data.map { SavedActionsPosition.fromOverride(it[Keys.SAVED_ACTIONS_LEFT]) }

    suspend fun setSavedActionsPosition(position: SavedActionsPosition) {
        context.store.edit { writeSavedActionsPosition(it, position) }
    }

    /** Keyboard switches save only their own value, without applying unfinished provider edits. */
    suspend fun setAutoRecord(value: Boolean) {
        context.store.edit { it[Keys.AUTO_RECORD] = value }
    }

    suspend fun setKeepScreenOnWhileRecording(value: Boolean) {
        context.store.edit { it[Keys.KEEP_SCREEN_ON_WHILE_RECORDING] = value }
    }

    suspend fun setRecordingSoundsEnabled(value: Boolean) {
        context.store.edit { it[Keys.RECORDING_SOUNDS_ENABLED] = value }
    }

    suspend fun setMicrophoneHapticsEnabled(value: Boolean) {
        context.store.edit { it[Keys.MICROPHONE_HAPTICS_ENABLED] = value }
    }

    suspend fun setAddTrailingSpace(value: Boolean) {
        context.store.edit { it[Keys.ADD_TRAILING_SPACE] = value }
    }

    suspend fun setSingleWordStripPunctuation(value: Boolean) {
        context.store.edit { it[Keys.SINGLE_WORD_STRIP_PUNCT] = value }
    }

    /** Saved as soon as the switch is flipped, not only with the rest of the screen on Apply. */
    suspend fun setReturnToPreviousKeyboard(value: Boolean) {
        context.store.edit { data ->
            data[Keys.RETURN_TO_PREVIOUS_KEYBOARD] = value
        }
    }

    /** Only the keyboard toggle changes, without overwriting settings being edited elsewhere. */
    suspend fun setSilenceAutoStopEnabled(value: Boolean) {
        context.store.edit { it[Keys.SILENCE_AUTO_STOP_ENABLED] = value }
    }

    /** Sending is opt-in and saves independently of unfinished provider edits. */
    suspend fun setAutoSendAfterSilenceEnabled(value: Boolean) {
        context.store.edit { it[Keys.AUTO_SEND_AFTER_SILENCE_ENABLED] = value }
    }

    /** Slider changes persist independently of the provider's network validation on Apply. */
    suspend fun setSilenceAutoStopPauseMs(value: Int) {
        context.store.edit {
            it[Keys.SILENCE_AUTO_STOP_PAUSE_MS] = SilenceAutoStopSettings.normalizePauseMs(value)
        }
    }

    suspend fun setUpdateConsentShown() {
        context.store.edit { data ->
            data[Keys.UPDATE_CONSENT_SHOWN] = true
        }
    }

    suspend fun isMicPermissionDeniedForever(): Boolean {
        val prefs = context.store.data.first()
        return prefs[Keys.MIC_PERMISSION_DENIED_FOREVER] ?: false
    }

    suspend fun setMicPermissionDeniedForever(value: Boolean) {
        context.store.edit { data ->
            data[Keys.MIC_PERMISSION_DENIED_FOREVER] = value
        }
    }

    private fun toggleStates(prefs: Preferences): ToggleStates {
        return ToggleStates(
            fixActive = prefs[Keys.PP_FIX_ACTIVE] ?: false,
            shortenActive = prefs[Keys.PP_SHORTEN_ACTIVE] ?: false,
            emojiActive = prefs[Keys.PP_EMOJI_ACTIVE] ?: false,
            rhymeActive = prefs[Keys.PP_RHYME_ACTIVE] ?: false,
            translateActive = prefs[Keys.PP_TRANSLATE_ACTIVE] ?: false,
            terminalActive = prefs[Keys.PP_TERMINAL_VISIBLE] == true && prefs[Keys.PP_TERMINAL_ACTIVE] == true
        )
    }

    suspend fun saveToggleStates(states: ToggleStates) {
        context.store.edit { writeToggleStates(it, states) }
    }

    internal companion object {
        /** Only a missing registry belongs to an installation using the legacy keys. */
        internal fun storedEndpointProfiles(data: Preferences): EndpointProfiles? {
            val key: Preferences.Key<*> = Keys.ENDPOINT_PROFILES
            val encoded = data[key] ?: return null
            if (encoded !is String) throw IOException("Invalid speech profile registry")
            return EndpointProfiles.decode(encoded)
        }

        private fun writeSavedActionsPosition(data: MutablePreferences, position: SavedActionsPosition) {
            val left = position.leftOverride
            if (left == null) data.remove(Keys.SAVED_ACTIONS_LEFT) else data[Keys.SAVED_ACTIONS_LEFT] = left
        }

        /** All selected DataStore fields change in one edit, after the complete input passes validation. */
        fun writeTransfer(
            data: MutablePreferences,
            transfer: SettingsTransfer,
            beforeProfileImport: (List<String>) -> Unit = {}
        ) {
            SettingsTransferCodec.validate(transfer)
            // A damaged registry may still contain recoverable credentials. Check before
            // replacing any sections or registering pending connection checks.
            if (transfer.connections != null) storedEndpointProfiles(data)
            transfer.dictionary?.let {
                data[Keys.VOCABULARY] = it.recognitionHints
                data[Keys.POSTPROCESSING_VOCABULARY] = it.postProcessingVocabulary
                data[Keys.TEXT_REPLACEMENTS] = TextDictionary.encodeRules(it.replacements)
            }
            transfer.keyboard?.let {
                data[Keys.AUTO_RECORD] = it.autoRecord
                data[Keys.KEEP_SCREEN_ON_WHILE_RECORDING] = it.keepScreenOnWhileRecording
                data[Keys.RECORDING_SOUNDS_ENABLED] = it.recordingSoundsEnabled
                data[Keys.MICROPHONE_HAPTICS_ENABLED] = it.microphoneHapticsEnabled
                data[Keys.ADD_TRAILING_SPACE] = it.addTrailingSpace
                data[Keys.SINGLE_WORD_STRIP_PUNCT] = it.singleWordStripPunctuation
                data[Keys.RETURN_TO_PREVIOUS_KEYBOARD] = it.returnToPreviousKeyboard
                data[Keys.SILENCE_AUTO_STOP_ENABLED] = it.silenceAutoStopEnabled
                data[Keys.SILENCE_AUTO_STOP_PAUSE_MS] = it.silenceAutoStopPauseMs
                data[Keys.AUTO_SEND_AFTER_SILENCE_ENABLED] = it.autoSendAfterSilenceEnabled
                writeSavedActionsPosition(data, it.savedActionsPosition)
            }
            transfer.connections?.let { connections ->
                val profiles = connections.profiles.map { it.newProfile() }
                // Fresh IDs carry no device-local approval, including inactive and keyless profiles.
                beforeProfileImport(profiles.map { it.id })
                writeEndpointProfiles(data, EndpointProfiles(profiles, profiles[connections.activeIndex].id))
                data[Keys.LANGUAGE] = connections.languages
                data[Keys.ACTIVE_LANGUAGE] = connections.activeLanguage
                data[Keys.PROMPT] = connections.prompt
                data.remove(Keys.LOCAL_TEXT_CONSENT)
                writePostProcessing(data, connections.postProcessing.toPreferences())
                writeToggleStates(data, connections.toggles)
            }
        }

        /** The server form owns the connection, language list and prompt. Keyboard switches save
         * independently and may have changed since that form was opened. */
        internal fun writeConnection(
            data: MutablePreferences, profiles: EndpointProfiles, prefs: UserPreferences
        ): String {
            val profile = profiles.active
            check(profile.id == prefs.endpointProfileId) { "The active endpoint profile changed" }
            require(prefs.privateCa?.matches(prefs.endpoint) != false)
            val editedProfile = profile.copy(
                apiKey = prefs.apiKey,
                endpoint = prefs.endpoint,
                model = prefs.model,
                audioUploadFormat = prefs.audioUploadFormat,
                authMode = prefs.authMode,
                privateCa = prefs.privateCa
            )
            writeEndpointProfiles(data, profiles.withProfile(editedProfile))
            // The language key may have moved on while the user was editing this form.
            val active = prefs.copy(activeLanguage = data[Keys.ACTIVE_LANGUAGE] ?: prefs.activeLanguage)
                .effectiveLanguage
            data[Keys.LANGUAGE] = prefs.languages
            data[Keys.ACTIVE_LANGUAGE] = active
            data[Keys.PROMPT] = prefs.prompt
            return active
        }

        private fun writeEndpointProfiles(data: MutablePreferences, profiles: EndpointProfiles) {
            ConnectionCheckWrites.retainProfiles(data, profiles.profiles.map { it.id }.toSet())
            data[Keys.ENDPOINT_PROFILES] = profiles.encode()
            // Save the registry and retire the old keys in the same transaction.
            data.remove(Keys.API_KEY)
            data.remove(Keys.ENDPOINT)
            data.remove(Keys.MODEL)
            data.remove(Keys.AUDIO_UPLOAD_FORMAT)
        }

        internal fun postProcessing(prefs: Preferences): PostProcessingPreferences {
            return PostProcessingPreferences(
                localConsent = prefs[Keys.LOCAL_TEXT_CONSENT].orEmpty(),
                enabled = prefs[Keys.PP_ENABLED] ?: false,
                provider = prefs[Keys.PP_PROVIDER] ?: PostProcessingPreferences.PROVIDER_CLAUDE,
                apiKey = prefs[Keys.PP_API_KEY] ?: "",
                endpoint = prefs[Keys.PP_ENDPOINT] ?: "",
                model = prefs[Keys.PP_MODEL] ?: "",
                temperature = prefs[Keys.PP_TEMPERATURE] ?: PostProcessingPreferences.DEFAULT_TEMPERATURE,
                promptFix = prefs[Keys.PP_PROMPT_FIX] ?: "",
                promptShorten = prefs[Keys.PP_PROMPT_SHORTEN] ?: "",
                promptEmoji = prefs[Keys.PP_PROMPT_EMOJI] ?: "",
                promptSuffix = prefs[Keys.PP_PROMPT_SUFFIX] ?: "",
                translateLang = prefs[Keys.PP_TRANSLATE_LANG] ?: "en",
                translateModel = prefs[Keys.PP_TRANSLATE_MODEL] ?: "",
                terminalVisible = prefs[Keys.PP_TERMINAL_VISIBLE] ?: false,
                contextEnabled = prefs[Keys.PP_CONTEXT_ENABLED] ?: false
            )
        }

        internal fun confirmLocalEditing(
            data: MutablePreferences, previous: PostProcessingPreferences, prefs: PostProcessingPreferences
        ): Boolean {
            if (postProcessing(data) != previous || !prefs.canEditLocalText()) return false
            // Translation shares the connection but its model is hidden in the local form.
            // Never forward the previous provider's private model name to a new endpoint.
            val sameProvider = previous.provider == prefs.provider &&
                previous.resolvedEndpoint() == prefs.resolvedEndpoint()
            writePostProcessing(data, if (sameProvider) prefs else prefs.copy(translateModel = ""))
            data[Keys.LOCAL_TEXT_CONSENT] = java.util.UUID.randomUUID().toString()
            return true
        }

        internal fun writePostProcessing(data: MutablePreferences, prefs: PostProcessingPreferences) {
            // A stale form, a restore or a change back to an old endpoint must never re-grant access.
            if (!postProcessing(data).sameLocalSettings(prefs)) data.remove(Keys.LOCAL_TEXT_CONSENT)
            data[Keys.PP_ENABLED] = prefs.enabled
            data[Keys.PP_PROVIDER] = prefs.provider
            data[Keys.PP_API_KEY] = prefs.apiKey
            data[Keys.PP_ENDPOINT] = prefs.endpoint
            data[Keys.PP_MODEL] = prefs.model
            data[Keys.PP_TEMPERATURE] = prefs.temperature
            data[Keys.PP_PROMPT_FIX] = prefs.promptFix
            data[Keys.PP_PROMPT_SHORTEN] = prefs.promptShorten
            data[Keys.PP_PROMPT_EMOJI] = prefs.promptEmoji
            data[Keys.PP_PROMPT_SUFFIX] = prefs.promptSuffix
            data[Keys.PP_TRANSLATE_LANG] = prefs.translateLang
            data[Keys.PP_TRANSLATE_MODEL] = prefs.translateModel
            writeTerminalVisibility(data, prefs.terminalVisible)
            data[Keys.PP_CONTEXT_ENABLED] = prefs.contextEnabled
        }

        internal fun writeTerminalVisibility(data: MutablePreferences, visible: Boolean) {
            // Retire stale hidden state on upgrade, including when first revealing the button.
            if (!visible || data[Keys.PP_TERMINAL_VISIBLE] != true) data[Keys.PP_TERMINAL_ACTIVE] = false
            data[Keys.PP_TERMINAL_VISIBLE] = visible
        }

        private fun writeToggleStates(data: MutablePreferences, states: ToggleStates) {
            data[Keys.PP_FIX_ACTIVE] = states.fixActive
            data[Keys.PP_SHORTEN_ACTIVE] = states.shortenActive
            data[Keys.PP_EMOJI_ACTIVE] = states.emojiActive
            data[Keys.PP_RHYME_ACTIVE] = states.rhymeActive
            data[Keys.PP_TRANSLATE_ACTIVE] = states.translateActive
            data[Keys.PP_TERMINAL_ACTIVE] = states.terminalActive && data[Keys.PP_TERMINAL_VISIBLE] == true
        }
    }

    data class ToggleStates(
        val fixActive: Boolean = false,
        val shortenActive: Boolean = false,
        val emojiActive: Boolean = false,
        val rhymeActive: Boolean = false,
        val translateActive: Boolean = false,
        val terminalActive: Boolean = false
    )
}
