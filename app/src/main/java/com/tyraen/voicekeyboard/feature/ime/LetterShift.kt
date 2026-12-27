package com.tyraen.voicekeyboard.feature.ime

/** A short tap overrides automatic case for one cased letter or one word. */
internal class LetterShift {
    private enum class Mode { AUTO, LOWER, UPPER, LOCKED }

    private var mode = Mode.AUTO
    var sentenceStart = false
    val locked get() = mode == Mode.LOCKED
    val forcedUpper get() = mode == Mode.UPPER || locked
    val forcedLower get() = mode == Mode.LOWER
    val automatic get() = mode == Mode.AUTO
    val uppercase get() = forcedUpper || (automatic && sentenceStart)

    fun tap() {
        mode = if (uppercase) Mode.LOWER else Mode.UPPER
    }

    fun hold() {
        mode = if (locked) Mode.LOWER else Mode.LOCKED
    }

    fun consume() {
        if (!locked) reset()
    }

    fun reset() {
        mode = Mode.AUTO
        sentenceStart = false
    }
}
