package com.tyraen.voicekeyboard.feature.setup

import android.content.Context

/** Only controls how much of setup is visible. Neither engine owns this preference. */
internal object SettingsMode {
    private const val ADVANCED = "advanced_settings"

    fun preferences(context: Context) = context.getSharedPreferences("guided_setup", Context.MODE_PRIVATE)

    fun advanced(context: Context) = preferences(context).getBoolean(ADVANCED, false)

    fun setAdvanced(context: Context, enabled: Boolean) {
        preferences(context).edit().putBoolean(ADVANCED, enabled).apply()
    }
}
