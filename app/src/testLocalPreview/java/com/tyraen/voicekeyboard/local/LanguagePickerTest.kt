package com.tyraen.voicekeyboard.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
