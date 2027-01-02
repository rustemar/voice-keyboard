package com.tyraen.voicekeyboard.feature.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickCorrectionAlternativesTest {
    private fun alternatives(code: String, key: String, uppercase: Boolean = false) =
        QuickCorrectionAlternatives.forKey(QuickCorrectionLayouts.resolve(code)!!, key, uppercase)

    @Test fun `Russian alternatives correspond to the held key and respect shift`() {
        assertEquals(listOf("ё"), alternatives("ru", "е"))
        assertEquals(listOf("Ё"), alternatives("ru", "е", true))
        assertEquals(listOf("ъ"), alternatives("ru", "ь"))
        assertEquals(listOf("Ъ"), alternatives("ru", "ь", true))
        assertTrue(alternatives("ru", "ф").isEmpty())
    }

    @Test fun `Dutch long presses produce plain ij and both cases of accented vowels`() {
        assertEquals(listOf("ij", "ï", "í", "î"), alternatives("nl", "i"))
        assertEquals(listOf("IJ", "Ï", "Í", "Î"), alternatives("nl", "i", true))
        assertEquals(listOf("é", "ë", "è", "ê"), alternatives("nl", "e"))
        assertEquals(listOf("É", "Ë", "È", "Ê"), alternatives("nl", "e", true))
        assertEquals(listOf("ü", "ú", "ù", "û"), alternatives("nl", "u"))
    }

    @Test fun `Czech long presses cover the accent palette in both cases`() {
        val cs = QuickCorrectionLayouts.resolve("cs")!!
        val accents = "áčďéěíňóřšťúůýž"
        assertEquals(accents.toSet(), cs.extraCharacters.joinToString("").toSet())
        val keys = cs.rows.flatten()
        for (shift in listOf(false, true)) {
            val expected = if (shift) accents.uppercase() else accents
            val held = keys.flatMap { alternatives("cs", it, shift) }
            assertEquals(expected.toSet(), held.joinToString("").toSet())
        }
        assertEquals(listOf("ě", "é"), alternatives("cs", "e"))
        assertEquals(listOf("Ů", "Ú"), alternatives("cs", "u", true))
        assertEquals(listOf("ř"), alternatives("cs", "r"))
    }

    @Test fun `French and other Latin alternatives are grouped by letter`() {
        assertEquals(listOf("é", "è", "ê", "ë"), alternatives("fr", "e"))
        assertEquals(listOf("É", "È", "Ê", "Ë"), alternatives("fr", "e", true))
        assertEquals(listOf("ç"), alternatives("fr", "c"))
        assertEquals(listOf("ź", "ż"), alternatives("pl", "z"))
        assertEquals(listOf("ẞ"), alternatives("de", "s", true))
        assertEquals(listOf("Î"), alternatives("tr", "i", true))
    }

    @Test fun `non Latin alternatives preserve multi character letters and vowel signs`() {
        assertEquals(listOf("ά"), alternatives("el", "α"))
        assertEquals(listOf("ि"), alternatives("hi", "इ"))
        assertEquals(listOf("ड़"), alternatives("hi", "ड"))
        assertEquals("◌ि", QuickCorrectionLayouts.label(alternatives("hi", "इ").single()))
        assertEquals(listOf("أ", "إ", "آ"), alternatives("ar", "ا"))
        assertEquals(listOf("آ", "أ", "إ"), alternatives("fa", "ا"))
        assertEquals(listOf("ئ", "ي"), alternatives("fa", "ی"))
    }

    @Test fun `every layout has alternatives for keys it actually displays`() {
        for (layout in QuickCorrectionLayouts.all) {
            val keys = layout.rows.flatten()
            assertTrue(layout.code, keys.any { QuickCorrectionAlternatives.forKey(layout, it, false).isNotEmpty() })
            for (key in keys) {
                val variants = QuickCorrectionAlternatives.forKey(layout, key, false)
                assertEquals("${layout.code}:$key", variants.distinct(), variants)
                assertTrue("${layout.code}:$key", variants.none { it.isEmpty() || it == key })
            }
        }
    }
}
