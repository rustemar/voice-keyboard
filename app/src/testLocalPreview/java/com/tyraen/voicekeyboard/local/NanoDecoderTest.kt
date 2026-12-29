package com.tyraen.voicekeyboard.local

import java.nio.FloatBuffer
import org.junit.Assert.*
import org.junit.Test

class NanoDecoderTest {
    private val lines = listOf(
        "<unk>", "<|endoftext|>", "<|startoftranscript|>", "<|pnc|>", "<|startofcontext|>",
        "<|unklang|>", "<|verbatim|>", "<|en|>", "▁", "▁Hello", "<0xE2>", "<0x82>", "<0xAC>"
    ).mapIndexed { i, piece -> "$piece $i" }

    @Test fun verbatimPromptUsesAutoDetectionAndKeepsControlTokensOutOfText() {
        val vocab = NanoVocabulary(lines)
        assertArrayEquals(longArrayOf(8, 4, 2, 3, 6, 5), vocab.prompt)
        assertEquals(1, vocab.end)
        assertTrue(vocab.pieces.take(8).all { it.isEmpty() })
        assertEquals(" Hello€", vocab.pieces.drop(9).reduce { bytes, next -> bytes + next }.toString(Charsets.UTF_8))
        assertThrows(IllegalStateException::class.java) { NanoVocabulary(lines.drop(1)) }
    }

    @Test fun greedySelectionUsesOnlyTheLastDistributionIncludingNegativeScores() {
        val vocab = NanoVocabulary(lines)
        val scores = FloatBuffer.wrap(FloatArray(lines.size * 6) { -8f })
        scores.put(3, 4f)
        scores.put(5 * lines.size + 9, -1f)
        assertEquals(9, vocab.lastToken(scores))
        scores.put(5 * lines.size + 1, 0f)
        assertEquals(vocab.end, vocab.lastToken(scores))
        assertThrows(IllegalStateException::class.java) { vocab.lastToken(FloatBuffer.allocate(1)) }
    }

    @Test fun digitalSilenceCannotProduceWordsAndOneQuietSampleStillReachesTheModel() {
        val samples = FloatBuffer.allocate(16_000 * 24)
        samples.put(0, 0.1f)
        samples.position(1)
        assertFalse(NanoDecoder.hasSignal(samples))
        samples.put(samples.limit() - 1, -1f / 32768)
        assertTrue(NanoDecoder.hasSignal(samples))
        assertEquals(1, samples.position())
    }

    @Test fun onePinnedDownloadServesOnlyTheSupportedKeyboardLanguages() {
        val nano = LocalModels.all.single { it.engine == Engine.NANO }
        assertEquals(488_855_649L, nano.size)
        assertEquals(setOf("vocab.txt", "config.json", "encoder-model.int8.onnx", "decoder-model.int8.onnx"),
            nano.files.map { it.filename }.toSet())
        for (file in nano.files) {
            assertEquals("https://huggingface.co/istupakov/cohere-transcribe-2.0-nano-onnx/resolve/" +
                "6ce832f4e483165db459b89e41fddb5fa764778f/" + file.filename, nano.url(file))
        }
        val supported = "en de es fr it pl pt el ja ko zh ar nl vi".split(' ')
        assertEquals(supported, LanguagePlan.languages(nano))
        for (code in LanguagePlan.codes) {
            assertEquals(code in supported, nano in LanguagePlan.choices(code))
            assertEquals(code in supported, LanguagePlan.supportsShortcut(nano, code))
        }
        assertEquals("pl", LanguagePlan.benchmarkCode(nano))
        assertTrue(nano.engine.largeEncoder)
        assertEquals(setOf(Engine.NANO, Engine.GIGA), Engine.entries.filter { it.supportsEarly }.toSet())
        assertSame(nano, LocalGuide.suggested("de", null, nano) { it == nano })
        val remembered = LanguagePlan.shortcuts(nano, "pl", "auto") { if (it == "ar") nano else null }
        assertEquals(setOf("pl", "ar"), remembered.map { it.code }.toSet())
        assertEquals("pl", remembered.single { it.active }.code)
    }
}
