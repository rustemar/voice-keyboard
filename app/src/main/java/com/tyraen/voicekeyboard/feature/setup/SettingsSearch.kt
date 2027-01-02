package com.tyraen.voicekeyboard.feature.setup

import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.speech.RecognitionService
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ListView
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.text.buildSpannedString
import androidx.core.text.color
import androidx.core.text.scale
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.tyraen.voicekeyboard.BuildConfig
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.app.ServiceLocator
import com.tyraen.voicekeyboard.core.config.ProviderPresets
import com.tyraen.voicekeyboard.feature.update.UpdateChannel
import java.text.Normalizer
import java.util.Locale

/** The index contains resource IDs only. Never index the form, profile names or saved values. */
internal data class SettingLink(
    @StringRes val title: Int,
    @StringRes val parent: Int,
    val page: GuidePage,
    @IdRes val target: Int = 0,
    @IdRes val expand: Int = 0,
    val aliases: List<Int> = emptyList()
)

internal fun settingLinks(
    mode: GuideMode, combined: Boolean, updates: UpdateChannel, supportsLiveDraft: Boolean = false,
    supportsRecognition: Boolean = false, localReady: Boolean = false, localEditing: Boolean = false,
    available: (Int) -> Boolean
): List<SettingLink> = buildList {
    if (mode.hasDeviceEngine) {
        // The home screen's language picker edits the active route. Don't send server users to models.
        val aliases = if (mode.onDevice && !localReady) listOf(R.string.cd_dictation_language) else emptyList()
        add(SettingLink(R.string.guide_models, R.string.settings_language, GuidePage.HOME, aliases = aliases))
    }
    if (mode.onDevice && localReady) {
        add(SettingLink(R.string.cd_dictation_language, R.string.guide_device, GuidePage.HOME))
        add(SettingLink(R.string.guide_try, R.string.guide_device, GuidePage.HOME))
    }
    if (mode.onDevice && supportsLiveDraft) {
        add(SettingLink(R.string.live_draft, R.string.guide_models, GuidePage.HOME))
    }
    if (combined) {
        add(SettingLink(R.string.update_check, R.string.settings_section_about, GuidePage.ABOUT, R.id.btnCheckUpdate))
        if (updates.allowsCheck(manual = false)) {
            add(SettingLink(R.string.update_check_auto, R.string.settings_section_about, GuidePage.ABOUT, R.id.switchUpdateCheck))
        }
    }
    val profiles = if (mode.hasDeviceEngine) R.string.guide_remote_profiles else R.string.guide_profiles
    fun profile(label: Int, field: Int, details: Boolean = false) {
        add(SettingLink(label, profiles, GuidePage.PROFILES, field, if (details) R.id.btnRecognitionDetails else 0))
    }
    profile(R.string.endpoint_profile_label, R.id.btnEndpointProfile)
    profile(R.string.endpoint_profile_manage, R.id.btnManageEndpointProfiles)
    profile(R.string.backup_profile_label, R.id.btnBackupProfile)
    profile(R.string.preset_label, R.id.spinnerSttPreset)
    if (available(R.id.openRouterSpeechOptions)) profile(R.string.stt_openrouter_choose_model, R.id.btnOpenRouterModel)
    if (available(R.id.switchNoApiKey)) profile(R.string.stt_use_without_key, R.id.switchNoApiKey)
    if (available(R.id.editApiKey)) profile(R.string.settings_api_key, R.id.editApiKey)
    profile(R.string.settings_language, R.id.dictationLanguageHint)
    profile(R.string.server_address_required, R.id.editEndpoint, true)
    if (available(R.id.btnPrivateCa)) profile(R.string.private_ca_choose, R.id.btnPrivateCa, true)
    profile(R.string.server_model_required, R.id.editModel, true)
    profile(R.string.audio_upload_format_label, R.id.spinnerAudioUploadFormat, true)
    profile(R.string.settings_prompt, R.id.editPrompt, true)

    fun recording(label: Int, field: Int) {
        add(SettingLink(label, R.string.guide_speech, GuidePage.RECORDING, field))
    }
    recording(R.string.settings_auto_record, R.id.switchAutoRecord)
    recording(R.string.keep_screen_on_while_recording, R.id.switchKeepScreenOnWhileRecording)
    recording(R.string.settings_recording_sounds, R.id.switchRecordingSounds)
    recording(R.string.settings_recording_sounds_preview, R.id.btnPreviewRecordingSounds)
    recording(R.string.settings_microphone_haptics, R.id.switchMicrophoneHaptics)
    recording(R.string.settings_silence_auto_stop, R.id.switchSilenceAutoStop)
    // Show the prerequisite when disabled. Following a search result never opts in.
    fun pause(label: Int, field: Int) {
        add(SettingLink(label, R.string.settings_silence_auto_stop, GuidePage.RECORDING,
            if (available(R.id.pauseOptions)) field else R.id.switchSilenceAutoStop))
    }
    pause(R.string.settings_silence_auto_stop_pause, R.id.seekSilenceAutoStopPause)
    pause(R.string.settings_auto_send_after_silence, R.id.switchAutoSendAfterSilence)

    fun keyboard(label: Int, field: Int = 0) {
        add(SettingLink(label, R.string.settings_section_keyboard, GuidePage.KEYBOARD, field))
    }
    keyboard(R.string.guide_mic)
    if (combined) {
        keyboard(R.string.qc_beta_title, R.id.switchQuickCorrection)
        keyboard(R.string.typing_glide, R.id.switchGestureTyping)
        keyboard(R.string.typing_capitalize, R.id.switchCapitalizeSentences)
        keyboard(R.string.typing_letters, R.id.switchLettersFirst)
        keyboard(R.string.clipboard_history_enable, R.id.switchClipboardHistory)
    }
    keyboard(R.string.keyboard_open_settings, R.id.btnEnableKeyboard)
    keyboard(R.string.keyboard_switch, R.id.btnSwitchKeyboard)
    keyboard(R.string.settings_theme, R.id.spinnerTheme)
    keyboard(R.string.settings_interface_language, R.id.spinnerLanguage)
    keyboard(R.string.settings_saved_actions_position, R.id.spinnerSavedActions)
    keyboard(R.string.settings_return_to_previous_keyboard, R.id.switchReturnToPreviousKeyboard)

    fun text(label: Int, field: Int, parent: Int = R.string.guide_text, aliases: List<Int> = emptyList()) {
        add(SettingLink(label, parent, GuidePage.TEXT, field, aliases = aliases))
    }
    text(R.string.settings_add_space, R.id.switchAddSpace)
    text(R.string.settings_single_word_strip_punct, R.id.switchSingleWordStripPunct)
    text(R.string.vocabulary_open_settings, R.id.btnVocabulary)
    text(R.string.dictionary_section_replacements, R.id.btnVocabulary, R.string.vocabulary_open_settings)
    text(R.string.pp_open_settings, R.id.btnPostProcessing,
        aliases = if (mode.showServerTools) listOf(R.string.pp_enable) else emptyList())
    text(R.string.pp_prompts_title, R.id.btnPostProcessing, R.string.pp_settings_title,
        aliases = if (mode.showServerTools) listOf(R.string.pp_prompt_shorten_label,
            R.string.pp_prompt_emoji_label, R.string.pp_prompt_suffix_label) else emptyList())
    // Users can still revoke this consent after switching to server dictation.
    if (mode.onDevice || localEditing) text(R.string.local_pp_send, R.id.btnPostProcessing, R.string.pp_settings_title)
    if (mode.showServerTools) {
        text(R.string.pp_translate_title, R.id.btnPostProcessing, R.string.pp_settings_title)
        text(R.string.pp_context_enable, R.id.btnPostProcessing, R.string.pp_settings_title)
        text(R.string.pp_terminal_visible, R.id.btnPostProcessing, R.string.pp_settings_title)
        text(R.string.dictionary_section_recognition, R.id.btnVocabulary, R.string.vocabulary_open_settings)
        text(R.string.dictionary_section_postprocessing, R.id.btnVocabulary, R.string.vocabulary_open_settings)
    }

    add(SettingLink(R.string.transfer_title, R.string.guide_more, GuidePage.MORE, R.id.btnTransferSettings))
    add(SettingLink(R.string.settings_additional_features, R.string.guide_more, GuidePage.MORE, R.id.btnAdvancedSettings))
    fun advanced(label: Int, section: Int = R.string.settings_additional_features) {
        add(SettingLink(label, section, GuidePage.MORE, R.id.btnAdvancedSettings))
    }
    if (!combined) advanced(R.string.qc_beta_title)
    if (supportsRecognition) {
        add(SettingLink(R.string.recognition_apps_allow, R.string.recognition_apps, GuidePage.MORE,
            R.id.btnAdvancedSettings, aliases = if (mode.showServerTools)
                listOf(R.string.recognition_select, R.string.recognition_setup) else emptyList()))
        if (mode.showServerTools) advanced(R.string.recognition_offline_allow, R.string.recognition_apps)
    }
    advanced(R.string.terminal_review_dictation, R.string.pp_terminal)
    if (mode.showServerTools) {
        advanced(R.string.text_actions_beta_title)
        advanced(R.string.terminal_compact_show, R.string.pp_terminal)
    }
    if (mode.useSavedServer) {
        add(SettingLink(R.string.test_section_title, R.string.settings_section_diagnostics, GuidePage.MORE,
            R.id.setupServerTest, R.id.btnDiagnostics))
    }
    add(SettingLink(R.string.logs_section_title, R.string.guide_more, GuidePage.MORE,
        R.id.btnSaveLogs, R.id.btnDiagnostics))
    add(SettingLink(R.string.guide_open, R.string.guide_change, GuidePage.START))
}

// Include public model and provider names even if the UI uses another language.
// Keep the search vocabulary independent of all stored credentials and profiles.
internal fun settingKeywords(@StringRes title: Int, text: (Int) -> String): String {
    fun labels(vararg ids: Int) = ids.joinToString(" ", transform = text)
    return when (title) {
        R.string.server_address_required -> labels(R.string.settings_endpoint, R.string.search_server_terms)
        R.string.server_model_required -> text(R.string.settings_model)
        R.string.stt_openrouter_choose_model -> "OpenRouter " + text(R.string.stt_openrouter_custom_model)
        R.string.settings_api_key -> labels(R.string.server_key_required, R.string.server_key_conditional)
        R.string.settings_language -> labels(R.string.cd_dictation_language, R.string.dictation_optional,
            R.string.dictation_add, R.string.dictation_code, R.string.dictation_auto, R.string.search_detection_terms)
        R.string.private_ca_choose -> "TLS HTTPS " + labels(R.string.private_ca_title, R.string.private_ca_reset)
        R.string.audio_upload_format_label -> labels(R.string.audio_upload_format_auto, R.string.audio_upload_format_wav)
        R.string.settings_prompt -> text(R.string.search_formatting_terms)
        R.string.settings_theme -> labels(R.string.theme_auto, R.string.theme_light, R.string.theme_dark)
        R.string.keyboard_open_settings -> labels(R.string.settings_manage_keyboards, R.string.guide_input)
        R.string.guide_mic -> text(R.string.guide_granted)
        R.string.settings_add_space -> text(R.string.search_space_terms)
        R.string.settings_single_word_strip_punct -> text(R.string.search_punctuation_terms)
        R.string.settings_auto_record -> text(R.string.search_record_start_terms)
        R.string.settings_silence_auto_stop -> text(R.string.search_auto_stop_terms)
        R.string.settings_silence_auto_stop_pause -> text(R.string.search_pause_terms)
        R.string.settings_auto_send_after_silence -> text(R.string.search_auto_send_terms)
        R.string.vocabulary_open_settings -> labels(R.string.search_dictionary_terms, R.string.transfer_dictionary)
        R.string.terminal_review_dictation -> "Termux Termius ConnectBot JuiceSSH " +
            labels(R.string.search_terminal_terms, R.string.settings_additional_features)
        R.string.terminal_compact_show, R.string.recognition_apps_allow, R.string.recognition_offline_allow ->
            text(R.string.settings_additional_features)
        R.string.guide_try -> text(R.string.test_section_title)
        R.string.test_section_title -> text(R.string.guide_try)
        R.string.guide_models -> "TinyASR TinyLID GigaAM Whisper Parakeet Cohere Transcribe 2.0 Nano offline " +
            labels(R.string.tiny_auto, R.string.tiny_detect, R.string.guide_device, R.string.search_model_terms)
        R.string.cd_dictation_language -> text(R.string.search_detection_terms)
        R.string.live_draft -> "TinyASR live preview draft " + labels(R.string.live_draft_label, R.string.search_live_draft_terms)
        R.string.typing_glide -> "swipe glide " + text(R.string.search_glide_terms)
        R.string.settings_saved_actions_position -> labels(R.string.settings_saved_actions_left,
            R.string.settings_saved_actions_right, R.string.settings_saved_actions_auto, R.string.search_saved_buttons_terms)
        R.string.pp_open_settings -> ProviderPresets.postProcessing.joinToString(" ") { it.name } + " " +
            labels(R.string.pp_api_key, R.string.pp_model, R.string.pp_temperature,
                R.string.pp_settings_title, R.string.pp_endpoint, R.string.pp_api_format, R.string.search_editing_terms)
        R.string.pp_prompts_title -> text(R.string.pp_prompt_fix_label)
        R.string.local_pp_send -> text(R.string.local_edit_stop)
        R.string.pp_translate_title -> labels(R.string.pp_translate_lang, R.string.pp_translate_model)
        R.string.logs_section_title -> labels(R.string.settings_section_diagnostics,
            R.string.logs_save, R.string.logs_share, R.string.logs_clear)
        R.string.transfer_title -> labels(R.string.transfer_dictionary, R.string.transfer_connections, R.string.transfer_include_keys)
        R.string.preset_label -> ProviderPresets.speechToText.joinToString(" ") { it.name }
        else -> ""
    }
}

internal class SettingsIndex(
    links: List<SettingLink>,
    text: (Int) -> String,
    english: ((Int) -> String)? = null
) {
    private class Entry(val link: SettingLink, labels: List<(Int) -> String>) {
        private val titles = labels.map { normalize(it(link.title)) }
        private val terms = normalize(labels.joinToString(" ") { text ->
            settingKeywords(link.title, text) + " " + link.aliases.joinToString(" ", transform = text)
        })
        private val section = normalize(labels.joinToString(" ") { it(link.parent) })

        // A section name like “Recording and pauses” matches every row in that section.
        // Put a direct hit on “Pause before stopping” ahead of those matches.
        fun rank(phrase: String, words: List<String>): Int? {
            if (phrase in titles) return 0
            if (titles.any { it.startsWith(phrase) }) return 1
            var rank = 2
            for (word in words) {
                when {
                    titles.any { word in it } -> continue
                    word in terms -> rank = maxOf(rank, 3)
                    word in section -> rank = 4
                    else -> return null
                }
            }
            return rank
        }
    }

    private val entries = listOfNotNull(text, english).let { labels -> links.map { Entry(it, labels) } }

    fun search(query: String): List<SettingLink> {
        val phrase = normalize(query)
        if (phrase.isEmpty()) return if (query.isBlank()) entries.map { it.link } else emptyList()
        val words = phrase.split(' ')
        return entries.mapNotNull { entry ->
            entry.rank(phrase, words)?.let { it to entry.link }
        }.sortedBy { it.first }.map { it.second }
    }

    private companion object {
        val separators = Regex("[^\\p{L}\\p{N}\\p{M}]+")
        val accents = Regex("([a-zα-ω])\\p{M}+")
        val arabicMarks = Regex("[\u0640\u064b-\u065f\u0670]+")

        fun normalize(text: String): String {
            // Fold width and common keyboard variants. Keep meaningful marks such as Hindi
            // vowel signs, Japanese dakuten and the breve in й and ў.
            val folded = Normalizer.normalize(text, Normalizer.Form.NFKD).lowercase(Locale.ROOT)
                .replace(accents, "$1").replace(arabicMarks, "")
                .replace('ς', 'σ').replace('ı', 'i').replace('ł', 'l').replace("ß", "ss")
                .replace('ي', 'ی').replace('ك', 'ک')
            return Normalizer.normalize(folded, Normalizer.Form.NFC)
                .replace('ё', 'е').replace(separators, " ").trim()
        }
    }
}

internal fun SetupActivity.showSettingsSearch(mode: GuideMode, localEditing: Boolean, open: (SettingLink) -> Unit) {
    val device = ServiceLocator.onDeviceSpeech
    val links = settingLinks(mode, BuildConfig.COMBINED_KEYBOARD, UpdateChannel.forBuild(BuildConfig.BUILD_TYPE),
        localReady = mode.onDevice && device?.localModelTitle != null,
        localEditing = localEditing,
        supportsLiveDraft = device?.supportsLiveDraft == true,
        supportsRecognition = packageManager.resolveService(
            Intent(RecognitionService.SERVICE_INTERFACE).setPackage(packageName), 0
        ) != null) {
        findViewById<View>(it).run { isVisible && isEnabled }
    }
    val content = layoutInflater.inflate(R.layout.settings_search, null)
    ViewCompat.setAccessibilityPaneTitle(content, getString(R.string.settings_search_hint))
    val query = content.findViewById<EditText>(R.id.searchQuery)
    val clear = content.findViewById<View>(R.id.clearSettingsSearch)
    clear.setOnClickListener {
        query.text.clear()
        query.requestFocus()
    }
    query.privateImeOptions = SettingsMode.SETUP_INPUT
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        query.imeOptions = query.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        query.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }
    val results = content.findViewById<ListView>(R.id.searchResults)
    results.emptyView = content.findViewById(R.id.searchEmpty)
    val adapter = ArrayAdapter<CharSequence>(this, R.layout.settings_search_result)
    results.adapter = adapter
    // Also accept names from the English documentation in a translated interface.
    val english = if (resources.configuration.locales[0].language == "en") null else
        createConfigurationContext(Configuration(resources.configuration).apply { setLocale(Locale.ENGLISH) })
    val index = SettingsIndex(links, ::getString, english?.let { it::getString })
    val secondary = getColor(R.color.settings_secondary)
    var matches = links
    fun filter(input: String) {
        clear.isVisible = input.isNotEmpty()
        matches = index.search(input)
        adapter.setNotifyOnChange(false)
        adapter.clear()
        for (link in matches) adapter.add(buildSpannedString {
            append(getString(link.title))
            append('\n')
            color(secondary) { scale(.86f) { append(getString(link.parent)) } }
        })
        adapter.notifyDataSetChanged()
        results.setSelection(0)
    }
    filter("")
    query.doAfterTextChanged { filter(it.toString()) }
    val dialog = AlertDialog.Builder(this).setView(content)
        .setNegativeButton(android.R.string.cancel, null).create()
    val closeOnDestroy = object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) = dialog.dismiss()
    }
    lifecycle.addObserver(closeOnDestroy)
    dialog.setOnDismissListener { lifecycle.removeObserver(closeOnDestroy) }
    results.setOnItemClickListener { _, _, position, _ ->
        val link = matches.getOrNull(position) ?: return@setOnItemClickListener
        dialog.dismiss()
        // The keyboard can switch models or leave on-device mode while search is open.
        if (device?.localEnabled != mode.localEnabled) return@setOnItemClickListener
        when (link.title) {
            R.string.live_draft -> if (device?.supportsLiveDraft != true) return@setOnItemClickListener
            R.string.cd_dictation_language, R.string.guide_try ->
                if (device?.localModelTitle == null) return@setOnItemClickListener
        }
        open(link)
    }
    query.requestFocus()
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
        WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
    dialog.show()
}
