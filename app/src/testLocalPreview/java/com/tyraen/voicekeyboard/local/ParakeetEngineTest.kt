package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.local.ParakeetTdt.BLANK
import okio.ByteString.Companion.toByteString
import org.junit.Assert.*
import org.junit.Test

class ParakeetEngineTest {
    @Test fun featureExtractorIsThe128ChannelOnnxAsrExport() {
        val path = "/parakeet_v3.onnx"
        val bytes = checkNotNull(ParakeetEngine::class.java.getResourceAsStream(path)).use { it.readBytes() }
        assertEquals(138_778, bytes.size)
        assertEquals("52a876971ab68a567d3654ae5790234601146ca2808381204e00fdc5b99a3c07",
            bytes.toByteString().sha256().hex())
    }

    @Test fun labelsAndDurationsHaveIndependentScoresAndBlanksDoNotAdvanceThePredictor() {
        val labels = listOf(1, 2, BLANK, 3, BLANK)
        val skips = listOf(0, 2, 4, 1, 0)
        val frames = mutableListOf<Int>()
        val predictions = mutableListOf<Int>()
        val text = ParakeetTdt.decode(8, listOf("", "М", "ир", "!"), { predictions.add(it) }) { time, scores ->
            val i = frames.size
            frames.add(time)
            scores.fill(-10f)
            scores[labels[i]] = -1f
            scores[BLANK + 1 + skips[i]] = 10f
        }
        assertEquals("Мир!", text)
        assertEquals(listOf(0, 0, 2, 6, 7), frames)
        assertEquals(listOf(BLANK, 1, 2, 3), predictions)
    }

    @Test fun repeatedZeroDurationLabelsCannotStallTheDecoder() {
        var calls = 0
        val text = ParakeetTdt.decode(2, listOf("x"), {}) { time, scores ->
            assertTrue(++calls <= 20)
            assertEquals((calls - 1) / 10, time)
            scores[0] = 1f
            scores[BLANK + 1] = 1f
        }
        assertEquals("x".repeat(20), text)
    }

    @Test fun tokenTablePreservesSpacesAndPunctuationAndSuppressesMetadata() {
        assertEquals(" Привет", ParakeetTdt.piece("▁Привет 400", 400))
        assertEquals("?", ParakeetTdt.piece("? 401", 401))
        assertEquals("", ParakeetTdt.piece("<|uk|> 43", 43))
        assertEquals("", ParakeetTdt.piece("<unk> 0", 0))
        assertEquals("", ParakeetTdt.piece("<blk> 8192", BLANK))
        assertThrows(IllegalStateException::class.java) { ParakeetTdt.piece("wrong 1", 2) }
        assertThrows(IllegalStateException::class.java) { ParakeetTdt.piece("wrong 8192", BLANK) }
    }
}
