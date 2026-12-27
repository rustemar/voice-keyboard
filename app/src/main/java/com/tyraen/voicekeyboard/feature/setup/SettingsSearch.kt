package com.tyraen.voicekeyboard.feature.setup

import android.os.Build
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
import com.tyraen.voicekeyboard.R

/** The index contains resource IDs only. Never index the form, profile names or saved values. */
internal data class SettingLink(
    @StringRes val title: Int,
    @StringRes val parent: Int,
    val page: GuidePage,
    @IdRes val target: Int = 0,
    @IdRes val expand: Int = 0
)

internal fun settingLinks(mode: GuideMode, available: (Int) -> Boolean): List<SettingLink> = buildList {
    if (mode.hasDeviceEngine) add(SettingLink(R.string.guide_models, R.string.settings_language, GuidePage.HOME))
    if (mode.hasDeviceEngine) add(SettingLink(R.string.update_check, R.string.settings_title, GuidePage.HOME, R.id.btnCheckUpdate))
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
    if (mode.hasDeviceEngine) {
        keyboard(R.string.typing_glide)
        keyboard(R.string.typing_capitalize)
        keyboard(R.string.typing_letters)
    }
    keyboard(R.string.keyboard_open_settings, R.id.btnEnableKeyboard)
    keyboard(R.string.keyboard_switch, R.id.btnSwitchKeyboard)
    keyboard(R.string.settings_theme, R.id.spinnerTheme)
    keyboard(R.string.settings_interface_language, R.id.spinnerLanguage)
    keyboard(R.string.settings_saved_actions_left, R.id.switchSavedActionsLeft)
    keyboard(R.string.settings_return_to_previous_keyboard, R.id.switchReturnToPreviousKeyboard)

    fun text(label: Int, field: Int, parent: Int = R.string.guide_text) {
        add(SettingLink(label, parent, GuidePage.TEXT, field))
    }
    text(R.string.settings_add_space, R.id.switchAddSpace)
    text(R.string.settings_single_word_strip_punct, R.id.switchSingleWordStripPunct)
    text(R.string.vocabulary_open_settings, R.id.btnVocabulary)
    text(R.string.dictionary_section_replacements, R.id.btnVocabulary, R.string.vocabulary_open_settings)
    if (mode.showServerTools) {
        text(R.string.pp_open_settings, R.id.btnPostProcessing)
        text(R.string.dictionary_section_recognition, R.id.btnVocabulary, R.string.vocabulary_open_settings)
        text(R.string.dictionary_section_postprocessing, R.id.btnVocabulary, R.string.vocabulary_open_settings)
    }

    add(SettingLink(R.string.transfer_title, R.string.guide_more, GuidePage.MORE, R.id.btnTransferSettings))
    add(SettingLink(R.string.settings_advanced, R.string.guide_more, GuidePage.MORE, R.id.btnAdvancedSettings))
    fun advanced(label: Int) {
        add(SettingLink(label, R.string.settings_advanced, GuidePage.MORE, R.id.btnAdvancedSettings))
    }
    advanced(R.string.qc_beta_title)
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

internal fun matchesSetting(query: String, title: String, parent: String): Boolean =
    query.trim().split(whitespace).all { title.contains(it, true) || parent.contains(it, true) }

internal fun SetupActivity.showSettingsSearch(mode: GuideMode, open: (SettingLink) -> Unit) {
    val links = settingLinks(mode) { findViewById<View>(it).run { isVisible && isEnabled } }
    val content = layoutInflater.inflate(R.layout.settings_search, null)
    val query = content.findViewById<EditText>(R.id.searchQuery)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        query.imeOptions = query.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        query.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }
    val results = content.findViewById<ListView>(R.id.searchResults)
    results.emptyView = content.findViewById(R.id.searchEmpty)
    val adapter = ArrayAdapter<CharSequence>(this, R.layout.settings_search_result)
    results.adapter = adapter
    var matches = links
    fun filter(input: String) {
        matches = links.filter { matchesSetting(input, getString(it.title), getString(it.parent)) }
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
        open(link)
    }
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    dialog.show()
}
