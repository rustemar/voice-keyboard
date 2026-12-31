package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Language
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Shortcut
import org.junit.Assert.*
import org.junit.Test

class TinyLanguagesTest {
    private val en = Language("tinyasr-en-es-it-pt", "en")
    private val es = en.copy(language = "es")
    private val ar = Language("tinyasr-ar", "ar")
    private val choices = listOf(en, es, ar)

    @Test fun installedChoicesKeepTheirExactPackAndFallback() {
        val saved = TinyLanguages.encode(choices)
        assertEquals(choices, TinyLanguages.installed(saved) { true })
        assertEquals(listOf(en, es), TinyLanguages.installed(saved) { it.id != ar.model })
        assertTrue(TinyLanguages.installed(saved) { it.id != en.model }.isEmpty())
        assertTrue(TinyLanguages.installed(null) { true }.isEmpty())
        assertTrue(TinyLanguages.installed("bad,$saved") { true }.isEmpty())
        assertFalse(TinyLanguages.valid(listOf(en, ar.copy(language = "es"))))
        assertFalse(TinyLanguages.valid(listOf(en, Language("tinyasr", "en"))))
        assertFalse(TinyLanguages.valid(listOf(en, Language("small", "auto"))))
    }

    @Test fun singleLanguagePacksCanJoinAnInstalledSharedPack() {
        val western = checkNotNull(TinyLanguages.model(en))
        val arabic = checkNotNull(TinyLanguages.model(ar))
        assertTrue(TinyLanguages.alternatives(listOf(arabic), ar).isEmpty())
        val installed = listOf(western, arabic, LocalModels.all.single { it.id == "base" })
        val extras = TinyLanguages.alternatives(installed, en)
        assertEquals(listOf("es", "it", "pt", "ar"), extras.map { it.language })
        assertTrue(TinyLanguages.alternatives(installed, ar).contains(en))
        assertTrue(TinyLanguages.valid(listOf(en) + extras))
    }

    @Test fun onlyRepeatedLanguagesNeedTheListOfLanguagesInTheirPack() {
        val original = Language("tinyasr", "en")
        val both = choices + original
        assertNull(TinyLanguages.packHint(en, choices))
        assertNull(TinyLanguages.packHint(es, both))
        assertEquals("EN / RU / UK", TinyLanguages.packHint(original, both))
        assertEquals("ES / IT / PT / EN", TinyLanguages.packHint(en, both))
    }

    @Test fun uncertainOrUnlistedSpeechUsesTheFirstAvailableChoiceWithoutChangingWeights() {
        assertEquals(en, TinyLanguages.resolve(choices, null) { true })
        assertEquals(en, TinyLanguages.resolve(choices, "it") { true })
        assertEquals(ar, TinyLanguages.resolve(choices, null) { it.id != en.model })
        assertEquals(es, TinyLanguages.resolve(choices, "es") { true })
        assertEquals(ar, TinyLanguages.resolve(choices, "ar") { it.id != ar.model })
        assertEquals(en, TinyLanguages.resolve(choices, null) { false })
    }

    @Test fun aSpokenLanguageKeepsTheChosenWritingSystem() {
        val codes = LanguagePlan.codes.groupBy(TinyLanguages::detectorCode)
        assertEquals(setOf("no", "sr", "uz", "zh"), codes.filterValues { it.size > 1 }.keys)
        assertEquals(listOf("ku"), codes["ku-Kurmanji"])
        assertEquals(listOf("ckb"), codes["ku-Sorani"])
        for ((key, variants) in codes.filterValues { it.size > 1 }) {
            val pack = TinyCatalog.all.single { TinyCatalog.languages(it).containsAll(variants) }
            val routes = variants.map { Language(pack.id, it) }
            assertFalse(TinyLanguages.valid(routes))
            for (route in routes) {
                assertEquals(route, TinyLanguages.resolve(listOf(en, route), key) { true })
                assertTrue(TinyLanguages.alternatives(listOf(pack), route).none { it in routes })
            }
        }
    }

    @Test fun modelSettingsOfferEveryManualScriptBeforeAnyShortcutsAreSaved() {
        for (pack in TinyCatalog.all) {
            val manual = TinyCatalog.languages(pack)
            for (code in manual) {
                val alternatives = TinyLanguages.alternatives(listOf(pack), Language(pack.id, code))
                val options = TinyLanguages.pickerCodes(pack, alternatives, emptyList())
                assertEquals(manual, options.filterNot { it == OnDeviceSpeech.TINY_AUTO })
                assertEquals(manual.map(TinyLanguages::detectorCode).distinct().size > 1,
                    OnDeviceSpeech.TINY_AUTO in options)
            }
        }
    }

    @Test fun growingRecordingScoresEachSilentWindowOnlyOnce() {
        val windows = TinyLanguages.Windows()
        val observed = mutableSetOf<Pair<Int, Int>>()
        val rate = 16000
        for (seconds in listOf(4) + (12..592 step 10)) {
            val selected = windows.identify(seconds * rate) { offset, count ->
                assertTrue(observed.add(offset to count))
                if (offset >= 580 * rate) floatArrayOf(.1f, .8f) else FloatArray(0)
            }
            assertEquals(if (seconds == 592) 1 else null, selected)
        }
        assertEquals(60, observed.size)
        // A new microphone session must never reuse the previous language or silence.
        assertEquals(0, TinyLanguages.Windows().identify(4 * rate) { _, _ -> floatArrayOf(.7f, .1f) })
    }

    @Test fun silenceCanDelayTheFirstWordBeyondTheInitialWindow() {
        val rate = 16000
        val windows = mutableListOf<Pair<Int, Int>>()
        val selected = TinyLanguages.identify(31 * rate) { offset, count ->
            windows += offset / rate to count / rate
            if (offset < 20 * rate) FloatArray(0) else floatArrayOf(.1f, .8f)
        }
        assertEquals(1, selected)
        assertEquals(listOf(0 to 4, 0 to 12, 10 to 12, 20 to 11), windows)
    }

    @Test fun aWordCutAtTheWindowBoundaryGetsMoreAudioOnlyIfNoEarlierSpeechWasHeard() {
        val rate = 16000
        for (start in listOf(8, 11)) {
            val result = TinyLanguages.identify(18 * rate) { offset, count ->
                when {
                    offset + count <= start * rate -> FloatArray(0)
                    offset == 0 -> floatArrayOf(.1f, .2f)
                    else -> floatArrayOf(.1f, .8f)
                }
            }
            assertEquals(if (start == 11) 1 else null, result)
        }
    }

    @Test fun weakSpeechIsNeverReplacedByALaterLanguageAndErrorsStopImmediately() {
        var calls = 0
        assertNull(TinyLanguages.identify(16000 * 600) { _, _ -> calls++; floatArrayOf(.2f, .1f) })
        assertEquals(2, calls)
        assertNull(TinyLanguages.identify(16000 * 600) { _, _ -> calls++; null })
        assertEquals(3, calls)
        assertNull(TinyLanguages.identify(16000 * 4) { _, _ -> calls++; FloatArray(0) })
        assertEquals(4, calls)
    }

    @Test fun weakTiedOrInvalidScoresDoNotChangeLanguage() {
        assertEquals(0, TinyLanguages.confident(floatArrayOf(.25f, .125f)))
        assertEquals(2, TinyLanguages.confident(floatArrayOf(.07f, .21f, .5f)))
        assertNull(TinyLanguages.confident(floatArrayOf(.249f, 0f)))
        assertNull(TinyLanguages.confident(floatArrayOf(.26f, .01f, .5f)))
        assertNull(TinyLanguages.confident(floatArrayOf(.5f, .5f)))
        assertNull(TinyLanguages.confident(floatArrayOf(Float.NaN, .9f)))
        assertNull(TinyLanguages.confident(floatArrayOf(1f)))
    }

    @Test fun finalArabicRecoveryOnlyAppliesToTheExactPairInEitherOrder() {
        fun decide(codes: List<String>, vararg scores: Float) =
            TinyLanguages.Windows(finalCandidates = codes).identify(16000) { _, _ -> scores }
        val pair = listOf("en", "ar")
        val mean = 1f / 79
        assertEquals(1, decide(pair, .01f, 4 * mean))
        assertEquals(0, decide(pair.reversed(), .13f, .006f))
        assertNull(decide(pair, .01f, .05f))
        assertNull(decide(pair, mean, .12f))
        assertNull(decide(pair, .14f, .005f))
        assertNull(decide(pair, .0144f, .2157f))
        assertNull(decide(pair, -.01f, .2f))
        assertNull(decide(pair, .01f, Float.NaN))
        assertNull(decide(pair))
        assertNull(decide(pair, .1f))
        assertNull(decide(listOf("es", "ar"), .01f, .12f))
        assertNull(decide(listOf("en", "es"), .01f, .12f))
        assertNull(decide(listOf("en", "ar", "es"), .01f, .12f, .001f))
        assertEquals(0, decide(pair, .25f, .125f))
        assertEquals(1, decide(pair, .125f, .25f))
    }

    @Test fun aWeakArabicPrefixNeverOverridesLaterSpeechOrPinsTheLiveDecoder() {
        val pair = listOf("en", "ar")
        val weak = floatArrayOf(.01f, .12f)
        val rate = 16000
        assertNull(TinyLanguages.Windows().identify(4 * rate) { _, _ -> weak })
        val calls = mutableListOf<Int>()
        assertEquals(0, TinyLanguages.identify(7 * rate, pair) { _, count ->
            calls += count
            if (count == 4 * rate) weak else floatArrayOf(.8f, .01f)
        })
        assertEquals(listOf(4 * rate, 7 * rate), calls)
        assertNull(TinyLanguages.identify(8 * rate, pair) { _, count -> if (count == 4 * rate) weak else null })
        assertNull(TinyLanguages.identify(9 * rate, pair) { _, count ->
            if (count == 4 * rate) weak else floatArrayOf(.04f, .05f)
        })
        assertEquals(1, TinyLanguages.identify(15 * rate, pair) { offset, count ->
            if (offset + count <= 12 * rate) FloatArray(0) else weak
        })
    }

    @Test fun autoCannotOverwriteOrDuplicateAnExistingManualLanguage() {
        val fallback = Shortcut("ar", ar.model, "TinyASR", true, explicitScript = true)
        for (pack in listOf("tinyasr", "gigaam-v4")) {
            val manual = Shortcut("en", pack, pack, false)
            val shortcuts = TinyLanguages.shortcuts(listOf(manual, fallback), listOf(ar, en), true)
            assertEquals(manual, shortcuts.single { it.code == "en" })
            assertEquals(listOf(ar, en), shortcuts.single { it.active }.candidates)
        }
    }

    @Test fun theFallbackCanUseADifferentPackFromItsManualShortcut() {
        for (pack in listOf("tinyasr", "gigaam-v4")) {
            val remembered = LocalModels.all.single { it.id == pack }
            val manual = LanguagePlan.shortcuts(null, "en", "en") { if (it == "en") remembered else null }
            val shortcuts = TinyLanguages.shortcuts(manual, listOf(en, ar), true)
            assertEquals(pack, shortcuts.single { it.code == "en" }.model)
            assertEquals(en, shortcuts.single { it.active }.candidates.first())
            assertEquals(ar.model, shortcuts.single { it.code == "ar" }.model)
        }
    }

    @Test fun aSingleManualShortcutCanReachAutoAndEachLanguageInStableOrder() {
        val base = Shortcut("en", en.model, "TinyASR", true, explicitScript = true)
        val whisper = Shortcut("auto", "small", "Whisper Small", false)
        val original = listOf(base, whisper)
        assertEquals(original, TinyLanguages.shortcuts(original, emptyList(), false))
        val enabled = TinyLanguages.shortcuts(original, choices, true)
        assertEquals(listOf(OnDeviceSpeech.TINY_AUTO, "en", "es", "ar", "auto"), enabled.map { it.code })
        assertEquals(choices, enabled.single { it.active }.candidates)
        assertEquals(ar.model, enabled.single { it.code == "ar" }.model)
        for (pair in choices) {
            val manual = base.copy(code = pair.language, model = pair.model)
            val paused = TinyLanguages.shortcuts(listOf(manual, whisper), choices, false)
            assertEquals(manual, paused.single { it.active })
            assertEquals(enabled.map { it.code }, paused.map { it.code })
        }
    }
}
