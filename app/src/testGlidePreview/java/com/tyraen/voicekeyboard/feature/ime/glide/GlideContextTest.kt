package com.tyraen.voicekeyboard.feature.ime.glide

import com.tyraen.voicekeyboard.feature.ime.QuickCorrectionLayouts
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class GlideContextTest {
    private fun pairs(code: String) = File("src/glidePreview/assets/glide/$code-pairs.tsv")
        .useLines { GlidePairs(it) }

    @Test fun previousWordOnlyChangesTheRanking() {
        val en = pairs("en")
        assertTrue(en["about"]!!.containsKey("you"))
        assertTrue(pairs("ru")["об"]!!.containsKey("этом"))
        val decoder = File("src/glidePreview/assets/glide/en.tsv").useLines {
            GlideDecoder(GlideLayouts.resolve("en")!!, it, en)
        }
        // Apostrophes do not have a key, so these two paths coincide.
        val its = listOf(GlidePoint(7f, 0f), GlidePoint(4f, 0f), GlidePoint(1.5f, 1f))
        assertEquals("it's", decoder.decode(its).first())
        val choices = decoder.decode(its, "of")
        assertEquals("its", choices.first())
        assertTrue("it's" in choices)
        assertEquals("it's", decoder.decode(its).first())
    }

    @Test fun tappedRussianWordsCanHelpWithoutForcingACompletion() {
        val ru = pairs("ru")
        val layout = GlideLayouts.resolve("ru")!!
        val decoder = File("src/glidePreview/assets/glide/ru.tsv").useLines {
            GlideDecoder(layout, it, ru)
        }
        val previous = GlidePairs.previous("В ")
        assertEquals("в", previous)
        assertTrue(ru[previous]!!.containsKey("том"))
        // The middle turn falls closer to г than о. Keep the geometric alternative.
        val trace = listOf(GlidePoint(6f, 2f), GlidePoint(6f, .3f), GlidePoint(4f, 2f))
        val choices = decoder.decode(trace, previous)
        assertEquals(choices.toString(), "том", choices.first())
        assertTrue(choices.toString(), "тгм" in choices)

        val keys = layout.rows.flatMapIndexed { y, row ->
            val inset = (layout.rows.first().size - row.size) * .5f
            row.mapIndexed { x, key -> key.single() to GlidePoint(inset + x, y.toFloat()) }
        }.toMap()
        fun checkPair(before: String, word: String) {
            val result = decoder.decode(word.map { keys.getValue(it) }, before)
            assertEquals("$before $word → $result", word, result.firstOrNull())
        }
        checkPair("в", "тон")
        checkPair("можно", "вести")
        checkPair("нужно", "вести")
        checkPair("том", "числе")
        checkPair("с", "прописной")
        checkPair("с", "порочной")
        checkPair("прописной", "буквы")
        checkPair("с", "заглавной")
        checkPair("со", "строчной")
        checkPair("прям", "полностью")
        checkPair("прям", "проглотить")
        checkPair("полностью", "уйти")
        checkPair("полностью", "увидим")
    }

    @Test fun noisyTraceWithIdenticalRussianSpellingsRespectsPairEvidence() {
        val ru = GlideLayouts.resolve("ru")!!
        val decoder = GlideDecoder(ru, sequenceOf("не\t4334804", "нее\t51307", "неё\t39900"),
            GlidePairs(sequenceOf("на\tнеё\t7")))
        // The finger lands half a key below both letters. All three words use н → е.
        val points = listOf(GlidePoint(5f, .5f), GlidePoint(4f, .5f))
        assertEquals("не", decoder.decode(points).first())
        val choices = decoder.decode(points, "на")
        assertEquals("неё", choices.first())
        assertTrue("не" in choices)
    }

    @Test fun stopAtSentenceAndLineBoundaries() {
        assertNull(GlidePairs.previous(null))
        assertNull(GlidePairs.previous("  "))
        assertNull(GlidePairs.previous("about? "))
        assertNull(GlidePairs.previous("about\n"))
        assertEquals("об", GlidePairs.previous("что думаешь ОБ "))
        assertEquals("about", GlidePairs.previous("how about"))
        assertEquals("don't", GlidePairs.previous("Don’t "))
    }

    @Test fun variantsAreAvailableOnlyInThePreviewList() {
        val layouts = GlideLayouts.ordered(listOf("ru", "en", "de"))
        assertEquals(listOf("ru", "en", "hi", "ar", "fa", "zh"), layouts.take(6).map { it.code })
        val expected = QuickCorrectionLayouts.all.map { it.code } + "zh"
        assertEquals(expected.sorted(), layouts.map { it.code }.sorted())
        assertFalse(GlideLayouts.supports("cs"))
        assertFalse(GlideLayouts.supports("nl"))
        assertEquals("中文拼音 · Pinyin", GlideLayouts.resolve("zh")!!.nativeName)
        assertEquals(5, GlideLayouts.resolve("hi")!!.rows.size)
        assertNull(GlideLayouts.resolve("ja"))
    }

    @Test fun configuredPinyinKeepsItsPlaceInThePickerAndSpaceCycle() {
        val pair = listOf("en", "zh")
        assertSame(GlideLayouts.pinyin, GlideLayouts.nextForDictation("en", pair))
        assertEquals("en", GlideLayouts.nextForDictation("zh", pair)?.code)
        assertNull(QuickCorrectionLayouts.nextForDictation("en", pair))

        val codes = listOf("zh", "ja", "de", "zh", "ru", "en")
        val layouts = GlideLayouts.ordered(codes)
        assertEquals(listOf("zh", "ru", "en", "hi", "ar", "fa", "de"), layouts.take(7).map { it.code })
        assertEquals(1, layouts.count { it.code == "zh" })
        assertEquals("de", GlideLayouts.nextForDictation("zh", codes)?.code)
        assertEquals("ru", GlideLayouts.nextForDictation("de", codes)?.code)
        assertSame(GlideLayouts.pinyin, GlideLayouts.nextForDictation("en", codes))
        assertSame(GlideLayouts.pinyin, GlideLayouts.nextForDictation("ar", codes))
        assertNull(GlideLayouts.nextForDictation("en", listOf("zh", "zh", "ja")))
    }
}
