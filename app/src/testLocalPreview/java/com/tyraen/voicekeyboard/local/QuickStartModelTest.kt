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

    @Test fun bothEnglishPacksAreEligibleForResume() {
        val limited = capable.copy(processors = 2)
        val packs = LanguagePlan.choices("en").filter { it.engine == Engine.TINY }
        assertSame(packs.minBy { it.size }, suggest("en", limited))
        for (pack in packs) {
            assertSame(pack, suggest("en", limited, mapOf(pack to pack.size / 2)))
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
        assertSame(whisper, pick(tiny, whisper))
        assertSame(giga, pick(null, null))
    }
}
