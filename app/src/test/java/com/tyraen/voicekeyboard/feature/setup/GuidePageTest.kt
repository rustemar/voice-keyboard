package com.tyraen.voicekeyboard.feature.setup

import org.junit.Assert.assertEquals
import org.junit.Test

class GuidePageTest {
    @Test fun onlyANewUnconfiguredInstallOpensWizardAutomatically() {
        for (seen in listOf(false, true)) for (configured in listOf(false, true)) {
            val first = if (seen || configured) GuidePage.HOME else GuidePage.START
            assertEquals(first, GuidePage.initial(null, seen, configured))
            assertEquals(first, GuidePage.initial("OBSOLETE", seen, configured))
            val quick = if (seen || configured) GuidePage.HOME else GuidePage.QUICK
            assertEquals(quick, GuidePage.initial(null, seen, configured, quickStart = true))
        }
    }

    @Test fun recreationKeepsTheCurrentStepEvenWhenAConnectionWasJustSaved() {
        for (page in GuidePage.entries) for (existing in listOf(true, false)) {
            assertEquals(page, GuidePage.initial(page.name, seen = true, existing = existing))
            assertEquals(page, GuidePage.initial(page.name, seen = false, existing = existing, quickStart = true))
        }
    }

    @Test fun bothConnectionPathsReturnToTheChooser() {
        for (page in listOf(GuidePage.SERVICE, GuidePage.SERVER)) {
            assertEquals(2, page.step)
            assertEquals(GuidePage.START, page.back())
            assertEquals(GuidePage.HOME, page.back().back())
        }
        for (page in GuidePage.entries.filter { it.step == 0 }) {
            assertEquals(GuidePage.HOME, page.back())
        }
    }

    @Test fun localModeHidesTheServerTestEvenWithSavedConnections() {
        for (configured in listOf(false, true)) {
            val mode = GuideMode(localEnabled = true, serverReady = configured)
            assertEquals(true, mode.onDevice)
            assertEquals(false, mode.useSavedServer)
            assertEquals(false, mode.showServerTools)
        }
    }

    @Test fun bothServerModesKeepTheExistingConnectionShortcutOnlyWhenReady() {
        for (enabled in listOf(null, false)) for (configured in listOf(false, true)) {
            val mode = GuideMode(localEnabled = enabled, serverReady = configured)
            assertEquals(configured, mode.useSavedServer)
            assertEquals(true, mode.showServerTools)
            assertEquals(enabled != null, mode.hasDeviceEngine)
        }
    }

    @Test fun aCombinedBuildRequiresExplicitServerModeBeforeRecordingOrSendingATest() {
        assertEquals(false, GuideMode.serverTestAllowed(expectsLocalEngine = true, localEnabled = true))
        assertEquals(false, GuideMode.serverTestAllowed(expectsLocalEngine = true, localEnabled = null))
        assertEquals(true, GuideMode.serverTestAllowed(expectsLocalEngine = true, localEnabled = false))
        assertEquals(true, GuideMode.serverTestAllowed(expectsLocalEngine = false, localEnabled = null))
    }

    @Test fun anEmptyRequiredKeyCannotAdvanceOrLookLikeAConnectionCheck() {
        for (wizard in listOf(true, false)) {
            assertEquals(ProfileSaveAction.REQUIRE_KEY, profileSaveAction(false, false, wizard))
            assertEquals(ProfileSaveAction.CHECK, profileSaveAction(true, false, wizard))
            assertEquals(ProfileSaveAction.CHECK, profileSaveAction(true, true, wizard))
        }
    }

    @Test fun clearingAnExistingKeyIsOnlyAvailableFromTheProfileEditor() {
        assertEquals(ProfileSaveAction.REQUIRE_KEY, profileSaveAction(false, true, wizard = true))
        assertEquals(ProfileSaveAction.REMOVE_KEY, profileSaveAction(false, true, wizard = false))
    }
}
