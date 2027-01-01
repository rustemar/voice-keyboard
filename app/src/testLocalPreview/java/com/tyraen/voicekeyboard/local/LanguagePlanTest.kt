package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Language
import org.junit.Assert.*
import org.junit.Test

class LanguagePlanTest {
    @Test fun keyboardUsesTheSameCompactModelNamesInStatusAndShortcuts() {
        val names = mapOf(
            "parakeet-v3" to "Parakeet v3", "cohere-transcribe-2.0-nano" to "Nano 2.0",
            "gigaam-v4" to "GigaAM v4", "gigaam-multi-v2" to "GigaAM Multi v2",
            "base" to "Whisper Base", "small" to "Whisper Small", "large-v3-turbo" to "Whisper v3 Turbo"
        )
        for (model in LocalModels.all) {
            val code = LanguagePlan.languages(model).first()
            val route = LanguagePlan.route(model, code)
            val shortcut = LanguagePlan.shortcuts(model, code, route) { null }.single()
            val name = if (model.engine == Engine.TINY) "TinyASR" else names.getValue(model.id)
            assertEquals(name, shortcut.keyboardTitle)
            assertEquals(code, shortcut.code)
            assertEquals(model.id, shortcut.model)
            assertEquals("$name · ${code.uppercase()}", LanguagePlan.keyboardStatus(model, code, emptyList(), "Auto"))
            if (model.engine == Engine.TINY) assertTrue(model.title.startsWith("Telegram TinyASR"))
            else assertEquals(model.title, shortcut.title)
        }
        assertEquals("NVIDIA Parakeet v3", ParakeetCatalog.model.title)
    }

    @Test fun keyboardKeepsTheSelectedScriptAndAutoFallbackInTheCompactStatus() {
        val tiny = LanguagePlan.choices("zh-Hant").single()
        val choices = listOf(Language(tiny.id, "zh-Hant"), Language("tinyasr", "ru"), Language("tinyasr", "en"))
        fun status(count: Int) = LanguagePlan.keyboardStatus(tiny, "zh-Hant", choices.take(count), "Авто")
        assertEquals("TinyASR · ZH-T", status(0))
        assertEquals("TinyASR · Авто ZH-T/RU", status(2))
        assertEquals("TinyASR · Авто ZH-T/RU +1", status(3))
        val whisper = LocalModels.all.single { it.id == "small" }
        assertEquals("Whisper Small · Авто", LanguagePlan.keyboardStatus(whisper, "auto", emptyList(), "Авто"))
    }

    @Test fun resumingAnUnfilteredDownloadNeverGuessesTheFirstLanguage() {
        for (code in listOf("sr-Latn", "uz-Cyrl", "zh-Hant")) {
            val model = LanguagePlan.choices(code).first()
            assertEquals(code, LanguagePlan.resumedLanguage(model, code, 1, 1))
            assertNull(LanguagePlan.resumedLanguage(model, null, 1, 1))
            assertNull(LanguagePlan.resumedLanguage(model, "ru", 1, 1))
            assertNull(LanguagePlan.resumedLanguage(model, code, 1, 2))
            assertNull(LanguagePlan.resumedLanguage(model, code, -1, -1))
        }
    }

    @Test fun dutchUsesItsOwnRouteInTheSharedPack() {
        val tiny = LanguagePlan.choices("nl").first()
        assertEquals("tinyasr-nl-sv-no-da-is-af", tiny.id)
        assertSame(tiny, LanguagePlan.choices("sv").first())
        assertEquals("nl", LanguagePlan.route(tiny, "nl"))
        assertEquals("sv", LanguagePlan.route(tiny, "sv"))
    }

    @Test fun czechKeepsTheSharedPackAndCzechRoute() {
        val choices = LanguagePlan.choices("cs")
        assertEquals(listOf("tinyasr-pl-cs-sk", "parakeet-v3", "base", "small", "large-v3-turbo"),
            choices.map { it.id })
        assertEquals("cs", LanguagePlan.route(choices.first(), "cs"))
    }

    @Test fun persianKeepsTheBilingualPackFirst() {
        val choices = LanguagePlan.choices("fa")
        assertEquals(listOf("tinyasr-en-fa", "tinyasr-fa", "base", "small", "large-v3-turbo"), choices.map { it.id })
        val tiny = choices.first()
        assertEquals(listOf("fa", "en"), LanguagePlan.selectableLanguages(tiny))
        assertEquals("fa", LanguagePlan.benchmarkCode(tiny))
        assertEquals("fa", LanguagePlan.route(tiny, "auto"))
        assertEquals("en", LanguagePlan.route(tiny, "en"))
        val shortcuts = LanguagePlan.shortcuts(tiny, "en", "fa") { if (it == "en") tiny else null }
        assertEquals("en", shortcuts.single { !it.active }.code)
        assertEquals("fa", shortcuts.single { it.active }.code)
    }

    @Test fun dictationExtendsTheExistingLanguageOrderAndEveryCodeHasACompactPack() {
        val original = TranscriptionLocale.entries.map { it.code }
        assertEquals(20, original.size)
        assertEquals(original, LanguagePlan.codes.take(original.size))
        assertEquals(78, LanguagePlan.codes.size)
        assertEquals(TinyCatalog.all.flatMap(TinyCatalog::languages).toSet(), LanguagePlan.codes.toSet())
        for (code in LanguagePlan.codes) {
            val choices = LanguagePlan.choices(code)
            assertTrue(choices.any { it.engine == Engine.TINY && it.size < 40_000_000 })
            if (code !in original) assertEquals(code, Engine.TINY, choices.first().engine)
            assertEquals(choices.distinct(), choices)
            for (model in choices) {
                assertTrue(code in LanguagePlan.languages(model))
                val explicit = model.engine == Engine.TINY || model.engine == Engine.WHISPER
                assertEquals(if (explicit) code else "auto", LanguagePlan.route(model, code))
            }
        }
    }

    @Test fun whisperIsLastOnlyWhereTheSelectedModelHasThatLanguageToken() {
        val unavailable = setOf("ky", "uz-Cyrl", "zh-Hant", "sr-Latn", "or", "ku", "ckb", "nb")
        for (code in LanguagePlan.codes) {
            val choices = LanguagePlan.choices(code)
            val whisper = choices.filter { it.engine == Engine.WHISPER }
            val ids = when (code) {
                in unavailable -> emptyList()
                "yue" -> listOf("large-v3-turbo")
                else -> listOf("base", "small", "large-v3-turbo")
            }
            assertEquals(code, ids, whisper.map { it.id })
            assertEquals(code, whisper, choices.takeLast(ids.size))
            for (model in LocalModels.all.filter { it.engine == Engine.WHISPER }) {
                val supported = model.id in ids
                assertEquals(code, supported, LanguagePlan.supportsShortcut(model, code))
                assertEquals(code, supported, code in LanguagePlan.selectableLanguages(model))
                val token = if (supported) code else "auto"
                assertEquals(token, LanguagePlan.route(model, code))
                assertEquals(token, LanguagePlan.storedRoute(model, code, null, "ru"))
                assertEquals(token, LanguagePlan.activeCode(model, "ru", token))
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
    }

    @Test fun automaticModelsUseOnlyTheirPublishedLanguagesInTheCatalog() {
        val exported = mapOf(
            Engine.MULTI to "ru en kk ky uz be fr es ba ka hy ro tk az tg de it nl pl pt tt",
            Engine.PARAKEET to "bg hr cs da nl en et fi fr de el hu it lv lt pl pt ro sk sl es sv ru uk"
        )
        for ((engine, languages) in exported) {
            val model = LocalModels.all.single { it.engine == engine }
            val codes = languages.split(' ').toSet()
            assertEquals(codes, LanguagePlan.languages(model).toSet())
            for (code in LanguagePlan.codes) {
                assertEquals(code, code in codes, model in LanguagePlan.choices(code))
                assertEquals(code, code in codes, LanguagePlan.supportsShortcut(model, code))
            }
        }
        assertEquals(listOf(Engine.TINY, Engine.NANO, Engine.MULTI, Engine.PARAKEET, Engine.WHISPER),
            LanguagePlan.choices("nl").map { it.engine }.distinct())
        assertEquals(listOf(Engine.TINY, Engine.MULTI), LanguagePlan.choices("ky").map { it.engine })
    }

    @Test fun sharedSerbianPackKeepsTheTwoScriptChoicesIndependent() {
        val tiny = LanguagePlan.choices("sr-Latn").single()
        assertSame(tiny, LanguagePlan.choices("sr").first())
        assertEquals("sr-Latn", LanguagePlan.route(tiny, "sr-Latn"))
        assertEquals("sr", LanguagePlan.route(tiny, "sr"))
        val active = LanguagePlan.shortcuts(tiny, "sr-Latn", "sr-Latn") { if (it == "sr") tiny else null }
        assertEquals("sr-Latn", active.single { it.active }.code)
        assertEquals("sr", active.single { !it.active }.code)
    }

    @Test fun sharedWeightsAreNotDownloadedTwice() {
        fun tiny(code: String) = LanguagePlan.choices(code).first { it.engine == Engine.TINY }
        assertSame(tiny("fr"), tiny("de"))
        assertSame(tiny("pt"), tiny("it"))
        assertEquals("fr", LanguagePlan.route(tiny("de"), "fr"))
        assertEquals("fr", LanguagePlan.route(tiny("de"), "ru"))
        assertEquals("en", LanguagePlan.route(tiny("ru"), "en"))
        assertEquals(listOf("tinyasr-en-fa", "tinyasr-en-km", "tinyasr-en-es-it-pt", "tinyasr"),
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
                    assertEquals(listOf("auto") + LanguagePlan.languages(model), options)
                    assertEquals("auto", LanguagePlan.route(model, options.first()))
                }
                Engine.TINY -> assertEquals(LanguagePlan.languages(model), options)
                else -> assertTrue(options.isEmpty())
            }
            assertTrue(LanguagePlan.languages(model).isNotEmpty())
        }
    }

    @Test fun benchmarkRequiresASupportedBundledRecording() {
        val clips = setOf("ru", "es", "fr", "pl", "fi", "tr", "el", "be", "hi", "ja", "ko", "zh", "ar", "fa")
        val available = LocalModels.all.filter(SpeechBenchmark::supports)
        assertEquals(clips, available.map { LanguagePlan.benchmarkCode(it) }.toSet())
        for (model in LocalModels.all) {
            val code = LanguagePlan.benchmarkCode(model)
            assertTrue(code in LanguagePlan.languages(model))
            assertEquals(model.id, code in clips, SpeechBenchmark.supports(model))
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
