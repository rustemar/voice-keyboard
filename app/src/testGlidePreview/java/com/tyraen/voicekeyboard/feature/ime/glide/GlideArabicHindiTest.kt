package com.tyraen.voicekeyboard.feature.ime.glide

import com.tyraen.voicekeyboard.feature.ime.QuickCorrectionLayouts
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GlideArabicHindiTest {
    @Test fun persian() {
        val keyboard = Keyboard("fa", 75_000)
        for (word in listOf("سلام", "خوبی", "فارسی", "پیام", "دوست", "ایران", "کتاب", "چطور", "ممنون")) {
            keyboard.expect(word, word)
        }
        keyboard.expect("میروم", "می‌روم")
        keyboard.expect("میکنم", "می‌کنم")
    }

    @Test fun arabic() {
        val keyboard = Keyboard("ar", 75_000)
        keyboard.expect("لا", "لا")
        keyboard.expect("هذا", "هذا")
        keyboard.expect("اهلا", "أهلا")
        keyboard.expect("الى", "إلى")
        keyboard.expect("الان", "الآن")
        for (word in listOf("مرحبا", "شكرا", "رسالة", "صباح", "الخير", "رائع", "سؤال", "شيء")) {
            keyboard.expect(word, word)
        }
        // Both words start on alef, reverse on seen and end on meem, all on the same row.
        val alternatives = keyboard.choices("السلام")
        assertTrue(alternatives.toString(), alternatives.containsAll(listOf("اسم", "السلام")))
    }

    @Test fun hindi() {
        val keyboard = Keyboard("hi", 54_000)
        for (word in listOf("नमस्ते", "दुनिया", "आप", "कैसे", "हैं", "हूँ", "हिंदी", "हिन्दी",
            "धन्यवाद", "फ़ोन", "आवाज़", "क्या", "पढ़ाई", "किताब", "शुभकामनाएँ")) {
            keyboard.expect(word, word)
        }
    }

    private class Keyboard(code: String, expectedCount: Int) {
        private val layout = GlideSpelling.layoutFor(QuickCorrectionLayouts.resolve(code)!!)
        private val decoder: GlideDecoder

        init {
            val spelling = GlideSpelling(layout)
            val words = HashSet<String>()
            decoder = File("src/glidePreview/assets/glide/$code.tsv").useLines { lines ->
                GlideDecoder(layout, lines.onEach { row ->
                    val word = row.substringBefore('\t')
                    assertTrue(word, words.add(word))
                    assertTrue(word, row.substringAfter('\t').toInt() > 0)
                    assertNotNull(word, spelling.encode(word))
                })
            }
            assertEquals(expectedCount, words.size)
        }

        // Build the test gesture from visible keys independently of the dictionary encoder.
        private val centers = layout.rows.flatMapIndexed { y, row ->
            val inset = (layout.rows.first().size - row.size) * .5f
            row.mapIndexed { x, key -> key.single() to GlidePoint(inset + x, y.toFloat()) }
        }.toMap()

        fun choices(keys: String) = decoder.decode(keys.map(centers::getValue))

        fun expect(keys: String, word: String) {
            val result = choices(keys)
            assertEquals("$keys → $result", word, result.firstOrNull())
        }
    }
}
