package com.tyraen.voicekeyboard.feature.ime.glide

import com.tyraen.voicekeyboard.feature.ime.QuickCorrectionLayout
import com.tyraen.voicekeyboard.feature.ime.QuickCorrectionLayouts
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class GlideSpellingTest {
    private fun layout(code: String) = GlideSpelling.layoutFor(QuickCorrectionLayouts.resolve(code)!!)

    private fun path(layout: QuickCorrectionLayout, word: String): String {
        val keys = layout.rows.flatten()
        val path = requireNotNull(GlideSpelling(layout).encode(word)) { word }
        return path.joinToString("") { keys[it.toInt()] }
    }

    @Test fun persianPathsSkipHalfSpacesAndUseTheBaseLetterForHeldKeys() {
        val fa = layout("fa")
        assertEquals("میروم", path(fa, "می‌روم"))
        assertEquals("اب", path(fa, "آب"))
        assertEquals("مسیول", path(fa, "مسئول"))
        assertEquals("سوال", path(fa, "سؤال"))
        assertNull(GlideSpelling(fa).encode("كتاب"))
        assertNull(GlideSpelling(layout("en")).encode("a\u200Cb"))
    }

    @Test fun previewLayoutsAreIndependentAndHaveOneUnambiguousCharacterPerKey() {
        for (code in listOf("hi", "ar", "fa")) {
            val variant = layout(code)
            val keys = variant.rows.flatten()
            assertTrue(keys.all { it.length == 1 })
            assertEquals(keys.size, keys.distinct().size)
            assertTrue(variant.extraCharacters.none { it in keys })
            assertEquals(variant, GlideSpelling.layoutFor(variant))
        }
        assertTrue("لا" in QuickCorrectionLayouts.resolve("ar")!!.rows.flatten())
        assertEquals(4, QuickCorrectionLayouts.resolve("hi")!!.rows.size)
        for (base in QuickCorrectionLayouts.all.filterNot { it.code in listOf("ar", "hi") }) {
            assertSame(base, GlideSpelling.layoutFor(base))
        }
    }

    @Test fun arabicFollowsLogicalOrderIncludingTwoDistinctKeysForLamAlef() {
        val ar = layout("ar")
        assertArrayEquals(byteArrayOf(16, 17), GlideSpelling(ar).encode("لا"))
        assertTrue("لا" in ar.extraCharacters)
        assertEquals("هذا", path(ar, "هذا"))
        assertEquals("السلام", path(ar, "السلام"))
        assertEquals("الان", path(ar, "الآن"))
        assertEquals("الى", path(ar, "إلى"))
        assertEquals("اهلا", path(ar, "أهلا"))
        for (word in listOf("سؤال", "شيء", "رسالة", "صديق", "رائع", "مرحبا")) {
            assertEquals(word, path(ar, word))
        }
    }

    @Test fun hindiKeepsDependentVowelsConjunctsAndNasalSignsOnTheKeys() {
        val hi = layout("hi")
        assertEquals(List(5) { 12 }, hi.rows.map { it.size })
        // कि is stored and typed as KA followed by the i-matra, despite its visual order.
        assertArrayEquals(byteArrayOf(24, 14), GlideSpelling(hi).encode("कि"))
        for (word in listOf("किताब", "नमस्ते", "हिन्दी", "हिंदी", "मैं", "हूँ", "बड़ा", "ऑफिस", "फ़ोन", "कॉफी")) {
            assertEquals(word, path(hi, word))
        }
        assertEquals("आजकल", path(hi, "आज-कल"))
    }

    @Test fun qwertyAlsoAcceptsRomanizedChineseAndKeepsExistingRussianAliases() {
        val en = layout("en")
        val zh = en.copy(code = "zh")
        assertEquals("nihao", path(zh, "nihao"))
        assertNull(GlideSpelling(zh).encode("你好"))
        assertEquals("dont", path(en, "don't"))
        assertEquals("helo", path(en, "hello"))
        assertEquals("обьем", path(layout("ru"), "объём"))
    }

    @Test fun unknownCharactersAndPathsWithFewerThanTwoKeysAreRejected() {
        val ar = GlideSpelling(layout("ar"))
        for (word in listOf("", "لل", "أآ", "في!", "مرحبا world")) assertNull(word, ar.encode(word))
        assertNull(GlideSpelling(layout("hi")).encode("aनमस्ते"))
    }
}
