package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.feature.audio.PcmCaptureFile
import com.tyraen.voicekeyboard.feature.audio.PcmUploadSource
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile
import java.nio.FloatBuffer
import java.nio.ShortBuffer

class GigaSegmentsTest {
    @get:Rule val folder = TemporaryFolder()
    private val rate = 16_000

    @Test fun stableCutIsIndependentOfLaterSamplesEvenNearTheOneSecondTail() {
        val x = ShortArray(24 * rate) { 1234 }
        x.fill(0, 23 * rate + rate / 2)
        val signal = ShortBuffer.wrap(x)
        val cut = GigaAmEngine.splitAt(signal, GigaSegments.STABLE)
        assertTrue(GigaAmEngine.splitAt(signal, 24 * rate + 1) < cut)
        for (total in listOf(25 * rate, 25 * rate + 1, 26 * rate, 60 * rate, 600 * rate)) {
            assertEquals(cut, GigaAmEngine.splitAt(signal, total))
        }
    }

    /** Compare every float, including boundaries, tail padding and a silent middle phrase. */
    @Test fun incrementalReaderUsesExactlyTheOfflineFramesAndPublishesOneText() {
        val audio = ShortArray(rate * 70 + 237) { (it * 127 + 319).toShort() }
        audio.fill(0, rate * 18, rate * 19)
        audio.fill(0, rate * 38, rate * 39)
        val spool = PcmCaptureFile(folder.newFile())
        val early = mutableListOf<GigaSegments.Piece>()
        val frames = mutableListOf<FloatArray>()
        fun decode(samples: FloatBuffer): String {
            frames += FloatArray(samples.remaining()).also { samples.get(it) }
            return if (frames.size == 2) "   " else "  part ${frames.size}.  "
        }
        var written = 0
        var offset = 0
        for (total in listOf(24 * rate, rate * 25, rate * 45, rate * 68, audio.size)) {
            assertTrue(spool.append(audio.copyOfRange(written, total), total - written))
            written = total
            if (total - offset >= GigaSegments.STABLE) {
                early += GigaSegments.next(spool.file, offset, written, ::decode)
                offset = early.last().end
            }
        }
        assertEquals(3, early.size)
        val file = checkNotNull(spool.finish(0))
        val moved = folder.newFolder().resolve("parked.wav")
        assertTrue(file.renameTo(moved))
        val source = PcmUploadSource.read(moved)
        assertEquals("part 1. part 3. part 4.", GigaSegments.finish(source, early, {}, decode = ::decode))
        assertEquals(4, frames.size)
        var index = 0
        val ordinary = GigaSegments.finish(source, emptyList(), {}) { actual ->
            val expected = frames[index++]
            assertArrayEquals(expected, FloatArray(actual.remaining()).also { actual.get(it) }, 0f)
            if (index == 2) "" else "part $index."
        }
        assertEquals("part 1. part 3. part 4.", ordinary)
        assertEquals(audio.size, frames.sumOf { it.size })
        var pos = 0
        for (frame in frames) for (value in frame) {
            if (value != audio[pos++] / 32768f) fail("Incorrect sample at $pos")
        }
    }

    @Test fun changedSourceOrDifferentCutCannotReuseCachedWords() {
        val samples = ShortArray(29 * rate) { 428 }
        val spool = PcmCaptureFile(folder.newFile())
        spool.append(samples, samples.size)
        val piece = GigaSegments.next(spool.file, 0, samples.size) { "wrong" }
        val source = PcmUploadSource.read(checkNotNull(spool.finish(0)))
        val wrongCut = GigaSegments.Piece(0, piece.end + 1, piece.digest, "wrong")
        assertEquals("new new", GigaSegments.finish(source, listOf(wrongCut), {}) { "new" })
        RandomAccessFile(source.file, "rw").use { it.seek(44L); it.writeByte(0) }
        assertEquals("new new", GigaSegments.finish(source, listOf(piece), {}) { "new" })
    }

    @Test fun nanoJoinsByScriptEvenWhenTheLanguageShortcutDoesNotMatchTheSpokenLanguage() {
        val audio = ShortArray(26 * rate)
        val spool = PcmCaptureFile(folder.newFile())
        spool.append(audio, audio.size)
        val source = PcmUploadSource.read(checkNotNull(spool.finish(0)))
        fun join(a: String, b: String, nano: Boolean = true): String {
            val first = GigaSegments.next(source.file, 0, audio.size) { a }
            return GigaSegments.finish(source, listOf(first), {}, nano) { b }
        }
        assertEquals("大家好。pH值", join("大家好。", "pH值"))
        assertEquals("你好世界", join("你好", "世界"))
        assertEquals("おはようございます。", join("おはよう", "ございます。"))
        assertEquals("안녕 세상", join("안녕", "세상"))
        assertEquals("Hello. World!", join("Hello.", "World!"))
        assertEquals("你好 世界", join("你好", "世界", nano = false))
    }

    @Test fun shortPcmIsDecodedOnceWithOriginalZeroPadding() {
        val spool = PcmCaptureFile(folder.newFile())
        val audio = ShortArray(rate / 3) { Short.MIN_VALUE }
        spool.append(audio, audio.size)
        val source = PcmUploadSource.read(checkNotNull(spool.finish(0)))
        var calls = 0
        GigaSegments.finish(source, emptyList(), {}) {
            calls++
            assertEquals(rate, it.remaining())
            assertEquals(-1f, it[audio.lastIndex], 0f)
            assertEquals(0f, it[audio.size], 0f)
            "ok"
        }
        assertEquals(1, calls)
        GigaSegments.finish(source, emptyList(), {}, nano = true) {
            calls++
            assertEquals(audio.size, it.remaining())
            assertEquals(-1f, it[audio.lastIndex], 0f)
            "ok"
        }
        assertEquals(2, calls)
    }
}
