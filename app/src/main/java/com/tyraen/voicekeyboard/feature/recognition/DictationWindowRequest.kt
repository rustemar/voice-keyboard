package com.tyraen.voicekeyboard.feature.recognition

import android.os.Bundle
import android.speech.RecognizerIntent
import java.util.Locale

// Bundle.getBoolean silently falls back to false for a wrong type. Only omission
// or an explicit false should let either entry point proceed without an offline check.
@Suppress("DEPRECATION")
internal fun Bundle?.requestsOfflineRecognition(): Boolean {
    val key = RecognizerIntent.EXTRA_PREFER_OFFLINE
    return parseOfflineFlag(this?.containsKey(key) == true, this?.get(key))
}

internal fun parseOfflineFlag(present: Boolean, value: Any?): Boolean =
    if (present) requireNotNull(value as? Boolean) { "Invalid offline preference" } else false

/** Only the visible window can turn an offline request into a new provider request. */
internal class DictationWindowRequest(language: Any?, private val preferOffline: Boolean) {
    val languageTag: String? = when (language) {
        null -> null
        is String -> language
        is Locale -> language.toLanguageTag()
        else -> throw IllegalArgumentException("Invalid language")
    }

    init {
        // Check a supplied tag before asking for microphone access or provider consent.
        // Leave an omitted or blank tag for the service to resolve against the device locale.
        require(RecognitionLanguage.resolve(languageTag, "") != null) { "Invalid language" }
    }

    fun needsConsent(alwaysAllow: Boolean, allowOnce: Boolean): Boolean =
        preferOffline && !alwaysAllow && !allowOnce
}
