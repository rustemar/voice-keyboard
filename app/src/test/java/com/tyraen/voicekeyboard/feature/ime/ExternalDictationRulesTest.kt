package com.tyraen.voicekeyboard.feature.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalDictationRulesTest {
    private val ownPackage = "com.tyraen.voicekeyboard"
    private val ownIme = "com.tyraen.voicekeyboard/.feature.ime.DictationInputMethod"
    private val swiftKey = "com.touchtype.swiftkey/com.touchtype.KeyboardService"

    @Test
    fun armRejectsAnAlreadyActiveSessionAndInvalidHeight() {
        val first = ExternalDictationRules.arm(null, 1, swiftKey, 1278)
        assertNotNull(first)
        assertEquals(ExternalDictationStage.ARMED, first!!.stage)
        assertEquals(1278, first.heightPx)
        assertNull(ExternalDictationRules.arm(first, 2, swiftKey, 1278))
        assertNull(ExternalDictationRules.arm(null, 3, swiftKey, 0))
        assertNull(ExternalDictationRules.arm(null, 4, swiftKey, -10))
    }

    @Test
    fun alreadyVoiceKeyboardNeedsNoSwitchAndNoRestore() {
        assertTrue(ExternalDictationRules.isOwnIme(ownIme, ownPackage, ownIme))
        assertNull(ExternalDictationRules.previousImeToRestore(ownIme, ownPackage, ownIme))
        val state = ExternalDictationRules.arm(null, 1, null, 1278)!!
        assertFalse(ExternalDictationRules.needsRestore(state))
        assertEquals(swiftKey, ExternalDictationRules.previousImeToRestore(swiftKey, ownPackage, ownIme))
        assertTrue(ExternalDictationRules.needsRestore(
            ExternalDictationRules.arm(null, 2, swiftKey, 1278)))
    }

    @Test
    fun lifecycleMovesFromArmedToRecordingToTranscribingToRestoring() {
        val armed = ExternalDictationRules.arm(null, 1, swiftKey, 1278)!!
        val active = ExternalDictationRules.activate(armed)!!
        assertEquals(ExternalDictationStage.ACTIVE, active.stage)
        assertFalse(active.started)

        val recording = ExternalDictationRules.startCapture(active)!!
        assertEquals(ExternalDictationStage.RECORDING, recording.stage)
        assertTrue(recording.started)
        // A rebuilt view must not start a second capture for the same session.
        assertNull(ExternalDictationRules.startCapture(recording))

        val withWork = ExternalDictationRules.registerWork(recording, "work-1")!!
        assertEquals("work-1", withWork.workId)
        assertNull(ExternalDictationRules.registerWork(withWork, "work-2"))

        val transcribing = ExternalDictationRules.stopCapture(withWork)!!
        assertEquals(ExternalDictationStage.TRANSCRIBING, transcribing.stage)
        assertTrue(transcribing.started)
        assertNull(ExternalDictationRules.stopCapture(transcribing))

        val restoring = ExternalDictationRules.beginRestore(transcribing)!!
        assertEquals(ExternalDictationStage.RESTORING, restoring.stage)
        assertNull(ExternalDictationRules.beginRestore(restoring))
        assertNull(ExternalDictationRules.activate(restoring))
        assertNull(ExternalDictationRules.startCapture(restoring))

        val ended = ExternalDictationRules.end(restoring)!!
        assertEquals(ExternalDictationStage.ENDED, ended.stage)
        assertNotNull(ExternalDictationRules.arm(ended, 2, swiftKey, 1278))
    }

    @Test
    fun startCaptureRequiresAnActivatedUnstartedSession() {
        val armed = ExternalDictationRules.arm(null, 1, swiftKey, 1278)!!
        assertNull(ExternalDictationRules.startCapture(armed))
        assertNull(ExternalDictationRules.activate(null))
        val active = ExternalDictationRules.activate(armed)!!
        assertEquals(active, ExternalDictationRules.activate(active))
    }

    @Test
    fun startupTimeoutOnlyAppliesBeforeTheMicrophoneStarts() {
        assertFalse(ExternalDictationRules.startupExpired(
            ExternalDictationStage.ARMED, false, ExternalDictationRules.ARM_TIMEOUT_MS - 1))
        assertTrue(ExternalDictationRules.startupExpired(
            ExternalDictationStage.ARMED, false, ExternalDictationRules.ARM_TIMEOUT_MS))
        assertFalse(ExternalDictationRules.startupExpired(
            ExternalDictationStage.ACTIVE, false, ExternalDictationRules.START_TIMEOUT_MS - 1))
        assertTrue(ExternalDictationRules.startupExpired(
            ExternalDictationStage.ACTIVE, false, ExternalDictationRules.START_TIMEOUT_MS))
        assertFalse(ExternalDictationRules.startupExpired(
            ExternalDictationStage.RECORDING, true, 60_000))
        assertFalse(ExternalDictationRules.startupExpired(
            ExternalDictationStage.TRANSCRIBING, true, 60_000))
        assertFalse(ExternalDictationRules.startupExpired(
            ExternalDictationStage.RESTORING, true, 60_000))
    }

    @Test
    fun verifyRestoreFallsBackOnlyWhenOurPackageIsStillSelected() {
        assertTrue(ExternalDictationRules.shouldVerifyRestore(ownIme, ownPackage))
        assertFalse(ExternalDictationRules.shouldVerifyRestore(swiftKey, ownPackage))
        assertFalse(ExternalDictationRules.shouldVerifyRestore(null, ownPackage))
    }
}
