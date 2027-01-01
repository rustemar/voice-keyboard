package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.core.locale.LocalLanguageNames
import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class LocalLanguageNamesTest {
    @Test fun deviceLocalesChooseTheCorrespondingSpeechScript() {
        val samples = mapOf(
            "cs-CZ" to "cs", "nl-NL" to "nl", "nl-BE" to "nl",
            "sr-RS" to "sr", "sr-Cyrl-RS" to "sr", "sr-Latn-RS" to "sr-Latn",
            "uz-UZ" to "uz", "uz-Cyrl-UZ" to "uz-Cyrl", "zh-Hant" to "zh-Hant",
            "zh-TW" to "zh-Hant", "zh-HK" to "zh-Hant", "zh-Hans-HK" to "zh",
            "zh-CN" to "zh", "id-ID" to "id", "he-IL" to "he", "no-NO" to "nb",
            "nn-NO" to "nn", "uk-UA" to "uk", "fa-IR" to "fa", "yue-HK" to "yue",
            "ku-Arab-IQ" to "ckb", "kmr-Latn-TR" to "ku"
        )
        for ((tag, code) in samples) {
            assertEquals(tag, code, LocalLanguageNames.deviceCode(Locale.forLanguageTag(tag)))
            assertTrue(code, code in LanguagePlan.codes)
        }
        assertNull(TranscriptionLocale.resolve("sr"))
        assertNull(TranscriptionLocale.resolve("sv"))
    }

    private fun results(query: String, lang: String = "ru") = LanguagePlan.codes.filter {
        val label = LocalLanguageNames.display(Locale.forLanguageTag(lang), it)
        LocalLanguageNames.matches(LocalLanguageNames.searchText(it, label), query)
    }.toSet()

    @Test fun nativeEnglishAndLocalizedQueriesFindTheSameLanguage() {
        for (term in listOf("Сербский", "Serbian", "srpski", "српски")) {
            assertEquals(term, setOf("sr", "sr-Latn"), results(term))
        }
        assertEquals(setOf("sr-Latn"), results("sr_latn"))
        assertEquals(setOf("sr"), results("ћирилица"))
        assertEquals(setOf("cs"), results("cestina", "en"))
        assertEquals(setOf("ckb"), results("Sorani"))
        assertEquals(setOf("zh-Hant"), results("繁體"))
        assertEquals(setOf("uz-Cyrl"), results("Ўзбекча (кирилл)"))
        assertTrue(results("nonsense query").isEmpty())
    }

    @Test fun searchAcceptsCommonNamesEvenWhenTheyDifferFromAndroidLocaleData() {
        for ((term, code) in mapOf("Bengali" to "bn", "Bangla" to "bn", "Башҡорт" to "ba",
            "粵語" to "yue", "广东话" to "yue", "Kurdî" to "ku", "Oriya" to "or")) {
            assertTrue(term, code in results(term, "en"))
        }
        assertTrue(results("\u0301").isEmpty())
    }

    @Test fun onlyScriptAwareModelsPromiseAnOutputScript() {
        for ((code, language) in mapOf("sr" to "Serbian", "uz" to "Uzbek", "zh" to "Chinese")) {
            assertEquals(language, LocalLanguageNames.display(Locale.ENGLISH, code, false))
            assertNotEquals(language, LocalLanguageNames.display(Locale.ENGLISH, code, true))
            val other = requireNotNull(LocalLanguageNames.otherScript(code))
            assertEquals(code, LocalLanguageNames.otherScript(other))
            assertTrue(other in LanguagePlan.codes)
        }
        assertNull(LocalLanguageNames.otherScript("en"))
    }

    @Test fun allChoicesHaveDistinctKeysAndAreSearchableInEveryInterfaceLocale() {
        val keys = LanguagePlan.codes.map(LocalLanguageNames::key)
        assertEquals(keys.size, keys.distinct().size)
        assertTrue(keys.all { it.length <= 4 })
        for (entry in TranscriptionLocale.entries) {
            val ui = Locale.forLanguageTag(entry.code)
            for (code in LanguagePlan.codes) {
                val name = LocalLanguageNames.display(ui, code)
                val native = LocalLanguageNames.nativeName(code)
                val text = LocalLanguageNames.searchText(code, name)
                for (term in listOf(code, name, native, LocalLanguageNames.display(Locale.ENGLISH, code))) {
                    assertTrue(term.isNotBlank())
                    assertTrue("$code / $term", LocalLanguageNames.matches(text, term))
                }
            }
        }
    }
}
