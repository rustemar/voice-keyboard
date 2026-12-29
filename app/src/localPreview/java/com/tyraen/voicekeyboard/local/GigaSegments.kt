package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.feature.audio.PcmUploadSource
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.security.MessageDigest

/** The same PCM boundaries, conversion, decoder and text join run before and after Stop. */
internal object GigaSegments {
    private const val RATE = PcmUploadSource.SAMPLE_RATE
    const val LIMIT = 24 * RATE
    // At 25 s min(23.92 s, remaining - 1 s) is fixed. Appending more samples cannot move the cut.
    const val STABLE = LIMIT + RATE

    class Piece(val start: Int, val end: Int, val digest: ByteArray, val text: String)

    /** Only complete appends are eligible. The writer hasn't filled the WAV header yet. */
    fun next(file: File, offset: Int, available: Int, decode: (FloatBuffer) -> String): Piece {
        require(offset >= 0 && available - offset >= STABLE)
        val window = Window(LIMIT)
        RandomAccessFile(file, "r").use { input ->
            val count = window.read(input, offset, available - offset)
            return Piece(offset, offset + count, window.digest(count), decode(window.signal(count)).trim())
        }
    }

    /** Recheck each proposed piece against the finalized WAV, including after a queue rename. */
    fun finish(
        source: PcmUploadSource, ready: List<Piece>, checkActive: () -> Unit, nano: Boolean = false,
        decode: (FloatBuffer) -> String
    ): String {
        val total = source.sampleCount.toInt()
        val window = Window(total.coerceIn(RATE, LIMIT))
        val text = StringBuilder()
        RandomAccessFile(source.file, "r").use { input ->
            var offset = 0
            var index = 0
            while (offset < total) {
                checkActive()
                val count = window.read(input, offset, total - offset)
                val piece = ready.getOrNull(index++)
                val phrase = if (piece != null && piece.start == offset && piece.end == offset + count &&
                    piece.digest.contentEquals(window.digest(count))
                ) piece.text else decode(window.signal(count, padToSecond = !nano)).trim()
                if (phrase.isNotEmpty()) {
                    if (text.isNotEmpty() && (!nano || needsSpace(text, phrase))) text.append(' ')
                    text.append(phrase)
                }
                offset += count
            }
        }
        return text.toString()
    }

    // Nano detects the language itself, so the selected keyboard shortcut cannot decide spacing.
    private fun needsSpace(text: StringBuilder, phrase: String): Boolean {
        if (text.last() in "。、！？；，：「」『』" || phrase.first() in "。、！？；，：」』") return false
        fun unspaced(cp: Int) = Character.isIdeographic(cp) || cp in 0x3040..0x30ff // Hiragana and Katakana
        return !unspaced(text.codePointBefore(text.length)) || !unspaced(phrase.codePointAt(0))
    }

    private class Window(capacity: Int) {
        private val bytes = ByteArray(capacity * 2)
        private val pcm = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        private val floats by lazy {
            ByteBuffer.allocateDirect(capacity * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        }

        fun read(input: RandomAccessFile, offset: Int, remaining: Int): Int {
            input.seek(PcmUploadSource.HEADER_BYTES + offset * 2L)
            input.readFully(bytes, 0, minOf(remaining, LIMIT) * 2)
            return GigaAmEngine.splitAt(pcm, remaining)
        }

        fun digest(count: Int): ByteArray = MessageDigest.getInstance("SHA-256").apply {
            update(bytes, 0, count * 2)
        }.digest()

        fun signal(count: Int, padToSecond: Boolean = true): FloatBuffer {
            val result = floats
            result.clear()
            for (i in 0 until count) result.put(pcm[i] / 32768f)
            if (padToSecond) for (i in count until RATE) result.put(0f)
            result.flip()
            return result
        }
    }
}
