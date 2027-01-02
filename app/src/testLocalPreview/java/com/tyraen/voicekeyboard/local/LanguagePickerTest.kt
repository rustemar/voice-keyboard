package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.core.locale.LocalLanguageNames
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Companion.TINY_AUTO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import java.util.Locale

class LanguagePickerTest {
    private val codes = listOf("ar", "de", "en", "fi", "fr", "it", "ru", "sr", "sr-Latn")
    private val items = LanguagePickerItems(codes, listOf("ru", "auto", "ru", "en", "it", "de", "ar", "fi"))

    @Test fun compactListAndExpansionRespectTheProvidedCatalog() {
        assertTrue(items.canExpand)
        val short = items.visible(false, "  ") { _, _ -> error("Blank query") }
        assertEquals(listOf("ru", "en", "it", "de", "ar"), short)
        assertEquals(short + listOf("fi", "fr", "sr", "sr-Latn"),
            items.visible(true, "") { _, _ -> error("Blank query") })
    }

    @Test fun searchAlwaysIncludesBothSerbianScriptsAndPrioritizesExactCodes() {
        val options = LanguagePickerItems(codes, listOf("sr-Latn", "en"))
        assertEquals(listOf("sr", "sr-Latn"), options.visible(false, " SR ") { code, term ->
            code.startsWith(term, ignoreCase = true)
        })
        assertTrue(options.visible(true, "missing") { _, _ -> false }.isEmpty())
    }

    @Test fun aSmallPackIsFullyBrowsableWithoutTypingOrExpansion() {
        val pack = listOf("bg", "bs", "hr", "mk", "sl", "sr", "sr-Latn")
        val picker = LanguagePickerItems(pack, listOf("sr", "en", "auto"))
        assertFalse(picker.canExpand)
        assertEquals(listOf("sr") + (pack - "sr"), picker.visible(false, "") { _, _ -> false })
    }

    @Test fun detectionCodesRemainSearchableAcrossLanguagesAndModels() {
        val search = mapOf(
            TINY_AUTO to LocalLanguageNames.detectionSearchText("Определять для каждой записи", "TinyLID $TINY_AUTO"),
            "auto" to LocalLanguageNames.detectionSearchText("Определять автоматически", "Whisper")
        )
        val options = LanguagePickerItems(search.keys.toList(), listOf(TINY_AUTO))
        fun find(query: String) = options.visible(false, query) { code, term ->
            LocalLanguageNames.matches(search.getValue(code), term)
        }
        assertEquals(listOf("auto", TINY_AUTO), find(" AUTO "))
        assertEquals(listOf("auto"), find("автоматически"))
        assertEquals(listOf("auto"), find("whisper"))
        assertEquals(listOf(TINY_AUTO), find("TinyLID"))
    }

    @Test fun regionalSearchKeepsOnlyExistingLanguageAndScriptTargetsInEveryInterface() {
        val samples = mapOf(
            "de" to listOf("de-AT", "de-CH", "de-DE", "Osterreichisches Deutsch", "Schweizer Hochdeutsch"),
            "en" to listOf("en-AU", "EN_GB", "en-IN", "en-US", "индийский английский", "en-CA"),
            "fr" to listOf("fr-CA", "fr-FR", "francais du Quebec", "FRANÇAIS\u00a0DU\u202fCANADA", "fr-CH"),
            "pt" to listOf("pt\u2010BR", "pt\u2011PT", "portugues brasileiro", "European Portuguese"),
            "es" to listOf("es-AR", "rioplatense", "es-MX", "мексиканский испанский"),
            "fa" to listOf("fa-IR", "فارسی ایران", "Iranian Persian"),
            "bn" to listOf("bn-BD", "bn-IN", "বাংলা বাংলাদেশ", "Bengali (India)"),
            "ar" to listOf("ar-001", "العربية الفصحى الحديثة"),
            "nl" to listOf("nl-BE", "nl-NL", "Belgisch Nederlands", "Nederlands (Belgie)"),
            "cs" to listOf("cs-CZ", "Cestina Cesko"),
            "zh" to listOf("zh-Hans-CN", "zh-CN", "簡體中文"),
            "zh-Hant" to listOf("zh-Hant-TW", "zh-TW", "繁体中文"),
            "yue" to listOf("yue-HK", "кантонский китайский"),
            "uz" to listOf("o’zbekcha lotin"), "uz-Cyrl" to listOf("Uzbek Cyrillic"),
            "sr" to listOf("Serbian Cyrillic"), "sr-Latn" to listOf("српски латиница"),
            "nb" to listOf("Norwegian Bokmal"), "nn" to listOf("Norwegian Nynorsk"),
            "ku" to listOf("Northern Kurdish"), "ckb" to listOf("Sorani Kurdish"),
            "ru" to listOf("Русский (Россия)")
        )
        val options = LanguagePickerItems(LanguagePlan.codes, listOf("en", "es"))
        for (entry in TranscriptionLocale.entries) {
            val ui = Locale.forLanguageTag(entry.code)
            val index = LanguagePlan.codes.associateWith {
                LocalLanguageNames.searchText(it, LocalLanguageNames.display(ui, it), ui)
            }
            for ((code, queries) in samples) for (query in queries) {
                val result = options.visible(false, query) { id, term ->
                    LocalLanguageNames.matches(index.getValue(id), term)
                }
                assertEquals("$ui / $query", listOf(code), result)
            }
        }
    }

    @Test fun regionalNamesNeverNarrowExistingResultsOrEscapeTheCurrentModel() {
        val options = LanguagePickerItems(listOf("en", "de", "fr", "zh", "ku", "nl", "ar", "fa"), emptyList())
        fun fallback(query: String) = options.visible(false, query) { _, _ -> false }
        assertEquals(listOf("en", "de"), options.visible(false, "fr-CA") { code, _ -> code == "en" || code == "de" })
        assertEquals(listOf("fr"), fallback("  Français  du   Canada "))
        assertEquals(listOf("zh"), fallback("zh_CN"))
        for (query in listOf("zh-TW", "zh-HK", "yue-HK", "MSA", "Kurdish (Iraq)", "Darija", "Dari", "fa-AF",
            "Swiss German", "Schweizerdeutsch", "gsw", "Vlaams", "Flemish", "Belgium", "Canada", "UK",
            "en-USx", "de-Chile", "us", "French (Cameroon)", "Français du Cana")) {
            assertTrue(query, fallback(query).isEmpty())
        }
    }
}
