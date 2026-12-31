package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Language
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Segment
import org.junit.Assert.*
import org.junit.Test

class TinyPhrasesTest {
    private val en = Language("tinyasr", "en")
    private val ar = Language("tinyasr-ar", "ar")
    private val pair = listOf(en, ar)
    private val english = floatArrayOf(.8f, .01f)
    private val arabic = floatArrayOf(.01f, .8f)
    private val uncertain = floatArrayOf(.4f, .35f)

    private fun pauses(vararg counts: Int) = TinyPhrases.Pauses().apply {
        counts.forEachIndexed { index, count -> repeat(count) { accept(if (index % 2 == 0) .9f else .05f) } }
    }

    @Test fun onlyTheInstalledChoiceOfEnglishAndArabicIsEligible() {
        assertTrue(TinyPhrases.supports(pair))
        assertTrue(TinyPhrases.supports(listOf(ar, Language("tinyasr-en-es-it-pt", "en"))))
        assertFalse(TinyPhrases.supports(listOf(ar)))
        assertFalse(TinyPhrases.supports(pair + Language("tinyasr", "ru")))
        assertFalse(TinyPhrases.supports(listOf(en, Language("tinyasr", "ru"))))
        assertFalse(TinyPhrases.supports(listOf(en, Language("tinyasr", "ar"))))
    }

    @Test fun aPauseWithAConfidentChangeKeepsAllSamplesIncludingTheTrailingBlock() {
        val n = 96 * 512 + 381
        val spans = pauses(40, 16, 40)
        val seen = mutableListOf<Pair<Int, Int>>()
        val result = spans.plan(n, pair) { start, count ->
            seen.add(start to count)
            if (start == 0) english else arabic
        }
        assertEquals(listOf(0 to 45 * 512, 51 * 512 to n - 51 * 512), seen)
        assertEquals(listOf(Segment(48 * 512, en), Segment(n, ar)), result)
        assertEquals(listOf(Segment(48 * 512, ar), Segment(n, en)),
            spans.plan(n, pair.reversed()) { start, _ -> if (start == 0) english else arabic })
    }

    @Test fun adjacentPhrasesMergeAndAnUncertainPhraseCannotSwitchPacks() {
        val predictions = listOf(arabic, uncertain, arabic, english, arabic).iterator()
        val n = 240 * 512
        val result = pauses(40,10,40,10,40,10,40,10,40).plan(n, pair) { _, _ -> predictions.next() }
        assertEquals(listOf(Segment(145 * 512, ar), Segment(195 * 512, en), Segment(n, ar)), result)
    }

    @Test fun uncertainFirstClauseOfTheNextLanguageStaysWithTheRestOfItsSentence() {
        val predict = listOf(english, floatArrayOf(.012f, .205f), arabic).iterator()
        val result = pauses(70, 16, 36, 6, 125).plan(253 * 512, pair) { _, _ -> predict.next() }
        assertEquals(listOf(Segment(78 * 512, en), Segment(253 * 512, ar)), result)
        val quiet = pauses(70, 108, 48).plan(226 * 512, pair) { start, _ -> if (start == 0) english else arabic }
        assertEquals(78 * 512, quiet.first().endSample)
    }

    @Test fun aNameAfterABreathDoesNotSwitchTheRestOfTheDictation() {
        val spans = pauses(54, 6, 27)
        val result = spans.plan(87 * 512, pair) { start, _ -> if (start == 0) arabic else english }
        assertTrue(result.isEmpty())
        assertTrue(pauses(54, 10, 27).plan(91 * 512, pair) { start, _ ->
            if (start == 0) arabic else english
        }.isNotEmpty())
    }

    @Test fun keepTheNormalDecoderForSilenceContinuousSpeechTiesAndDetectorFailures() {
        for (one in listOf(pauses(0, 100), pauses(40, 3, 70), pauses(10, 30, 50))) {
            assertTrue(one.plan(113 * 512, pair) { _, _ -> error("No second phrase") }.isEmpty())
        }
        val two = pauses(40, 8, 40)
        for (other in listOf(english, uncertain, floatArrayOf(), floatArrayOf(.001f, .09f), null)) {
            assertTrue(two.plan(88 * 512, pair) { start, _ -> if (start == 0) english else other }.isEmpty())
        }
    }

    @Test fun limitDetectionWindowsAndAbandonAnExcessiveNumberOfChangesAsAUnit() {
        val long = pauses(640, 12, 360)
        val result = long.plan(1012 * 512, pair) { start, count ->
            assertTrue(count in 1..192000)
            if (start == 0) english else arabic
        }
        assertEquals(646 * 512, result.first().endSample)
        val many = pauses(*IntArray(OnDeviceSpeech.MAX_SEGMENTS * 2 + 1) { if (it % 2 == 0) 40 else 10 })
        var index = 0
        assertTrue(many.plan(512 * 3240, pair) { _, _ -> if (index++ % 2 == 0) english else arabic }.isEmpty())
    }
}
