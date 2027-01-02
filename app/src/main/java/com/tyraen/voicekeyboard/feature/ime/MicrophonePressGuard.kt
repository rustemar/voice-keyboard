package com.tyraen.voicekeyboard.feature.ime

/** Recognize a hold on the letter keyboard while respecting extended touch-and-hold delays. */
internal fun letterMicHoldDelayMs(systemTimeoutMs: Int): Long =
    if (systemTimeoutMs > 500) systemTimeoutMs.toLong() else minOf(systemTimeoutMs, 280).toLong()

/** A delayed hold callback must not turn a released hold into hands-free recording. */
internal fun isLetterMicTap(pressedAt: Long, releasedAt: Long, holdDelayMs: Long): Boolean =
    releasedAt - pressedAt in 0L until holdDelayMs

/** A draft can move the mic under a stationary finger. Keep its original screen bounds. */
internal class MicrophoneTouchBounds(private val slop: Int) {
    private var left = 0f
    private var top = 0f
    private var right = 0f
    private var bottom = 0f

    fun down(rawX: Float, rawY: Float, x: Float, y: Float, width: Int, height: Int) {
        left = rawX - x - slop
        top = rawY - y - slop
        right = rawX - x + width + slop
        bottom = rawY - y + height + slop
    }

    fun contains(screenX: Float, screenY: Float) =
        screenX >= left && screenX < right && screenY >= top && screenY < bottom

    /** Before API 29 only pointer zero has raw coordinates. Local points share one translation. */
    fun containsTranslated(
        rawX: Float, rawY: Float, firstX: Float, firstY: Float, x: Float, y: Float
    ) = contains(rawX + (x - firstX), rawY + (y - firstY))
}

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
