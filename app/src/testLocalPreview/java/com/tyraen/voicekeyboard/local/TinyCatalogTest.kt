package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TinyCatalogTest {
    private val legacy = TinyCatalog.all.single { it.id == "tinyasr" }

    @Test fun everyKeyboardLanguageHasAPackAndOnlyEnglishIsShared() {
        val codes = TinyCatalog.all.flatMap(TinyCatalog::languages)
        assertEquals(TranscriptionLocale.entries.map { it.code }.toSet(), codes.toSet())
        assertEquals(mapOf("en" to 2), codes.groupingBy { it }.eachCount().filterValues { it > 1 })
        assertEquals(listOf("ru", "en"), TinyCatalog.languages(legacy))
        assertEquals(listOf("es", "it", "pt", "en"),
            TinyCatalog.languages(TinyCatalog.all.single { it.filename == "en-es-it-pt.tzf.gz" }))
    }

    @Test fun eachPackHasOnePinnedDownloadAndAnExactInflationBound() {
        val models = TinyCatalog.all
        assertEquals(13, models.size)
        assertEquals(13, models.distinctBy { it.id }.size)
        assertEquals(13, models.distinctBy { it.storageKey }.size)
        assertEquals(448_314_311L, models.sumOf { it.size })
        for (model in models) {
            val file = model.files.single()
            val name = file.filename.removeSuffix(".tzf.gz")
            assertEquals(if (model == legacy) "tinyasr" else "tinyasr-$name", model.id)
            assertTrue(file.sha256.matches(Regex("[a-f0-9]{64}")))
            assertEquals("https://huggingface.co/TelegramMessenger/TinyASR/resolve/" +
                "7a22af6ecb5b28aab96afb92be6b528b079a4d7d/models/$name.tzf.gz", model.url(file))
            for (code in TinyCatalog.languages(model)) {
                assertTrue(code in name.split('-'))
                val decoder = TinyCatalog.decoder(file.sha256 + ".bin", file.size, code)
                assertEquals(if (code == "zh") "zh-Hans" else code, decoder.language)
                assertTrue(decoder.expandedBytes in (file.size.toInt() + 1)..(48 * 1024 * 1024))
            }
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
