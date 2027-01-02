package com.tyraen.voicekeyboard.core.config

import android.content.Context
import android.content.SharedPreferences
import com.tyraen.voicekeyboard.BuildConfig

/** Independent opt-ins; installing an update never enables an integration or experiment. */
class AdvancedPreferences(private val context: Context) {
    private val preferences = context.getSharedPreferences("advanced_options", Context.MODE_PRIVATE)

    var recognitionEnabled: Boolean
        get() = preferences.getBoolean(RECOGNITION_ENABLED, false)
        set(value) {
            val edit = preferences.edit().putBoolean(RECOGNITION_ENABLED, value)
            if (!value) edit.remove(RECOGNITION_OFFLINE_ALLOWED)
            edit.applyAndVerify(context, preferences)
        }

    /** Only the visible dictation window may use this opt-in. Never transfer it between devices. */
    var allowProviderForOfflineRequests: Boolean
        get() = recognitionEnabled && preferences.getBoolean(RECOGNITION_OFFLINE_ALLOWED, false)
        set(value) {
            preferences.edit().putBoolean(RECOGNITION_OFFLINE_ALLOWED, value && recognitionEnabled)
                .applyAndVerify(context, preferences)
        }

    var guardSendWhileDictating: Boolean
        get() = preferences.getBoolean("guard_send", false)
        set(value) { preferences.edit().putBoolean("guard_send", value).apply() }

    var compactTerminal: Boolean
        get() = preferences.getBoolean(COMPACT_TERMINAL, false)
        set(value) { preferences.edit().putBoolean(COMPACT_TERMINAL, value).apply() }

    /** Direct insertion is a per-device choice. Settings transfer must never disable review. */
    var reviewTerminalDictation: Boolean
        get() = preferences.getBoolean(REVIEW_TERMINAL_DICTATION, true)
        set(value) { preferences.edit().putBoolean(REVIEW_TERMINAL_DICTATION, value).applyAndVerify(context, preferences) }

    var quickCorrectionEnabled: Boolean
        get() = preferences.getBoolean(QUICK_CORRECTION_ENABLED, BuildConfig.GLIDE_PREVIEW)
        set(value) { preferences.edit().putBoolean(QUICK_CORRECTION_ENABLED, value).apply() }

    // These local preview switches are separate from portable keyboard settings.
    var gestureTyping: Boolean
        get() = BuildConfig.GLIDE_PREVIEW && preferences.getBoolean("gesture_typing", true)
        set(value) { preferences.edit().putBoolean("gesture_typing", value).apply() }

    var capitalizeSentences: Boolean
        get() = BuildConfig.GLIDE_PREVIEW && preferences.getBoolean("capitalize_sentences", true)
        set(value) { preferences.edit().putBoolean("capitalize_sentences", value).apply() }

    var lettersFirst: Boolean
        get() = BuildConfig.GLIDE_PREVIEW && preferences.getBoolean("letters_first", false)
        set(value) { preferences.edit().putBoolean("letters_first", value).apply() }

    var textActionsEnabled: Boolean
        get() = preferences.getBoolean(TEXT_ACTIONS_ENABLED, false)
        set(value) { preferences.edit().putBoolean(TEXT_ACTIONS_ENABLED, value).apply() }

    private val layoutPreferences get() = context.getSharedPreferences("quick_correction", Context.MODE_PRIVATE)

    // Keep the existing export format. Pinyin and the previous keyboard stay on this device.
    internal val quickCorrectionLayout: String get() = layoutPreferences.getString("layout", null).orEmpty()

    internal var typingLayouts: TypingLayouts
        get() = with(layoutPreferences) {
            TypingLayouts(quickCorrectionLayout, getBoolean("glide_pinyin", false), getString("previous_layout", null))
        }
        set(value) {
            val edit = layoutPreferences.edit()
                .putString("layout", value.portable.ifEmpty { null })
                .putString("previous_layout", value.previous)
            if (value.pinyin) edit.putBoolean("glide_pinyin", true) else edit.remove("glide_pinyin")
            edit.apply()
        }

    internal fun importKeyboard(keyboard: TransferKeyboard) {
        // Clear the previous pair even when the import lets the interface language pick the layout.
        typingLayouts = TypingLayouts(keyboard.quickCorrectionLayout)
        preferences.edit()
            .putBoolean(COMPACT_TERMINAL, keyboard.compactTerminal)
            .putBoolean(QUICK_CORRECTION_ENABLED, keyboard.quickCorrectionEnabled)
            .putBoolean(TEXT_ACTIONS_ENABLED, keyboard.textActionsEnabled)
            .apply()
    }

    fun register(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        preferences.registerOnSharedPreferenceChangeListener(listener)

    fun unregister(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        preferences.unregisterOnSharedPreferenceChangeListener(listener)

    companion object {
        const val RECOGNITION_ENABLED = "recognition_enabled"
        private const val RECOGNITION_OFFLINE_ALLOWED = "recognition_offline_allowed"
        const val COMPACT_TERMINAL = "compact_terminal"
        private const val REVIEW_TERMINAL_DICTATION = "review_terminal_dictation"
        const val QUICK_CORRECTION_ENABLED = "quick_correction_enabled"
        const val TEXT_ACTIONS_ENABLED = "text_actions_enabled"
    }
}
