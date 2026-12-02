package com.tyraen.voicekeyboard.feature.appswitch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppKeyboardSwitchingTest {
    private var current = "regular"
    private var session: AppKeyboardSession? = null
    private var platformAvailable = true
    private var previousInstalled = true
    private var canSave = true
    private val requests = mutableListOf<String>()

    private fun controller() = AppKeyboardSwitching(
        voiceIme = "voice",
        readSession = { session },
        saveSession = {
            if (canSave) session = it
            canSave
        },
        switchIme = { ime ->
            requests.add(ime)
            if (ime == "voice") assertEquals(current, session?.previousIme)
            val ok = platformAvailable && (ime == "voice" || previousInstalled)
            if (ok) current = ime
            ok
        },
        isImeEnabled = { previousInstalled }
    )

    @Test fun adjacentSelectedAppsAndProcessRestartKeepTheOriginalKeyboard() {
        val first = controller()
        first.enter("terminal", current)
        first.enter("terminal", current)
        val restarted = controller()
        restarted.enter("messenger", current)
        restarted.leave(current)
        restarted.leave(current)
        assertEquals(listOf("voice", "regular"), requests)
        assertNull(session)
    }

    @Test fun aUserSelectingVoiceBeforeEntryKeepsItAfterExit() {
        current = "voice"
        val switching = controller()
        switching.enter("terminal", current)
        switching.leave(current)
        assertEquals(emptyList<String>(), requests)
        assertNull(session)
    }

    @Test fun switchingAwayManuallyIsRespectedUntilANewVisit() {
        val switching = controller()
        switching.enter("terminal", current)
        current = "alternative"
        switching.imeChanged(current)
        controller().enter("terminal", current)
        assertEquals("alternative", current)
        switching.leave(current)
        switching.enter("terminal", current)
        switching.leave(current)
        assertEquals(listOf("voice", "voice", "alternative"), requests)
    }

    @Test fun switchingBackToVoiceManuallyReleasesOurRestoration() {
        val switching = controller()
        switching.enter("terminal", current)
        current = "alternative"
        switching.imeChanged(current)
        current = "voice"
        switching.imeChanged(current)
        switching.leave(current)
        assertEquals(listOf("voice"), requests)
        assertNull(session)
    }

    @Test fun exitAfterProcessDeathNeverReplacesAnotherActiveKeyboard() {
        controller().enter("terminal", current)
        current = "alternative"
        controller().leave(current)
        assertEquals(listOf("voice"), requests)
        assertNull(session)
    }

    @Test fun platformRefusalOnEntryDoesNotTakeOwnership() {
        platformAvailable = false
        controller().enter("terminal", current)
        assertNull(session)
        assertEquals("regular", current)
    }

    @Test fun unknownCurrentKeyboardOrFailedPersistenceCannotTakeOverTheKeyboard() {
        val switching = controller()
        switching.enter("terminal", null)
        canSave = false
        switching.enter("terminal", current)
        assertEquals(emptyList<String>(), requests)
        assertNull(session)
    }

    @Test fun restorationCanRetryAfterReconnectButDropsAnUninstalledKeyboard() {
        val switching = controller()
        switching.enter("terminal", current)
        platformAvailable = false
        switching.leave(current)
        assertEquals("regular", session?.previousIme)
        platformAvailable = true
        controller().leave(current)
        assertEquals("regular", current)
        switching.enter("terminal", current)
        previousInstalled = false
        switching.leave(current)
        assertNull(session)
    }
}
