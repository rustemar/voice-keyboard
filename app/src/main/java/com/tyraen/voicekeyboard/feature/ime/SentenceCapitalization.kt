package com.tyraen.voicekeyboard.feature.ime

import android.annotation.SuppressLint
import android.text.InputType
import android.view.inputmethod.EditorInfo

/** Shared sentence boundaries for letter taps and gesture candidates. */
internal object SentenceCapitalization {
    const val WINDOW = 26

    /** Check before requesting any text. Only prose fields need sentence case. */
    @SuppressLint("InlinedApi")
    fun allowed(inputType: Int, imeOptions: Int, terminal: Boolean): Boolean {
        if (terminal || inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT ||
            inputType and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS != 0 ||
            imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0
        ) return false
        return when (inputType and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
            InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE, InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT,
            InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT -> true
            else -> false
        }
    }

    private const val WRAPPERS = "\"'«»‹›“”„‘’‚()[]{}¿¡—"
    private const val ENDINGS = ".!?…！？。؟।॥"
    private val abbreviations = setOf(
        "mr", "mrs", "ms", "dr", "prof", "vs", "etc",
        "г", "ул", "д", "кв", "стр", "рис", "см", "напр", "т", "е", "п"
    )

    /** An empty prefix is the start of the field. A null prefix means the position is unknown. */
    fun shouldCapitalize(before: CharSequence?): Boolean {
        if (before == null) return false
        var end = before.lastIndex
        while (end >= 0) {
            val c = before[end]
            if (c in "\r\n\u2028\u2029") return true
            if (!c.isWhitespace() && c !in WRAPPERS) break
            end--
        }
        if (end < 0) return true
        val mark = before[end]
        if (mark !in ENDINGS) return false
        if (mark !in ".?" || end == 0 || before[end - 1] in ENDINGS) return true

        var start = end
        while (start > 0 && !before[start - 1].isWhitespace() && before[start - 1] !in WRAPPERS) start--
        val word = before.subSequence(start, end).toString()
        // A space or a closing quote disambiguates a final stop after a number or address.
        if (end == before.lastIndex) {
            if (mark == '.' && before[end - 1].isDigit()) return false
            if (word.substringBefore('.').equals("www", ignoreCase = true) || word.any { it in "@/\\" }) return false
        }
        if (mark == '?') return true
        if (word.length == 1 && word[0].isUpperCase()) return false
        // Dotted initials and abbreviations such as U.S., e.g. and т.е.
        if (word.length >= 3 && word[word.lastIndex - 1] == '.' && word.last().isLetter()) return false
        return word.lowercase() !in abbreviations
    }
}
