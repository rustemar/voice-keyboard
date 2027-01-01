package com.tyraen.voicekeyboard.feature.setup

import com.tyraen.voicekeyboard.core.config.UserPreferences
import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationLanguagesTest {
    @Test fun `picker pins saved codes and interface language without duplicating catalog entries`() {
        val choices = DictationLanguages.choices(listOf("en", "yue", "pt-br"), "ru")
        assertEquals(listOf("en", "yue", "pt-br", "ru"), choices.take(4))
        assertEquals(choices.distinct(), choices)
        assertTrue(choices.containsAll(TranscriptionLocale.entries.map { it.code }))
        assertTrue(choices.containsAll(listOf("sv", "uk")))
        assertEquals("Nederlands", DictationLanguages.name("nl"))
        assertEquals("Русский", DictationLanguages.name("ru"))
        assertEquals("pt-br", DictationLanguages.name("pt-br"))
    }

    @Test fun `taps preserve legacy order and custom codes and append in tap order`() {
        val legacy = "FR; yue, en"
        assertEquals(legacy, DictationLanguages.edit(legacy, "En", true))
        val first = DictationLanguages.edit(legacy, "ru", true)
        val second = DictationLanguages.edit(first, "de", true)
        assertEquals("fr, yue, en, ru, de", second)
        val removed = DictationLanguages.edit(second, "en", false)
        assertEquals("fr, yue, ru, de", removed)
        assertEquals("fr, yue, ru, de, en, uk", DictationLanguages.edit(removed, "EN; uk RU", true))
    }

    @Test fun `keyboard keeps active code until removed then uses first or automatic detection`() {
        val saved = UserPreferences("", "", "", "ru, en, uk", "en", false, false, "")
        fun without(code: String, from: UserPreferences) =
            from.copy(languages = DictationLanguages.edit(from.languages, code, false))
        val two = without("uk", saved)
        assertEquals("en", two.effectiveLanguage)
        val one = without("en", two)
        assertEquals("ru", one.effectiveLanguage)
        val empty = without("ru", one)
        assertEquals("", empty.languages)
        assertEquals("", empty.effectiveLanguage)
    }
}
