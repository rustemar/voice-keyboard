package com.tyraen.voicekeyboard.feature.recognition

import org.junit.Assert.assertEquals
import org.junit.Test

class ExternalDictationTrampolineTest {
    private val ownPackage = "com.tyraen.voicekeyboard"
    private val ownIme = "com.tyraen.voicekeyboard/.feature.ime.DictationInputMethod"
    private val swiftKey = "com.touchtype.swiftkey/com.touchtype.KeyboardService"

    private fun route(
        freshLaunch: Boolean = true,
        recognitionEnabled: Boolean = true,
        localMode: Boolean = true,
        localRouteSelected: Boolean = true,
        allowedInWindow: Boolean = true,
        micGranted: Boolean = true,
        disclosureAccepted: Boolean = true,
        requestValid: Boolean = true,
        sessionActive: Boolean = false,
        secureSettingsGranted: Boolean = true,
        ownImeEnabled: Boolean = true,
        selectedIme: String? = swiftKey,
        serviceListening: Boolean = true
    ) = ExternalDictationTrampoline.route(
        freshLaunch, recognitionEnabled, localMode, localRouteSelected, allowedInWindow,
        micGranted, disclosureAccepted, requestValid, sessionActive, secureSettingsGranted,
        ownImeEnabled, selectedIme, ownPackage, ownIme, serviceListening
    )

    @Test
    fun eligibleRequestOnAnotherKeyboardRunsInTheImeSlot() {
        assertEquals(ExternalDictationRoute.IME_SLOT, route())
    }

    @Test
    fun eligibleRequestWhenVoiceKeyboardIsAlreadyDefaultNeedsALiveService() {
        assertEquals(ExternalDictationRoute.IME_SLOT, route(selectedIme = ownIme, serviceListening = true))
        assertEquals(ExternalDictationRoute.SHEET, route(selectedIme = ownIme, serviceListening = false))
        // Another keyboard can still be switched away from even if no service instance is alive yet.
        assertEquals(ExternalDictationRoute.IME_SLOT, route(selectedIme = swiftKey, serviceListening = false))
    }

    @Test
    fun everyEligibilityGateFallsBackToTheSheet() {
        val rejected = listOf(
            route(freshLaunch = false),
            route(recognitionEnabled = false),
            route(localMode = false),
            route(localRouteSelected = false),
            route(allowedInWindow = false),
            route(micGranted = false),
            route(disclosureAccepted = false),
            route(requestValid = false),
            route(sessionActive = true),
            route(secureSettingsGranted = false),
            route(ownImeEnabled = false),
            route(selectedIme = null),
            route(selectedIme = "  ")
        )
        rejected.forEach { assertEquals(ExternalDictationRoute.SHEET, it) }
    }
}
