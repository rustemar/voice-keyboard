package com.tyraen.voicekeyboard.feature.ime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickCorrectionLayoutsTest {
    private fun characters(code: String): String = QuickCorrectionLayouts.resolve(code)!!.let {
        it.rows.flatten().joinToString("") + it.extraCharacters.joinToString("")
    }

    @Test fun `Dutch QWERTY follows regional dictation choices and keeps saved layouts`() {
        val nl = QuickCorrectionLayouts.initial(null, "nl")
        assertEquals("nl", nl.code)
        assertEquals("qwertyuiop", nl.rows.first().joinToString(""))
        assertEquals("zxcvbnm", nl.rows.last().joinToString(""))
        val ordered = QuickCorrectionLayouts.orderedForDictation(listOf("nl-NL", "nl_BE", "cs"))
        assertEquals(listOf("nl", "cs"), ordered.take(2).map { it.code })
        assertEquals("cs", QuickCorrectionLayouts.initial("cs", "nl").code)
        for (c in "áàäâçéëèêïíîóöòôüúùû’") assertTrue("Dutch $c", c in characters("nl"))
    }

    @Test fun `Czech uses QWERTZ for local and regional choices without replacing a saved layout`() {
        val cs = QuickCorrectionLayouts.initial(null, "cs")
        assertEquals("cs", cs.code)
        assertEquals("qwertzuiop", cs.rows.first().joinToString(""))
        assertEquals("yxcvbnm", cs.rows.last().joinToString(""))
        assertEquals(cs, QuickCorrectionLayouts.orderedForDictation(listOf("cs_CZ", "en")).first())
        assertEquals("en", QuickCorrectionLayouts.initial("en", "cs").code)
    }

    @Test fun `Persian letters use Persian yeh and kaf and have no uppercase`() {
        val fa = QuickCorrectionLayouts.initial(null, "fa")
        val letters = fa.rows.flatten().joinToString("")
        assertEquals("فارسی", fa.nativeName)
        assertFalse(fa.hasCase)
        assertEquals("ابپتثجچحخدذرزژسشصضطظعغفقکگلمنوهی".toSet(), letters.toSet())
        assertEquals(32, letters.length)
        assertTrue(fa.extraCharacters.containsAll(QuickCorrectionLayouts.persianDigits))
        for (c in "آأؤئء؟،؛٫") assertTrue("$c", c in fa.extraCharacters.joinToString(""))
        assertEquals("en", QuickCorrectionLayouts.initial("en", "fa").code)
    }

    @Test fun `initial language follows the interface only until user chooses a layout`() {
        assertEquals("fr", QuickCorrectionLayouts.initial(null, "fr").code)
        assertEquals("ru", QuickCorrectionLayouts.initial("ru", "fr").code)
        assertEquals("en", QuickCorrectionLayouts.initial(null, "ja").code)
        assertEquals("de", QuickCorrectionLayouts.initial("unavailable", "de").code)
    }

    @Test fun `unsupported language engines are not presented as available layouts`() {
        val codes = QuickCorrectionLayouts.all.map { it.code }
        assertEquals(17, codes.size)
        assertEquals(codes.size, codes.distinct().size)
        for (unsupported in listOf("zh", "ja", "ko")) assertFalse(codes.contains(unsupported))
    }

    @Test fun `dictation languages appear first in configured order while other layouts remain available`() {
        val ordered = QuickCorrectionLayouts.orderedForDictation(listOf("ru", "ja", "en", "ru", "de"))
            .map { it.code }
        val all = QuickCorrectionLayouts.all.map { it.code }
        assertEquals(listOf("ru", "en", "de"), ordered.take(3))
        assertEquals(all.filterNot { it in listOf("ru", "en", "de") }, ordered.drop(3))
        assertEquals(all.size, ordered.size)
    }

    @Test fun `empty or unsupported dictation languages keep the default layout order`() {
        assertEquals(QuickCorrectionLayouts.all, QuickCorrectionLayouts.orderedForDictation(emptyList()))
        assertEquals(QuickCorrectionLayouts.all, QuickCorrectionLayouts.orderedForDictation(listOf("ja", "zh")))
    }

    @Test fun `French and German layouts include letters needed for ordinary corrections`() {
        for (letter in "éèêëàâçîïôœùûüÿ") assertTrue("French $letter", letter in characters("fr"))
        for (letter in "äöüß") assertTrue("German $letter", letter in characters("de"))
        assertEquals("azertyuiop", QuickCorrectionLayouts.resolve("fr")!!.rows.first().joinToString(""))
        assertEquals("qwertz", QuickCorrectionLayouts.resolve("de")!!.rows.first().take(6).joinToString(""))
    }

    @Test fun `non-Latin layouts cover their basic alphabets`() {
        for (letter in "абвгдеёжзийклмнопрстуфхцчшщъыьэюя") assertTrue("Russian $letter", letter in characters("ru"))
        for (letter in "абвгдеёжзійклмнопрстуўфхцчшыьэюя") assertTrue("Belarusian $letter", letter in characters("be"))
        for (letter in "αβγδεζηθικλμνξοπρστυφχψως") assertTrue("Greek $letter", letter in characters("el"))
        for (letter in "ابتثجحخدذرزسشصضطظعغفقكلمنهوي") assertTrue("Arabic $letter", letter in characters("ar"))
    }

    @Test fun `Hindi offers consonants vowels vowel signs and virama for direct editing`() {
        for (letter in "अआइईउऊऋएऐओऔकखगघङचछजझञटठडढणतथदधनपफबभमयरलवशषसहािीुूृेैोौंःँ़्") {
            assertTrue("Hindi $letter", letter in characters("hi"))
        }
        assertEquals("◌ि", QuickCorrectionLayouts.label("ि"))
        assertEquals("◌्", QuickCorrectionLayouts.label("्"))
    }

    @Test fun `case conversion respects layout locale and may expand a character`() {
        val turkish = QuickCorrectionLayouts.resolve("tr")!!
        assertEquals("İ", turkish.letter("i", true))
        assertEquals("I", turkish.letter("ı", true))
        assertEquals("SS", QuickCorrectionLayouts.resolve("de")!!.letter("ß", true))
        assertEquals("क", QuickCorrectionLayouts.resolve("hi")!!.letter("क", true))
        assertEquals("i", turkish.letter("i", false))
    }

    @Test fun `each available layout has usable rows and symbol entry stays language independent`() {
        for (layout in QuickCorrectionLayouts.all) {
            assertTrue(layout.nativeName.isNotBlank())
            assertTrue(layout.rows.isNotEmpty())
            assertTrue(layout.rows.all { row -> row.isNotEmpty() && row.none { it.isBlank() } })
            assertNotNull(QuickCorrectionLayouts.resolve(layout.code))
        }
        val symbols = QuickCorrectionLayouts.symbols.flatten()
        for (digit in "0123456789") assertTrue(symbols.contains(digit.toString()))
        for (symbol in listOf("@", "#", "$", "€", "\\", "/", "\"", "'")) assertTrue(symbols.contains(symbol))
    }
}
