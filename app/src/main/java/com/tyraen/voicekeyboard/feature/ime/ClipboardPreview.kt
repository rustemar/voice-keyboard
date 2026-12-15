package com.tyraen.voicekeyboard.feature.ime

import android.annotation.SuppressLint
import android.text.InputType
import android.view.inputmethod.EditorInfo

/** The paste action may still be useful when the keyboard must not reveal clipboard contents. */
internal object ClipboardPreview {
    private const val MAX_CHARS = 96

    @SuppressLint("InlinedApi") // Check the flag bit even if an older device supplies it.
    fun allowsText(inputType: Int, imeOptions: Int): Boolean =
        inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_NULL &&
            !EditorField.isPassword(inputType) &&
            imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING == 0

    /** A null result requests the generic Paste label. Copy only a short, span-free prefix. */
    fun text(sensitive: Boolean, readText: () -> CharSequence?): String? {
        if (sensitive) return null
        val source = readText() ?: return null
        val sourceLength = source.length
        return buildString {
            for (index in 0 until minOf(sourceLength, MAX_CHARS)) {
                val char = source[index]
                append(if (char == '\n' || char == '\r') ' ' else char)
            }
            if (sourceLength > MAX_CHARS) {
                if (last().isHighSurrogate()) deleteCharAt(lastIndex)
                append('…')
            }
        }
    }
}
