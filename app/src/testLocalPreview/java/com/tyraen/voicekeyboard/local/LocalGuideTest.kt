package com.tyraen.voicekeyboard.local

import org.junit.Assert.*
import org.junit.Test

class LocalGuideTest {
    private val tiny = LanguagePlan.choices("ru").first { it.engine == Engine.TINY }

    @Test fun chooserIsAlwaysStepTwoAndBackFromAccessKeepsTheDraft() {
        val pick = LocalGuide.initial("ru", tiny)
        assertSame(tiny, pick.candidate)
        assertEquals(2, pick.step)
        assertNull(pick.previous())
        val access = pick.copy(access = true)
        assertEquals(3, access.step)
        assertEquals(pick, access.previous())
    }

    @Test fun whisperIsNeverTheDefaultButAnExplicitChoiceSurvivesReopening() {
        val whisper = LocalModels.all.filter { it.engine == Engine.WHISPER }
        for (code in LanguagePlan.codes) {
            val initial = LocalGuide.initial(code, null)
            assertNotEquals(Engine.WHISPER, initial.candidate.engine)
            for (model in whisper) {
                assertSame(model, LocalGuide.initial(code, model).candidate)
                val restored = LocalGuide.initial(code, initial.candidate, model.id, access = true)
                assertEquals(3, restored.step)
                assertSame(model, restored.candidate)
            }
        }
    }

    @Test fun onlyACompatibleCandidateCanRestoreTheLastStep() {
        for (code in LanguagePlan.codes) {
            val choices = LanguagePlan.choices(code)
            val chosen = choices.last { it.engine != Engine.WHISPER }
            val restored = LocalGuide.initial(code, choices.first(), chosen.id, true)
            assertEquals(3, restored.step)
            assertSame(chosen, restored.candidate)
            for (id in listOf("unknown", null)) {
                val reset = LocalGuide.initial(code, null, id, true)
                assertEquals(2, reset.step)
                assertSame(choices.first(), reset.candidate)
            }
        }
        val switched = LocalGuide.initial("fr", tiny, tiny.id, true)
        assertEquals(Engine.PARAKEET, switched.candidate.engine)
        assertEquals(2, switched.step)
    }

    @Test fun finishingNeedsDisclosureEvenWhenAndroidAlreadyGrantedTheMicrophone() {
        val pick = LocalGuide.initial("ru", tiny)
        val flags = listOf(false, true)
        for (last in flags) for (installed in flags) for (mic in flags) for (enabled in flags) {
            val state = pick.copy(access = last)
            assertFalse(state.canFinish(installed, mic, enabled, disclosed = false))
            assertEquals(last && installed && mic && enabled,
                state.canFinish(installed, mic, enabled, disclosed = true))
        }
    }
}
