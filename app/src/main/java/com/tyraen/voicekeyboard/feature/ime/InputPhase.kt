package com.tyraen.voicekeyboard.feature.ime

import androidx.annotation.StringRes
import java.util.Locale

sealed class InputPhase {
    object Ready : InputPhase()
    data class Capturing(val startTimeMs: Long) : InputPhase() {
        fun secondsAt(elapsedMs: Long) = (elapsedMs - startTimeMs).coerceAtLeast(0L) / 1000L

        fun label(status: String, seconds: Long, locale: Locale): String =
            String.format(locale, "%s %d:%02d", status, seconds / 60, seconds % 60)
    }

    /** [reasonRes] is a string resource so the status line reads in the interface language. */
    data class Failed(@StringRes val reasonRes: Int) : InputPhase()
}
