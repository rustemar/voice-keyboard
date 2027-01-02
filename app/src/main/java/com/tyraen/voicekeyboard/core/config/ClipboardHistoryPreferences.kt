package com.tyraen.voicekeyboard.core.config

import android.content.Context
import android.content.SharedPreferences

/** Settings and the IME share the same opt-in and resume cutoff. */
internal class ClipboardHistoryPreferences(context: Context) {
    private val preferences = context.getSharedPreferences("clipboard_history", Context.MODE_PRIVATE)

    val configured get() = preferences.contains(ENABLED)

    var enabled: Boolean
        get() = preferences.getBoolean(ENABLED, false)
        set(value) {
            if (value == enabled) return
            val edit = preferences.edit().putBoolean(ENABLED, value)
            if (value && configured) edit.excludeCurrent()
            edit.apply()
        }

    fun observeEnabled(onChange: () -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == ENABLED || key == null) onChange()
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        return { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun excludeCurrent() {
        preferences.edit().excludeCurrent().apply()
    }

    private fun SharedPreferences.Editor.excludeCurrent(): SharedPreferences.Editor =
        putLong(EXCLUDE_THROUGH, System.currentTimeMillis()).putBoolean(SKIP_UNTIMED_CLIP, true)

    fun acceptsClip(timestamp: Long?, changed: Boolean): Boolean {
        if (!enabled || (timestamp != null && timestamp <= preferences.getLong(EXCLUDE_THROUGH, 0L))) {
            return false
        }
        // Android 7 supplies no copy timestamp. Wait for a change before importing its next clip.
        if (preferences.getBoolean(SKIP_UNTIMED_CLIP, false)) {
            if (timestamp == null && !changed) return false
            preferences.edit().remove(SKIP_UNTIMED_CLIP).apply()
        }
        return true
    }

    private companion object {
        const val ENABLED = "enabled"
        const val EXCLUDE_THROUGH = "excludeThrough"
        const val SKIP_UNTIMED_CLIP = "skipUntimedClip"
    }
}
