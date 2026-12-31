package com.tyraen.voicekeyboard.feature.setup

import android.content.Intent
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
import androidx.core.text.scale
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.tyraen.voicekeyboard.BuildConfig
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.app.ServiceLocator
import com.tyraen.voicekeyboard.core.config.ProviderPresets
import com.tyraen.voicekeyboard.feature.update.UpdateChannel

/** The index contains resource IDs only. Never index the form, profile names or saved values. */
internal data class SettingLink(
    @StringRes val title: Int,
    @StringRes val parent: Int,
    val page: GuidePage,
    @IdRes val target: Int = 0,
    @IdRes val expand: Int = 0
)

internal fun settingLinks(
    mode: GuideMode, combined: Boolean, updates: UpdateChannel, supportsLiveDraft: Boolean = false,
    supportsRecognition: Boolean = false, available: (Int) -> Boolean
): List<SettingLink> = buildList {
    if (mode.hasDeviceEngine) add(SettingLink(R.string.guide_models, R.string.settings_language, GuidePage.HOME))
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
    if (available(R.id.switchNoApiKey)) profile(R.string.stt_use_without_key, R.id.switchNoApiKey)
    if (available(R.id.editApiKey)) profile(R.string.settings_api_key, R.id.editApiKey)
    profile(R.string.settings_language, R.id.dictationLanguageHint)
    profile(R.string.settings_endpoint, R.id.editEndpoint, true)
    if (available(R.id.btnPrivateCa)) profile(R.string.private_ca_choose, R.id.btnPrivateCa, true)
    profile(R.string.settings_model, R.id.editModel, true)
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
    }
    keyboard(R.string.keyboard_open_settings, R.id.btnEnableKeyboard)
    keyboard(R.string.keyboard_switch, R.id.btnSwitchKeyboard)
    keyboard(R.string.settings_theme, R.id.spinnerTheme)
    keyboard(R.string.settings_interface_language, R.id.spinnerLanguage)
    keyboard(R.string.settings_saved_actions_position, R.id.spinnerSavedActions)
    keyboard(R.string.settings_return_to_previous_keyboard, R.id.switchReturnToPreviousKeyboard)

    fun text(label: Int, field: Int, parent: Int = R.string.guide_text) {
        add(SettingLink(label, parent, GuidePage.TEXT, field))
    }
    text(R.string.settings_add_space, R.id.switchAddSpace)
    text(R.string.settings_single_word_strip_punct, R.id.switchSingleWordStripPunct)
    text(R.string.vocabulary_open_settings, R.id.btnVocabulary)
    text(R.string.dictionary_section_replacements, R.id.btnVocabulary, R.string.vocabulary_open_settings)
    text(R.string.pp_open_settings, R.id.btnPostProcessing)
    text(R.string.pp_prompts_title, R.id.btnPostProcessing, R.string.pp_settings_title)
    if (mode.onDevice) text(R.string.local_pp_send, R.id.btnPostProcessing, R.string.pp_settings_title)
    if (mode.showServerTools) {
        text(R.string.pp_translate_title, R.id.btnPostProcessing, R.string.pp_settings_title)
        text(R.string.pp_context_enable, R.id.btnPostProcessing, R.string.pp_settings_title)
        text(R.string.pp_terminal_visible, R.id.btnPostProcessing, R.string.pp_settings_title)
        text(R.string.dictionary_section_recognition, R.id.btnVocabulary, R.string.vocabulary_open_settings)
        text(R.string.dictionary_section_postprocessing, R.id.btnVocabulary, R.string.vocabulary_open_settings)
    }

    add(SettingLink(R.string.transfer_title, R.string.guide_more, GuidePage.MORE, R.id.btnTransferSettings))
    add(SettingLink(R.string.settings_additional_features, R.string.guide_more, GuidePage.MORE, R.id.btnAdvancedSettings))
    fun advanced(label: Int) {
        add(SettingLink(label, R.string.settings_additional_features, GuidePage.MORE, R.id.btnAdvancedSettings))
    }
    if (!combined) advanced(R.string.qc_beta_title)
    if (supportsRecognition) {
        advanced(R.string.recognition_apps_allow)
        if (mode.showServerTools) advanced(R.string.recognition_offline_allow)
    }
    advanced(R.string.terminal_review_dictation)
    if (mode.showServerTools) {
        advanced(R.string.text_actions_beta_title)
        advanced(R.string.terminal_compact_show)
    }
    if (mode.useSavedServer) {
        add(SettingLink(R.string.test_section_title, R.string.settings_section_diagnostics, GuidePage.MORE,
            R.id.setupServerTest, R.id.btnDiagnostics))
    }
    add(SettingLink(R.string.logs_section_title, R.string.guide_more, GuidePage.MORE,
        R.id.btnSaveLogs, R.id.btnDiagnostics))
    add(SettingLink(R.string.guide_open, R.string.guide_change, GuidePage.START))
}

private val whitespace = Regex("\\s+")

// Include public model and provider names even if the UI uses another language.
// Keep the search vocabulary independent of all stored credentials and profiles.
internal fun settingKeywords(@StringRes title: Int, text: (Int) -> String): String = when (title) {
    R.string.guide_models -> "TinyASR TinyLID GigaAM Whisper Parakeet Cohere Transcribe 2.0 Nano offline " +
        text(R.string.tiny_auto) + " " + text(R.string.tiny_detect) + " " + text(R.string.cd_dictation_language) + " " +
        text(R.string.guide_device) + " " + text(R.string.search_model_terms)
    R.string.live_draft -> "TinyASR live preview draft " + text(R.string.live_draft_label) + " " +
        text(R.string.search_live_draft_terms)
    R.string.typing_glide -> "swipe glide " + text(R.string.search_glide_terms)
    R.string.settings_saved_actions_position -> text(R.string.settings_saved_actions_left) + " " +
        text(R.string.settings_saved_actions_right)
    R.string.pp_open_settings -> ProviderPresets.postProcessing.joinToString(" ") { it.name } + " " +
        text(R.string.pp_api_key) + " " + text(R.string.pp_model) + " " + text(R.string.pp_temperature)
    R.string.pp_translate_title -> text(R.string.pp_translate_lang) + " " + text(R.string.pp_translate_model)
    R.string.transfer_title -> text(R.string.transfer_dictionary) + " " + text(R.string.transfer_connections) +
        " " + text(R.string.transfer_include_keys)
    R.string.preset_label -> ProviderPresets.speechToText.joinToString(" ") { it.name }
    else -> ""
}

internal fun matchesSetting(query: String, title: String, parent: String, keywords: String = ""): Boolean =
    query.trim().split(whitespace).all {
        title.contains(it, true) || parent.contains(it, true) || keywords.contains(it, true)
    }

internal fun SetupActivity.showSettingsSearch(mode: GuideMode, open: (SettingLink) -> Unit) {
    val device = ServiceLocator.onDeviceSpeech
    val links = settingLinks(mode, BuildConfig.COMBINED_KEYBOARD, UpdateChannel.forBuild(BuildConfig.BUILD_TYPE),
        supportsLiveDraft = device?.supportsLiveDraft == true,
        supportsRecognition = packageManager.resolveService(
            Intent(RecognitionService.SERVICE_INTERFACE).setPackage(packageName), 0
        ) != null) {
        findViewById<View>(it).run { isVisible && isEnabled }
    }
    val content = layoutInflater.inflate(R.layout.settings_search, null)
    val query = content.findViewById<EditText>(R.id.searchQuery)
    query.privateImeOptions = SettingsMode.SETUP_INPUT
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        query.imeOptions = query.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        query.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }
    val results = content.findViewById<ListView>(R.id.searchResults)
    results.emptyView = content.findViewById(R.id.searchEmpty)
    val adapter = ArrayAdapter<CharSequence>(this, R.layout.settings_search_result)
    results.adapter = adapter
    val keywords = links.associateWith { settingKeywords(it.title, ::getString) }
    var matches = links
    fun filter(input: String) {
        matches = links.filter { matchesSetting(input, getString(it.title), getString(it.parent), keywords.getValue(it)) }
        adapter.setNotifyOnChange(false)
        adapter.clear()
        for (link in matches) adapter.add(buildSpannedString {
            append(getString(link.title))
            append('\n')
            scale(.84f) { append(getString(link.parent)) }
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
    results.setOnItemClickListener { _, _, index, _ ->
        val link = matches.getOrNull(index) ?: return@setOnItemClickListener
        dialog.dismiss()
        // The keyboard can switch models or leave on-device mode while search is open.
        if (device?.localEnabled != mode.localEnabled) return@setOnItemClickListener
        if (link.title != R.string.live_draft || device?.supportsLiveDraft == true) open(link)
    }
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    dialog.show()
}
