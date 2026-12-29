package com.tyraen.voicekeyboard.core.config

/** The last two distinct letter layouts. The active one can also be an unsaved UI default. */
internal data class TypingLayouts(
    val portable: String = "",
    val pinyin: Boolean = false,
    val previous: String? = null
) {
    val currentCode get() = if (pinyin) "zh" else portable

    // Older versions remembered Pinyin separately and left the last ordinary layout intact.
    val previousCode get() = previous ?: portable.takeIf { pinyin }

    fun select(displayed: String, selected: String) = TypingLayouts(
        portable = if (selected == "zh") portable else selected,
        pinyin = selected == "zh",
        previous = if (displayed == selected) previousCode else displayed
    )
}
