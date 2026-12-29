package com.tyraen.voicekeyboard.local

import org.junit.Assert.*
import org.junit.Test

class LanguagePlanTest {
    @Test fun persianOffersBilingualTinyAndMultilingualWhisperOnly() {
        val choices = LanguagePlan.choices("fa")
        assertEquals(listOf("tinyasr-en-fa", "base", "small", "large-v3-turbo"), choices.map { it.id })
        val tiny = choices.first()
        assertEquals(listOf("fa", "en"), LanguagePlan.selectableLanguages(tiny))
        assertEquals("fa", LanguagePlan.benchmarkCode(tiny))
        assertEquals("fa", LanguagePlan.route(tiny, "auto"))
        assertEquals("en", LanguagePlan.route(tiny, "en"))
        val shortcuts = LanguagePlan.shortcuts(tiny, "en", "fa") { if (it == "en") tiny else null }
        assertEquals("en", shortcuts.single { !it.active }.code)
        assertEquals("fa", shortcuts.single { it.active }.code)
    }

    @Test fun eachKeyboardLanguageHasAnAffordableOfflineChoice() {
        assertEquals(18, LanguagePlan.codes.size)
        assertFalse("uk" in LanguagePlan.codes)
        for (code in LanguagePlan.codes) {
            val choices = LanguagePlan.choices(code)
            assertTrue(choices.any { it.engine == Engine.TINY && it.size < 40_000_000 })
            for (model in choices) {
                assertTrue(code in LanguagePlan.languages(model))
                val explicit = model.engine == Engine.TINY || model.engine == Engine.WHISPER
                assertEquals(if (explicit) code else "auto", LanguagePlan.route(model, code))
            }
        }
    }

    @Test fun whisperIsLastForEveryLanguageAndKeepsTheChosenLanguage() {
        val ids = listOf("base", "small", "large-v3-turbo")
        for (code in LanguagePlan.codes) {
            val choices = LanguagePlan.choices(code)
            val whisper = choices.filter { it.engine == Engine.WHISPER }
            assertEquals(code, ids, whisper.map { it.id })
            assertEquals(code, whisper, choices.takeLast(ids.size))
            for (model in whisper) {
                assertTrue(LanguagePlan.supportsShortcut(model, code))
                assertEquals(code, LanguagePlan.activeCode(model, "ru", LanguagePlan.route(model, code)))
            }
        }
    }

    @Test fun comparisonsIncludeInstalledWhisperModelsLastAndInSizeOrder() {
        val whisper = LocalModels.all.filter { it.engine == Engine.WHISPER }
        val giga = LanguagePlan.choices("ru").first()
        assertEquals(listOf(giga) + whisper, LanguagePlan.current(whisper.reversed() + giga))
        assertEquals(whisper.take(2), LanguagePlan.current(whisper.take(2)))
    }

    @Test fun suggestionsRespectTheExistingTrials() {
        val groups = mapOf(
            Engine.GIGA to "ru en",
            Engine.MULTI to "be de es it pt",
            Engine.PARAKEET to "fr",
            Engine.NANO to "pl el ja ko zh ar",
            Engine.TINY to "fi tr hi fa"
        )
        for ((engine, codes) in groups) for (code in codes.split(' ')) {
            assertEquals(engine, LanguagePlan.choices(code).first().engine)
        }
        assertFalse(ParakeetCatalog.model in LanguagePlan.choices("ja"))
        assertTrue(ParakeetCatalog.model in LanguagePlan.choices("ru"))
        assertEquals(10, LanguagePlan.languages(ParakeetCatalog.model).size)
    }

    @Test fun sharedWeightsAreNotDownloadedTwice() {
        fun tiny(code: String) = LanguagePlan.choices(code).first { it.engine == Engine.TINY }
        assertSame(tiny("fr"), tiny("de"))
        assertSame(tiny("pt"), tiny("it"))
        assertEquals("fr", LanguagePlan.route(tiny("de"), "fr"))
        assertEquals("fr", LanguagePlan.route(tiny("de"), "ru"))
        assertEquals("en", LanguagePlan.route(tiny("ru"), "en"))
        assertEquals(listOf("tinyasr-en-fa", "tinyasr-en-es-it-pt", "tinyasr"),
            LanguagePlan.choices("en").filter { it.engine == Engine.TINY }.map { it.id })
    }

    @Test fun unsavedRoutesNeverSelectRussianForAnotherLocale() {
        for (code in LanguagePlan.codes + "unknown") {
            for (model in LocalModels.all) {
                val route = LanguagePlan.storedRoute(model, null, null, code)
                if (model.engine == Engine.WHISPER) assertEquals(code, "auto", route)
                if (code != "ru") {
                    assertNotEquals(model.id, "ru", route)
                    assertNotEquals(model.id, "ru", LanguagePlan.activeCode(model, code, route))
                }
            }
        }
    }

    @Test fun savedChoicesSurviveRegardlessOfTheInterfaceLanguage() {
        for (model in LocalModels.all) {
            for (code in LanguagePlan.selectableLanguages(model)) {
                assertEquals(code, LanguagePlan.storedRoute(model, code, null, "fa"))
            }
        }
        val legacy = TinyCatalog.all.single { it.id == "tinyasr" }
        assertEquals("uk", LanguagePlan.storedRoute(legacy, "uk", null, "en"))
        assertEquals("ru", LanguagePlan.storedRoute(legacy, null, "ru", "de"))
        assertEquals("en", LanguagePlan.storedRoute(legacy, null, null, "ar"))
        assertEquals("ru", LanguagePlan.storedRoute(legacy, null, null, "ru"))
    }

    @Test fun manualSelectionPreservesLegacyAutoDetection() {
        for (model in LocalModels.all) {
            val options = LanguagePlan.selectableLanguages(model)
            when (model.engine) {
                Engine.WHISPER -> {
                    assertEquals(listOf("auto") + LanguagePlan.codes, options)
                    assertEquals("auto", LanguagePlan.route(model, options.first()))
                }
                Engine.TINY -> assertEquals(LanguagePlan.languages(model), options)
                else -> assertTrue(options.isEmpty())
            }
            assertTrue(LanguagePlan.languages(model).isNotEmpty())
        }
    }

    @Test fun benchmarkIsAlwaysInASupportedLanguage() {
        val clips = setOf("ru", "es", "fr", "pl", "fi", "tr", "el", "be", "hi", "ja", "ko", "zh", "ar", "fa")
        assertEquals(clips, LocalModels.all.map { LanguagePlan.benchmarkCode(it) }.toSet())
        for (model in LocalModels.all) {
            assertTrue(LanguagePlan.benchmarkCode(model) in LanguagePlan.languages(model))
        }
    }

    @Test fun automaticModelsHaveOneKeyPerSavedLanguageOnly() {
        val ru = LanguagePlan.choices("ru").first()
        val de = LanguagePlan.choices("de").first()
        val saved = mapOf("ru" to ru, "de" to de)
        val before = LanguagePlan.shortcuts(ru, "ru", "auto", saved::get)
        val after = LanguagePlan.shortcuts(de, "de", "auto", saved::get)
        assertEquals(listOf("de", "ru"), before.map { it.code })
        assertEquals(before.map { it.code }, after.map { it.code })
        assertEquals(ru.id, before.single { it.active }.model)
        assertEquals(de.id, after.single { it.active }.model)
        assertEquals("auto", LanguagePlan.route(de, "de"))
    }

    @Test fun theSameAutomaticModelCanBeSelectedForTwoDifferentLanguages() {
        val giga = LanguagePlan.choices("ru").first()
        assertEquals("ru", LanguagePlan.activeCode(giga, "ru", "auto"))
        val pairs = LanguagePlan.shortcuts(giga, "en", "auto") { if (it == "ru") giga else null }
        assertEquals(setOf("en", "ru"), pairs.map { it.code }.toSet())
        assertEquals("en", pairs.single { it.active }.code)
        assertFalse(LanguagePlan.supportsShortcut(giga, "auto"))
    }

    @Test fun legacyAutomaticDetectionStaysReachableAfterLanguageSwitch() {
        val old = LocalModels.all.first { it.engine == Engine.WHISPER }
        val ru = LanguagePlan.choices("ru").first()
        assertTrue(LanguagePlan.supportsShortcut(old, "auto"))
        val saved = mapOf("ru" to ru, "auto" to old)
        assertEquals(listOf("ru", "auto"), LanguagePlan.shortcuts(ru, "ru", "auto", saved::get).map { it.code })
        assertEquals("auto", LanguagePlan.shortcuts(old, "ru", "auto", saved::get).single { it.active }.code)
    }

    @Test fun tinyUsesTheSelectedDecoderAndMissingPacksHaveNoShortcut() {
        val tiny = LanguagePlan.choices("de").single { it.engine == Engine.TINY }
        val choices = LanguagePlan.shortcuts(tiny, "fr", "de") { if (it == "fr") tiny else null }
        assertEquals("de", choices.single { it.active }.code)
        assertEquals("fr", choices.single { !it.active }.code)
        assertEquals("fr", LanguagePlan.route(tiny, "fr"))
        assertEquals("de", LanguagePlan.shortcuts(tiny, "de", "de") { null }.single().code)
    }
}
