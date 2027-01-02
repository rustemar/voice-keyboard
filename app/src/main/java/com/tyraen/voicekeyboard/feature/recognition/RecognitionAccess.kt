package com.tyraen.voicekeyboard.feature.recognition

import android.content.Context
import com.tyraen.voicekeyboard.app.ServiceLocator
import com.tyraen.voicekeyboard.core.config.AdvancedPreferences
import com.tyraen.voicekeyboard.core.config.ConnectionChecks
import com.tyraen.voicekeyboard.core.config.DictationMode
import com.tyraen.voicekeyboard.core.config.UserPreferences
import com.tyraen.voicekeyboard.feature.ime.CaptureDestination
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

/** Both Android speech entry points use the active dictation mode only, with no keyboard queue or fallback. */
internal class RecognitionAccess(
    private val optedIn: () -> Boolean,
    private val localMode: () -> Boolean,
    private val disclosed: suspend () -> Boolean,
    private val load: suspend () -> UserPreferences,
    private val verified: (UserPreferences) -> Boolean,
    private val localRoute: () -> OnDeviceSpeech.Route?
) {
    sealed interface Decision
    class Allowed(val preferences: UserPreferences) : Decision
    class AllowedLocal(val route: OnDeviceSpeech.Route) : Decision
    enum class Denied : Decision { DISABLED, DISCLOSURE, PROFILE, LOCAL_MODEL }

    /** The destination pinned when the visible window creates a request. */
    sealed interface RequestContext {
        data class Server(val preferences: UserPreferences) : RequestContext
        data class Local(val route: OnDeviceSpeech.Route) : RequestContext
    }

    suspend fun check(previous: RequestContext? = null): Decision {
        if (!optedIn()) return Denied.DISABLED
        // The first settings read also migrates the active server from 1.x.
        val accepted = disclosed()
        if (!accepted) return Denied.DISCLOSURE
        if (localMode()) return localDecision(previous)
        val current = load()
        // load() waits for pending changes. Recheck the synchronous gates after it resumes.
        if (!optedIn()) return Denied.DISABLED
        if (localMode()) return localDecision(previous)
        if (!verified(current) || (previous != null &&
                (previous !is RequestContext.Server || !CaptureDestination.sameServer(previous.preferences, current)))
        ) {
            return Denied.PROFILE
        }
        return Allowed(current)
    }

    /** On-device requests never depend on or load server credentials. */
    private fun localDecision(previous: RequestContext?): Decision {
        if (!optedIn()) return Denied.DISABLED
        val route = localRoute() ?: return Denied.LOCAL_MODEL
        if (previous != null && previous != RequestContext.Local(route)) return Denied.PROFILE
        return AllowedLocal(route)
    }

    companion object {
        fun serverMode(expectsEngine: Boolean, local: Boolean?) =
            local == false || (!expectsEngine && local == null)

        fun serverMode() = serverMode(ServiceLocator.expectsLocalEngine, ServiceLocator.onDeviceSpeech?.localEnabled)

        fun localMode() = !serverMode()

        /** The active on-device model, only while on-device dictation is selected. */
        fun selectedLocalRoute(): OnDeviceSpeech.Route? =
            ServiceLocator.onDeviceSpeech?.takeIf { it.localEnabled }?.selectedRoute()

        fun create(context: Context, options: AdvancedPreferences): RecognitionAccess {
            val store = ServiceLocator.preferenceStore
            val checks = ConnectionChecks(context)
            return RecognitionAccess(
                optedIn = { options.recognitionEnabled },
                localMode = { !serverMode() },
                disclosed = store::isMicDisclosureAccepted,
                load = store::load,
                verified = { DictationMode.serverReady(it, checks) && it.model.isNotBlank() },
                localRoute = { selectedLocalRoute() }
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
    private class Entry(val context: RecognitionAccess.RequestContext, val expiry: Job)
    private val pending = mutableMapOf<String, Entry>()

    fun reserve(
        scope: CoroutineScope,
        context: RecognitionAccess.RequestContext,
        expired: () -> Unit
    ): String {
        val id = UUID.randomUUID().toString()
        val expiry = scope.launch(start = CoroutineStart.LAZY) {
            delay(15_000)
            if (pending.remove(id) != null) expired()
        }
        pending[id] = Entry(context, expiry)
        expiry.start()
        return id
    }

    fun take(id: String): RecognitionAccess.RequestContext? = pending.remove(id)?.let {
        it.expiry.cancel()
        it.context
    }
}
