package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.local.QuickStart.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickStartTest {
    private val flow = QuickStart(4L)

    @Test fun onlyTheNextRequiredActionIsShown() {
        for (flags in 0..63) {
            fun flag(n: Int) = flags and (1 shl n) != 0
            val step = flow.next(4L, flag(0), flag(1), flag(2), flag(3), flag(4), flag(5))
            val expected = when {
                !flag(0) || !flag(1) -> Step.OFFER
                !flag(2) || !flag(3) -> Step.MIC
                !flag(4) -> Step.ENABLE
                !flag(5) -> Step.SELECT
                else -> Step.READY
            }
            assertEquals("flags=$flags", expected, step)
        }
    }

    @Test fun newLanguageOrServerChoiceWinsEvenAfterSuccessfulDownloadAndConsent() {
        for (revision in listOf(5L, -1L)) {
            assertEquals(Step.CHANGED, flow.next(revision, true, true, true, true, true, true))
        }
        assertEquals(Step.CHANGED, QuickStart(-1L).next(-1L, true, true, true, true, true, true))
    }

    @Test fun openingRecreatingOrCancellingDoesNotTriggerRepeatedPrompts() {
        assertFalse(flow.takePrompt(Step.MIC))
        assertFalse(flow.takePrompt(Step.SELECT))
        flow.start()
        assertFalse(flow.takePrompt(Step.OFFER))
        assertFalse(flow.takePrompt(Step.MIC))
        assertFalse(flow.takePrompt(Step.ENABLE))
        assertTrue(flow.takePrompt(Step.SELECT))
        assertFalse(flow.takePrompt(Step.SELECT))
        assertTrue(flow.takePrompt(Step.READY))
        assertFalse(flow.takePrompt(Step.READY))
        flow.start()
        assertTrue(flow.takePrompt(Step.SELECT))
    }
}
