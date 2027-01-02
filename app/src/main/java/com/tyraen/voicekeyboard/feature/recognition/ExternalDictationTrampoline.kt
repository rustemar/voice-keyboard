package com.tyraen.voicekeyboard.feature.recognition

import com.tyraen.voicekeyboard.feature.ime.ExternalDictationRules

/** Where an incoming RECOGNIZE_SPEECH window request is handled. */
internal enum class ExternalDictationRoute { SHEET, IME_SLOT }

/**
 * Pure routing rules for the transparent trampoline. Only a fresh, fully eligible request runs in
 * the keyboard's own IME slot; every other case keeps the existing focusable sheet.
 */
internal object ExternalDictationTrampoline {
    fun route(
        freshLaunch: Boolean,
        recognitionEnabled: Boolean,
        localMode: Boolean,
        localRouteSelected: Boolean,
        allowedInWindow: Boolean,
        micGranted: Boolean,
        disclosureAccepted: Boolean,
        requestValid: Boolean,
        sessionActive: Boolean,
        secureSettingsGranted: Boolean,
        ownImeEnabled: Boolean,
        selectedIme: String?,
        ownPackage: String,
        ownImeId: String,
        serviceListening: Boolean
    ): ExternalDictationRoute {
        if (!freshLaunch || !recognitionEnabled || !localMode || !localRouteSelected ||
            !allowedInWindow || !micGranted || !disclosureAccepted || !requestValid ||
            sessionActive || !secureSettingsGranted || !ownImeEnabled
        ) return ExternalDictationRoute.SHEET
        if (selectedIme.isNullOrBlank()) return ExternalDictationRoute.SHEET
        val own = ExternalDictationRules.isOwnIme(selectedIme, ownPackage, ownImeId)
        // When Voice Keyboard is already the default, the service must be alive to receive the
        // armed session; otherwise the sheet can still run the request normally.
        if (own && !serviceListening) return ExternalDictationRoute.SHEET
        return ExternalDictationRoute.IME_SLOT
    }
}
