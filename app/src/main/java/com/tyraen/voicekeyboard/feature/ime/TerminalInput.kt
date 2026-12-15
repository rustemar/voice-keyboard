package com.tyraen.voicekeyboard.feature.ime

/** Some terminal editors handle line breaks in commitText as Enter, even without a Send action. */
internal object TerminalInput {
    // Android has no terminal input type. Also protect these apps during ordinary dictation.
    private val terminals = setOf(
        "com.termux", EditorField.TERMIUS_PACKAGE, "org.connectbot", "com.sonelli.juicessh",
        "jackpal.androidterm"
    )

    fun requiresReview(packageName: String?, terminalMode: Boolean): Boolean =
        terminalMode || packageName in terminals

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
