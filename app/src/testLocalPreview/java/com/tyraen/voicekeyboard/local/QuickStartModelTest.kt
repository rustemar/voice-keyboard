package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.local.LocalModels.Model
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickStartModelTest {
    private val capable = QuickStartModel.Device(8_000_000_000L, false, 8, 1_000_000_000L)
    private val giga = LanguagePlan.choices("ru").first()
    private val tiny = LanguagePlan.choices("ru").single { it.engine == Engine.TINY }

    private fun suggest(
        language: String, device: QuickStartModel.Device, partial: Map<Model, Long> = emptyMap()
    ) = QuickStartModel.suggest(language, null, null, device, { false }, { partial[it] ?: 0L })

    @Test fun capablePhonesKeepLanguageRankingAndSmallerPhonesGetACompatibleTinyPack() {
        val constrained = listOf(
            capable.copy(lowRam = true), capable.copy(totalMemory = 0), capable.copy(totalMemory = 2_000_000_000L),
            capable.copy(processors = 3), capable.copy(usableSpace = 60_000_000L)
        )
        for (code in LanguagePlan.codes) {
            assertSame(code, LanguagePlan.choices(code).first(), suggest(code, capable))
            for (device in constrained) {
                val compact = suggest(code, device)
                assertEquals(code, Engine.TINY, compact.engine)
                assertTrue(code, code in LanguagePlan.languages(compact))
                assertEquals(code, LanguagePlan.route(compact, code))
            }
        }
    }

    @Test fun largerEncodersNeedMoreHeadroomThanGigaV4() {
        val four = capable.copy(processors = 4, totalMemory = 3_200_000_000L)
        val six = four.copy(totalMemory = 4_800_000_000L)
        assertSame(giga, suggest("ru", four))
        assertSame(tiny, suggest("ru", four.copy(totalMemory = four.totalMemory - 1)))
        for (code in listOf("fr", "de", "pl", "ja")) {
            assertEquals(Engine.TINY, suggest(code, four).engine)
            assertSame(LanguagePlan.choices(code).first(), suggest(code, six))
        }
    }

    @Test fun reserveAndPartialFilesMatchTheDownloader() {
        val exact = capable.copy(usableSpace = giga.size + 16L * 1024 * 1024)
        assertSame(giga, suggest("ru", exact))
        assertSame(tiny, suggest("ru", exact.copy(usableSpace = exact.usableSpace - 1)))
        val paused = exact.copy(usableSpace = exact.usableSpace - 200_000_000L)
        assertSame(giga, suggest("ru", paused, mapOf(giga to 200_000_000L)))
        assertSame(tiny, suggest("ru", capable, mapOf(tiny to 100L)))
        val full = capable.copy(usableSpace = 0)
        assertSame(giga, suggest("ru", full, mapOf(giga to giga.size)))
        assertSame(tiny, suggest("ru", full))
    }

    @Test fun allEnglishPacksAreEligibleForResume() {
        val limited = capable.copy(processors = 2)
        val packs = LanguagePlan.choices("en").filter { it.engine == Engine.TINY }
        for (pack in packs) {
            assertSame(pack, suggest("en", limited, mapOf(pack to 1L)))
            assertSame(pack, suggest("en", limited, mapOf(pack to pack.size / 2)))
        }
    }

    @Test fun khmerAndEnglishNeedOnlyOneDownload() {
        val khmer = LanguagePlan.choices("km").first()
        assertEquals(listOf("km", "en"), LanguagePlan.selectableLanguages(khmer))
        assertSame(khmer, QuickStartModel.suggest("en", null, khmer, capable, { it == khmer }, { 0L }))
    }

    @Test fun englishKeepsItsCompactDefaultButCanReuseThePersianDownload() {
        val english = LanguagePlan.choices("es").single { it.engine == Engine.TINY }
        val persian = LanguagePlan.choices("fa").first()
        val limited = capable.copy(processors = 2, usableSpace = english.size + 16L * 1024 * 1024)
        assertSame(english, suggest("en", limited))
        val tight = limited.copy(usableSpace = limited.usableSpace - 1)
        assertSame(persian, suggest("en", tight))
        assertSame(english, suggest("en", tight, mapOf(english to 1L)))
        assertSame(persian, suggest("en", capable, mapOf(persian to 1L)))
        assertSame(persian, QuickStartModel.suggest("en", null, null, capable, { it == persian }, { 0L }))
    }

    @Test fun whisperOnItsOwnIsNeverAnAutomaticSuggestionForANewLanguage() {
        for (code in LanguagePlan.codes) {
            for (model in LanguagePlan.choices(code).filter { it.engine == Engine.WHISPER }) {
                val automatic = QuickStartModel.suggest(code, null, model, capable, { it == model }, { 0L })
                assertSame(code, LanguagePlan.choices(code).first(), automatic)
                assertSame(model, QuickStartModel.suggest(code, model, null, capable, { it == model }, { 0L }))
            }
        }
    }

    @Test fun aCompatibleExistingChoiceAlwaysWinsEvenWithoutSpaceForAnotherDownload() {
        val limited = capable.copy(lowRam = true, usableSpace = 0L)
        val whisper = LanguagePlan.choices("ru").last()
        val present = setOf(giga, whisper)
        fun pick(preferred: Model?, active: Model?) =
            QuickStartModel.suggest("ru", preferred, active, limited, present::contains) {
                error("Already installed")
            }
        assertSame(whisper, pick(whisper, giga))
        assertSame(giga, pick(tiny, whisper))
        assertSame(giga, pick(null, null))
    }
}
