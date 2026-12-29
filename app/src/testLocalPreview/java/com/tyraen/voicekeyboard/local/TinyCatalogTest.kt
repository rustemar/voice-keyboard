package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TinyCatalogTest {
    private val legacy = TinyCatalog.all.single { it.id == "tinyasr" }

    @Test fun eachLanguageHasAPackAndExistingDefaultsStayFirst() {
        val codes = TinyCatalog.all.flatMap(TinyCatalog::languages)
        assertTrue(codes.containsAll(TranscriptionLocale.entries.map { it.code }))
        assertEquals(78, codes.toSet().size)
        assertEquals(mapOf("en" to 3, "fa" to 2, "bn" to 2),
            codes.groupingBy { it }.eachCount().filterValues { it > 1 })
        assertEquals(listOf("en", "ru", "uk"), TinyCatalog.languages(legacy))
        assertEquals(listOf("es", "it", "pt", "en"),
            TinyCatalog.languages(TinyCatalog.all.single { it.filename == "en-es-it-pt.tzf.gz" }))
        assertEquals(listOf("fi", "hu", "et"),
            TinyCatalog.languages(TinyCatalog.all.single { it.filename == "hu-fi-et.tzf.gz" }))
    }

    @Test fun eachPackHasOnePinnedDownloadAndAnExactInflationBound() {
        val models = TinyCatalog.all
        assertEquals(38, models.size)
        assertEquals(models.size, models.distinctBy { it.id }.size)
        assertEquals(models.size, models.distinctBy { it.storageKey }.size)
        assertEquals(1_354_486_382L, models.sumOf { it.size })
        val aliases = mapOf("zh" to "zh-Hans", "uz" to "uz-Latn", "ku" to "ku-Kurmanji",
            "ckb" to "ku-Sorani", "nb" to "no-Bokmål", "nn" to "no-Nynorsk")
        var expanded = 0L
        for (model in models) {
            val file = model.files.single()
            val name = file.filename.removeSuffix(".tzf.gz")
            assertEquals(if (model == legacy) "tinyasr" else "tinyasr-$name", model.id)
            assertTrue(file.sha256.matches(Regex("[a-f0-9]{64}")))
            assertEquals("https://huggingface.co/TelegramMessenger/TinyASR/resolve/" +
                "7a22af6ecb5b28aab96afb92be6b528b079a4d7d/models/$name.tzf.gz", model.url(file))
            val languages = TinyCatalog.languages(model)
            assertEquals(languages.distinct(), languages)
            val size = TinyCatalog.decoder(file.sha256 + ".bin", file.size, languages.first()).expandedBytes
            assertTrue(size in (file.size.toInt() + 1)..(48 * 1024 * 1024))
            expanded += size
            for (code in languages) {
                val decoder = TinyCatalog.decoder(file.sha256 + ".bin", file.size, code)
                assertEquals(aliases[code] ?: code, decoder.language)
                assertTrue(decoder.language.substringBefore('-') in name.split('-'))
                assertEquals(size, decoder.expandedBytes)
            }
        }
        assertEquals(1_557_228_979L, expanded)
    }

    @Test fun serbianScriptsShareOneDownloadAndUseDistinctDecoders() {
        val model = TinyCatalog.all.single { "sr" in TinyCatalog.languages(it) }
        assertEquals("bg-sr-hr-bs-sl-mk.tzf.gz", model.filename)
        assertEquals("Telegram TinyASR · BG / SR +4", model.name)
        assertEquals(listOf("bg", "sr", "sr-Latn", "hr", "bs", "sl", "mk"), TinyCatalog.languages(model))
        val file = "5a0818f88129b4ca15a6e5684901329a056661d9b8b8025d69ac8bb242d9d189.bin"
        assertEquals(file, model.storageKey + ".bin")
        for (code in listOf("sr", "sr-Latn")) {
            val decoder = TinyCatalog.decoder(file, 36_792_910L, code)
            assertEquals(code, decoder.language)
            assertEquals(41_178_617, decoder.expandedBytes)
        }
    }

    @Test fun persianAndEnglishShareWeightsButUseDifferentDecoderLanguages() {
        val model = TinyCatalog.all.single { it.id == "tinyasr-en-fa" }
        assertEquals("en-fa.tzf.gz", model.filename)
        assertEquals(listOf("fa", "en"), TinyCatalog.languages(model))
        val file = "026ec5da9f9eede7619f2c18e1fe2766a389dd6368f998572d2edc7cb9e36411.bin"
        val decoder = TinyCatalog.decoder(file, 30_111_631L, "fa")
        assertEquals("fa", decoder.language)
        assertEquals("en", TinyCatalog.decoder(file, model.size, "en").language)
        assertEquals(34_619_127, decoder.expandedBytes)
        assertThrows(IllegalArgumentException::class.java) {
            TinyCatalog.decoder(file, model.size, "ar")
        }
    }

    @Test fun queuedLegacyRecordingsKeepTheirLanguageAndStorageKey() {
        val file = "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53.bin"
        assertEquals(file, legacy.storageKey + ".bin")
        val decoder = TinyCatalog.decoder(file, 33_400_935L, "uk")
        assertEquals("uk", decoder.language)
        assertEquals(38_257_705, decoder.expandedBytes)
    }

    @Test fun wrongFileOrLanguageIsRejectedBeforeLoadingNativeCode() {
        val model = TinyCatalog.all.single { it.filename == "fr-de.tzf.gz" }
        val file = model.storageKey + ".bin"
        for (language in listOf("", "auto", "en", "uk", "fr,de", "zh")) {
            assertThrows(IllegalArgumentException::class.java) {
                TinyCatalog.decoder(file, model.size, language)
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            TinyCatalog.decoder(file, model.size - 1, "fr")
        }
        assertThrows(IllegalArgumentException::class.java) {
            TinyCatalog.decoder(model.storageKey + ".part", model.size, "de")
        }
    }
}
