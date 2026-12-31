package com.tyraen.voicekeyboard.feature.ime

import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech

/** Keep the local route separate from the compact label shared by several packs. */
internal data class DictationModes(
    val local: Boolean,
    val model: String?,
    val server: String?,
    val loading: Boolean,
    val provider: String?,
    val canSwitch: Boolean,
    val route: OnDeviceSpeech.Route? = null,
    val textRecipient: String? = null,
    val recipientDetail: String? = textRecipient,
    val editingGrant: String? = null
) {
    enum class Action { IGNORE, SETUP, SWITCH }

    /** The next dictation starts with the primary. The menu also identifies any backup. */
    val idleName: String?
        get() = if (local) model else provider?.takeIf { !loading && server != null }

    fun idleLabel(text: (Int) -> String): String {
        val name = idleName ?: return text(when {
            local -> R.string.local_idle
            loading || server == null -> R.string.status_idle
            else -> R.string.status_custom_server
        })
        val title = text(if (local) R.string.guide_device else R.string.guide_remote)
        return "$title · $name"
    }

    /** The setup action for a missing destination must never look like an active choice. */
    val selectedIndex: Int get() = when {
        loading -> -1
        local && model != null -> 0
        !local && server != null -> 1
        else -> -1
    }

    /** A queued click must still refer to the destination the user saw. */
    fun action(wantLocal: Boolean, shown: DictationModes, recording: Boolean): Action {
        if (!canSwitch || !shown.canSwitch || recording || loading || shown.loading || local != shown.local) {
            return Action.IGNORE
        }
        val destination = if (wantLocal) model else server
        val displayed = if (wantLocal) shown.model else shown.server
        return when {
            destination == null -> Action.SETUP
            wantLocal && (route != shown.route || textRecipient != shown.textRecipient ||
                editingGrant != shown.editingGrant) -> Action.IGNORE
            destination != displayed || wantLocal == local -> Action.IGNORE
            else -> Action.SWITCH
        }
    }
}
