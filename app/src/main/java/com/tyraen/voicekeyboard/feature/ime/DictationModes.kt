package com.tyraen.voicekeyboard.feature.ime

/** Only display names cross into the panel. A missing destination offers setup. */
internal data class DictationModes(
    val local: Boolean,
    val model: String?,
    val server: String?,
    val loading: Boolean
) {
    enum class Action { IGNORE, SETUP, SWITCH }

    /** A queued click must still refer to the destination the user saw. */
    fun action(wantLocal: Boolean, shown: DictationModes, recording: Boolean): Action {
        if (recording || loading || shown.loading || local != shown.local) return Action.IGNORE
        val destination = if (wantLocal) model else server
        val displayed = if (wantLocal) shown.model else shown.server
        return when {
            destination == null -> Action.SETUP
            destination != displayed || wantLocal == local -> Action.IGNORE
            else -> Action.SWITCH
        }
    }
}
