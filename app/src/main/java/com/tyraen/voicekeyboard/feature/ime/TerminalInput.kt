package com.tyraen.voicekeyboard.feature.ime

enum class DictationTarget { EDITOR, TERMINAL_REVIEW, TERMINAL_DIRECT }

/** Some terminal editors handle line breaks in commitText as Enter, even without a Send action. */
internal object TerminalInput {
    // Android has no terminal input type. Also protect these apps during ordinary dictation.
    private val terminals = setOf(
        "com.termux", EditorField.TERMIUS_PACKAGE, "org.connectbot", "com.sonelli.juicessh",
        "jackpal.androidterm"
    )

    fun target(packageName: String?, terminalMode: Boolean, reviewDictation: Boolean): DictationTarget = when {
        terminalMode -> DictationTarget.TERMINAL_REVIEW
        packageName !in terminals -> DictationTarget.EDITOR
        reviewDictation -> DictationTarget.TERMINAL_REVIEW
        else -> DictationTarget.TERMINAL_DIRECT
    }

    /** Never silently rewrite a command. Keep unsafe results available for review and editing elsewhere. */
    fun canInsert(text: String): Boolean {
        var index = 0
        while (index < text.length) {
            val point = text.codePointAt(index)
            when (Character.getType(point)) {
                Character.CONTROL.toInt(), Character.FORMAT.toInt(), Character.SURROGATE.toInt(),
                Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt() -> return false
            }
            index += Character.charCount(point)
        }
        return true
    }
}
