package com.tyraen.voicekeyboard.feature.recognition

import android.content.Context
import com.tyraen.voicekeyboard.app.ServiceLocator
import com.tyraen.voicekeyboard.core.config.AdvancedPreferences
import com.tyraen.voicekeyboard.core.config.ConnectionChecks
import com.tyraen.voicekeyboard.core.config.DictationMode
import com.tyraen.voicekeyboard.core.config.UserPreferences
import com.tyraen.voicekeyboard.feature.ime.CaptureDestination
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

/** Both Android speech entry points use the primary server only, with no keyboard queue or fallback. */
internal class RecognitionAccess(
    private val optedIn: () -> Boolean,
    private val serverSelected: () -> Boolean,
    private val disclosed: suspend () -> Boolean,
    private val load: suspend () -> UserPreferences,
    private val verified: (UserPreferences) -> Boolean
) {
    sealed interface Decision
    class Allowed(val preferences: UserPreferences) : Decision
    enum class Denied : Decision { DISABLED, SERVER_ONLY, DISCLOSURE, PROFILE }

    suspend fun check(previous: UserPreferences? = null): Decision {
        if (!optedIn()) return Denied.DISABLED
        // The first settings read also migrates the active server from 1.x.
        val accepted = disclosed()
        if (!serverSelected()) return Denied.SERVER_ONLY
        if (!accepted) return Denied.DISCLOSURE
        val current = load()
        // load() waits for pending changes. Recheck the synchronous gates after it resumes.
        if (!optedIn()) return Denied.DISABLED
        if (!serverSelected()) return Denied.SERVER_ONLY
        if (!verified(current) || (previous != null && !CaptureDestination.sameServer(previous, current))) {
            return Denied.PROFILE
        }
        return Allowed(current)
    }

    companion object {
        fun serverMode(expectsEngine: Boolean, local: Boolean?) =
            local == false || (!expectsEngine && local == null)

        fun serverMode() = serverMode(ServiceLocator.expectsLocalEngine, ServiceLocator.onDeviceSpeech?.localEnabled)

        fun create(context: Context, options: AdvancedPreferences): RecognitionAccess {
            val store = ServiceLocator.preferenceStore
            val checks = ConnectionChecks(context)
            return RecognitionAccess(
                { options.recognitionEnabled }, { serverMode() }, store::isMicDisclosureAccepted, store::load,
                { DictationMode.serverReady(it, checks) && it.model.isNotBlank() }
            )
        }
    }
}

/**
 * Android dispatches startListening asynchronously. Bind the window's choice to that request
 * without sending a URL, key or any saved settings through Android. Both components run in this
 * process on the main thread. The window drops unclaimed entries when it closes or cancels.
 * A matching ID only adds constraints. All service-side checks still apply to every caller.
 */
internal object WindowRecognitionProfiles {
    const val EXTRA = "com.tyraen.voicekeyboard.extra.WINDOW_REQUEST"
    private class Entry(val profile: UserPreferences, val expiry: Job)
    private val pending = mutableMapOf<String, Entry>()

    fun reserve(scope: CoroutineScope, profile: UserPreferences, expired: () -> Unit): String {
        val id = UUID.randomUUID().toString()
        val expiry = scope.launch(start = CoroutineStart.LAZY) {
            delay(15_000)
            if (pending.remove(id) != null) expired()
        }
        pending[id] = Entry(profile, expiry)
        expiry.start()
        return id
    }

    fun take(id: String): UserPreferences? = pending.remove(id)?.let {
        it.expiry.cancel()
        it.profile
    }
}
