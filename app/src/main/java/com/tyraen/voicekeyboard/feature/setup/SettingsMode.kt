package com.tyraen.voicekeyboard.feature.setup

import android.content.Context

/** Setup navigation and presentation are independent of the selected speech engine. */
internal object SettingsMode {
    const val EXTRA_SECTION = "settings_section"
    const val QUICK_EDITOR = "com.tyraen.voicekeyboard.quickStart"
    const val LANGUAGE_SEARCH = "com.tyraen.voicekeyboard.languageSearch"
    const val SETUP_INPUT = "com.tyraen.voicekeyboard.setupInput"
    private const val SEEN = "seen"
    private const val ADVANCED = "advanced_settings"

    private fun preferences(context: Context) = context.getSharedPreferences("guided_setup", Context.MODE_PRIVATE)

    fun seen(context: Context) = preferences(context).getBoolean(SEEN, false)

    fun markSeen(context: Context) = preferences(context).edit().putBoolean(SEEN, true).apply()

    fun advanced(context: Context) = preferences(context).getBoolean(ADVANCED, false)

    fun setAdvanced(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean(ADVANCED, enabled).apply()
    }
}
