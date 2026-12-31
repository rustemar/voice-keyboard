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

    /** Only the configured phone route can forward a transcript. Never use a private host here. */
    val localRecipient: String?
        get() = textRecipient?.takeIf { local && model != null && !editingGrant.isNullOrBlank() }

    fun idleLabel(
        text: (Int) -> String, rtl: Boolean = false, fits: (String) -> Boolean = { true }
    ): String {
        val name = idleName ?: return text(when {
            local -> R.string.local_idle
            loading || server == null -> R.string.status_idle
            else -> R.string.status_custom_server
        })
        val title = text(if (local) R.string.guide_device else R.string.guide_remote)
        val recipient = localRecipient
        val suffix = if (recipient == null) "" else (if (rtl) " ← " else " → ") + recipient
        val full = "$title · $name$suffix"
        if (fits(full)) return full
        if (recipient == null) return name
        // At large font sizes give the recipient priority over the model and language.
        // A Latin model at the start would otherwise reverse an RTL route on Android.
        val direction = if (rtl) "\u200F" else ""
        val short = direction + name + suffix
        if (fits(short)) return short
        val modelOnly = direction + name.substringBefore(" · ") + suffix
        if (fits(modelOnly)) return modelOnly
        val target = text(R.string.local_edit_target).format(recipient)
        if (fits(target)) return target
        val arrow = direction + suffix.trimStart()
        return if (fits(arrow)) arrow else target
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
