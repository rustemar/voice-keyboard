package com.tyraen.voicekeyboard.feature.ime.glide

import kotlin.math.ln

/** Bundled pair weights from the corpus and editorial hints. No editor text is added to this map. */
internal class GlidePairs(lines: Sequence<String>) {
    private val byPrevious = HashMap<String, MutableMap<String, Float>>()

    init {
        for (line in lines) {
            val fields = line.split('\t')
            if (fields.size != 3) continue
            val count = fields[2].toIntOrNull() ?: continue
            if (count < 4) continue
            // Bound the boost so even the most common pair cannot override a very different path.
            // Very short function words have many continuations. Discount weak evidence
            // after them so incidental matches do not displace a closer finger path.
            val support = if (fields[0].length == 1) count / 2f else count.toFloat()
            val bonus = .04f * ln(support).coerceAtMost(4.5f)
            byPrevious.getOrPut(fields[0]) { HashMap() }[fields[1]] = bonus
        }
    }

    operator fun get(previous: String?): Map<String, Float>? = byPrevious[previous]

    companion object {
        const val WINDOW = 26 // words up to 24 letters, a boundary and a trailing space
        fun supports(code: String) = code == "en" || code == "ru"

        fun previous(before: CharSequence?): String? {
            if (before.isNullOrEmpty()) return null
            var end = before.length
            while (end > 0 && before[end - 1] == ' ') end--
            var start = end
            while (start > 0) {
                val c = before[start - 1]
                if (!c.isLetter() && c !in "'’-") break
                start--
            }
            if (end <= start || (start == 0 && before.length >= WINDOW)) return null
            return before.subSequence(start, end).toString().lowercase().replace('’', '\'')
        }
    }
}
