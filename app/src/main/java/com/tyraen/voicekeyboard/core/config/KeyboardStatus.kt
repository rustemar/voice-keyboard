package com.tyraen.voicekeyboard.core.config

import android.content.Context
import android.provider.Settings
import android.view.inputmethod.InputMethodManager

/** The system input service can be unavailable during a user or keyboard switch. */
internal fun Context.isKeyboardEnabled(): Boolean = try {
    getSystemService(InputMethodManager::class.java)?.enabledInputMethodList
        ?.any { it.packageName == packageName } == true
} catch (_: RuntimeException) {
    false
}

internal fun Context.isKeyboardSelected(): Boolean = try {
    Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        ?.startsWith("$packageName/") == true
} catch (_: RuntimeException) {
    false
}
