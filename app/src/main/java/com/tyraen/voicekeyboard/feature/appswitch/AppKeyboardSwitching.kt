package com.tyraen.voicekeyboard.feature.appswitch

/** Only selected apps have a session. A missing previous IME means the user owns the choice. */
internal data class AppKeyboardSession(val packageName: String, val previousIme: String?)

internal class AppKeyboardSwitching(
    private val voiceIme: String,
    private val readSession: () -> AppKeyboardSession?,
    private val saveSession: (AppKeyboardSession?) -> Boolean,
    private val switchIme: (String) -> Boolean,
    private val isImeEnabled: (String) -> Boolean
) {
    fun enter(packageName: String, currentIme: String?) {
        val session = readSession()
        if (session?.packageName == packageName || currentIme.isNullOrEmpty()) return
        if (currentIme == voiceIme) {
            // Moving directly between selected apps carries the original keyboard across them.
            saveSession(AppKeyboardSession(packageName, session?.previousIme))
            return
        }
        // Android changes the current keyboard for the whole user. Persist the way back before
        // switching so a process restart between the two app visits cannot lose it.
        if (!saveSession(AppKeyboardSession(packageName, currentIme))) return
        if (!switchIme(voiceIme)) saveSession(null)
    }

    fun leave(currentIme: String?) {
        val session = readSession() ?: return
        if (currentIme.isNullOrEmpty()) return
        val previous = session.previousIme
        if (previous == null || currentIme != voiceIme || switchIme(previous) || !isImeEnabled(previous)) {
            saveSession(null)
        }
        // A temporary platform refusal leaves the session available on the next app transition.
    }

    fun imeChanged(currentIme: String?) {
        val session = readSession() ?: return
        if (session.previousIme != null && !currentIme.isNullOrEmpty() && currentIme != voiceIme) {
            // A manual choice, or the keyboard's existing return-after-dictation option, wins
            // for the rest of this visit, even if the user later chooses Voice Keyboard again.
            saveSession(session.copy(previousIme = null))
        }
    }
}
