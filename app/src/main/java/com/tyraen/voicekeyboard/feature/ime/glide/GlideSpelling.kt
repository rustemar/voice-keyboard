package com.tyraen.voicekeyboard.feature.ime.glide

import com.tyraen.voicekeyboard.feature.ime.QuickCorrectionLayout

/** Index dictionary spellings by the physical keys of the same layout shown by the panel. */
internal class GlideSpelling(layout: QuickCorrectionLayout) {
    private val persian = layout.code == "fa"

    // All glide layouts have exactly one BMP character per key, including dependent signs.
    private val alphabet = buildString {
        for (row in layout.rows) for (key in row) append(key.single())
    }

    /**
     * The dictionary builder supplies unvocalized Arabic and NFC Hindi (including base + nukta).
     * Walk logical order even for RTL text and the Hindi i-matra drawn to the left of its base.
     * Chinese entries supply the lowercase Latin spelling separately from the candidate text.
     */
    fun encode(text: String): ByteArray? {
        val path = ByteArray(text.length)
        var size = 0
        for (c in text) {
            val letter = when (c) {
                '\'', '-' -> continue
                // Keep the written half-space and hamza in the suggested word.
                '\u200C' -> if (persian) continue else return null
                'ؤ' -> if (persian) 'و' else c
                'ئ' -> if (persian) 'ی' else c
                'ۀ' -> if (persian) 'ه' else c
                'ء' -> if (persian) 'ع' else c
                'ё' -> 'е'
                'ъ' -> 'ь'
                'أ', 'إ', 'آ' -> 'ا'
                else -> c
            }
            val key = alphabet.indexOf(letter)
            if (key < 0) return null
            if (size == 0 || path[size - 1].toInt() != key) path[size++] = key.toByte()
        }
        if (size < 2) return null
        return if (size == path.size) path else path.copyOf(size)
    }

    companion object {
        private fun keys(text: String) = text.map(Char::toString)

        /** Only the glide preview opts in. Keep the saved code and the ordinary tap layouts intact. */
        fun layoutFor(layout: QuickCorrectionLayout): QuickCorrectionLayout = when (layout.code) {
            // Keep each matra directly below its independent vowel. Under अ (inherent a)
            // the virama suppresses that vowel. A dotted circle is added only when drawing.
            "hi" -> layout.copy(
                rows = listOf(
                    keys("अआइईउऊऋएऐओऔऑ"),
                    listOf("्", "ा", "ि", "ी", "ु", "ू", "ृ", "े", "ै", "ो", "ौ", "ॉ"),
                    keys("कखगघङचछजझञट") + "़",
                    keys("ठडढणतथदधनपफ") + "ँ",
                    keys("बभमयरलवशषसह") + "ं"
                ),
                extraCharacters = listOf("ः", "ड़", "ढ़", "।", "॥")
            )
            // A lam-alef is ل followed by ا. Move its shortcut to the palette so ذ
            // has its own key and the two-letter word لا is also a valid gesture.
            "ar" -> layout.copy(
                rows = layout.rows.map { row -> row.map { if (it == "لا") "ذ" else it } },
                extraCharacters = listOf("لا") + keys("أإآًٌٍَُِّْـ؟،؛")
            )
            else -> layout
        }
    }
}
