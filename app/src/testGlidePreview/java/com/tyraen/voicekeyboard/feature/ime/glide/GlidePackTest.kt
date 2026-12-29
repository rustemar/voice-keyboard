package com.tyraen.voicekeyboard.feature.ime.glide

import java.io.File
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class GlidePackTest {
    private val source = File("src/glidePreview/assets/glide")
    private val packed = File(System.getProperty("glide.packed") ?: "build/generated/previewSpeechAssets/glide")

    @Test fun dictionariesKeepTheirOrderSpellingsAndCounts() {
        for (code in listOf("en", "ru", "ar", "fa", "hi", "zh", "en-pairs", "ru-pairs")) {
            val text = GlidePack.read(File(packed, "$code.gld").inputStream()).use { it.readText() }
            assertArrayEquals(code, File(source, "$code.tsv").readBytes(), text.toByteArray())
        }
    }

    @Test fun rejectTruncatedAsset() {
        val raw = File(packed, "ru-pairs.gld").readBytes()
        assertThrows(IOException::class.java) {
            GlidePack.read(raw.copyOf(raw.size - 1).inputStream()).close()
        }
    }
}
