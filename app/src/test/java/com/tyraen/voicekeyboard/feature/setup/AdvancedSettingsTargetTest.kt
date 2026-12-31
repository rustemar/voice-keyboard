package com.tyraen.voicekeyboard.feature.setup

import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.feature.update.UpdateChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AdvancedSettingsTargetTest {
    @Test fun offlinePermissionSearchLeadsToItsPrerequisiteUntilAvailable() {
        assertEquals(R.id.switchRecognitionApps, advancedSettingTarget(R.string.recognition_offline_allow, false))
        assertEquals(R.id.switchRecognitionOffline, advancedSettingTarget(R.string.recognition_offline_allow, true))
        assertEquals(R.id.switchRecognitionApps, advancedSettingTarget(R.string.recognition_apps_allow, true))
        assertEquals(0, advancedSettingTarget(R.string.settings_additional_features, false))
    }

    @Test fun advancedSearchOnlyTargetsVisibleControlsInEachBuildAndMode() {
        for (combined in listOf(true, false)) for (supportsRecognition in listOf(true, false)) {
            for (local in if (combined) listOf(null, false, true) else listOf(null)) {
                val links = settingLinks(GuideMode(local, serverReady = true), combined, UpdateChannel.STABLE,
                    supportsRecognition = supportsRecognition) { true }
                val panel = links.single { it.title == R.string.qc_beta_title }
                assertEquals(if (combined) GuidePage.KEYBOARD else GuidePage.MORE, panel.page)

                val destinations = links.filter {
                    it.target == R.id.btnAdvancedSettings && it.title != R.string.settings_additional_features
                }.map { advancedSettingTarget(it.title, offlineVisible = true) }
                assertTrue(destinations.none { it == 0 })
                val expected = buildSet {
                    add(R.id.switchReviewTerminalDictation)
                    if (!combined) add(R.id.switchQuickCorrection)
                    if (supportsRecognition) add(R.id.switchRecognitionApps)
                    if (local != true) {
                        add(R.id.switchCompactTerminal)
                        add(R.id.switchTextActions)
                        if (supportsRecognition) add(R.id.switchRecognitionOffline)
                    }
                }
                assertEquals(expected, destinations.toSet())
                assertEquals(expected.size, destinations.size)
            }
        }
    }
}
