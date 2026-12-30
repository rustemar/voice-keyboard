package com.tyraen.voicekeyboard.feature.ime

/** On the letter keyboard a tap only switches panels. Respect extended touch-and-hold delays. */
internal fun letterMicHoldDelayMs(systemTimeoutMs: Int): Long =
    if (systemTimeoutMs > 500) systemTimeoutMs.toLong() else minOf(systemTimeoutMs, 280).toLong()

/** A physical mic press controls only the capture it touched or started. */
internal class MicrophonePressGuard {
    private var capture: InputPhase.Capturing? = null
    private var startedByTouch = false

    fun press(before: InputPhase, after: InputPhase) {
        startedByTouch = before !is InputPhase.Capturing
        capture = if (before is InputPhase.Capturing) before else after as? InputPhase.Capturing
    }

    fun holds(phase: InputPhase): Boolean = capture === phase

    /** A short start tap latches recording. Any release on a pre-existing capture stops it. */
    fun shouldFinish(phase: InputPhase, longPress: Boolean): Boolean {
        val finish = holds(phase) && (longPress || !startedByTouch)
        capture = null
        return finish
    }

    /** Cancelling a touch discards only a recording started by that touch. */
    fun shouldDiscard(phase: InputPhase): Boolean {
        val discard = holds(phase) && startedByTouch
        capture = null
        return discard
    }
}
