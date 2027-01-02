package com.tyraen.voicekeyboard.feature.ime

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import com.tyraen.voicekeyboard.core.logging.DiagnosticLog

/** Lifecycle of one external RECOGNIZE_SPEECH request handed to this keyboard's IME. */
internal enum class ExternalDictationStage { ARMED, ACTIVE, RECORDING, TRANSCRIBING, RESTORING, ENDED }

internal data class ExternalDictationState(
    val id: Long,
    val previousImeId: String?,
    val heightPx: Int,
    val stage: ExternalDictationStage = ExternalDictationStage.ARMED,
    val workId: String? = null,
    val started: Boolean = false
)

/** Pure rules for the external dictation handoff. All callbacks run on Main. */
internal object ExternalDictationRules {
    /** How long an armed request waits for the switched IME to start showing its window. */
    const val ARM_TIMEOUT_MS = 8_000L
    /** How long an activated request may wait for preferences/window before starting the mic. */
    const val START_TIMEOUT_MS = 10_000L

    fun isOwnIme(selected: String?, ownPackage: String, ownImeId: String): Boolean =
        selected != null && (selected == ownImeId || selected.startsWith("$ownPackage/"))

    /** Null when the selected keyboard is already ours: no switch is needed or allowed on exit. */
    fun previousImeToRestore(selected: String, ownPackage: String, ownImeId: String): String? =
        if (isOwnIme(selected, ownPackage, ownImeId)) null else selected

    fun arm(
        existing: ExternalDictationState?, id: Long, previousImeId: String?, heightPx: Int
    ): ExternalDictationState? {
        if (existing != null && existing.stage != ExternalDictationStage.ENDED) return null
        if (heightPx <= 0) return null
        return ExternalDictationState(id = id, previousImeId = previousImeId, heightPx = heightPx)
    }

    fun activate(state: ExternalDictationState?): ExternalDictationState? = when (state?.stage) {
        ExternalDictationStage.ARMED -> state.copy(stage = ExternalDictationStage.ACTIVE)
        ExternalDictationStage.ACTIVE, ExternalDictationStage.RECORDING -> state
        else -> null
    }

    fun startCapture(state: ExternalDictationState?): ExternalDictationState? {
        if (state == null || state.stage != ExternalDictationStage.ACTIVE || state.started) return null
        return state.copy(stage = ExternalDictationStage.RECORDING, started = true)
    }

    fun registerWork(state: ExternalDictationState?, workId: String): ExternalDictationState? {
        if (state == null || state.workId != null) return null
        if (state.stage != ExternalDictationStage.RECORDING &&
            state.stage != ExternalDictationStage.TRANSCRIBING
        ) return null
        return state.copy(workId = workId)
    }

    fun stopCapture(state: ExternalDictationState?): ExternalDictationState? =
        if (state?.stage == ExternalDictationStage.RECORDING) {
            state.copy(stage = ExternalDictationStage.TRANSCRIBING)
        } else null

    fun beginRestore(state: ExternalDictationState?): ExternalDictationState? {
        if (state == null || state.stage == ExternalDictationStage.RESTORING ||
            state.stage == ExternalDictationStage.ENDED
        ) return null
        return state.copy(stage = ExternalDictationStage.RESTORING)
    }

    fun end(state: ExternalDictationState?): ExternalDictationState? =
        state?.copy(stage = ExternalDictationStage.ENDED)

    /** True until the microphone actually starts; a stuck startup must not hold the caller's IME. */
    fun startupExpired(stage: ExternalDictationStage, started: Boolean, elapsedMs: Long): Boolean = when (stage) {
        ExternalDictationStage.ARMED -> elapsedMs >= ARM_TIMEOUT_MS
        ExternalDictationStage.ACTIVE -> !started && elapsedMs >= START_TIMEOUT_MS
        else -> false
    }

    fun startupExpired(state: ExternalDictationState?, elapsedMs: Long): Boolean =
        state != null && startupExpired(state.stage, state.started, elapsedMs)

    fun needsRestore(state: ExternalDictationState?): Boolean = state?.previousImeId != null

    /** After a reported switch, a setting that still names our package means it did not happen. */
    fun shouldVerifyRestore(selected: String?, ownPackage: String): Boolean =
        ReturnToPreviousKeyboard.switchDidNotHappen(selected, ownPackage)
}

/** Settings helpers that do not depend on a live IME service (used by timeout and verify callbacks). */
internal object ExternalDictationRestore {
    private const val TAG = "ExternalDictation"

    fun selectedIme(context: Context): String? = runCatching {
        Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
    }.getOrNull()

    fun writeDefaultIme(context: Context, imeId: String): Boolean = runCatching {
        Settings.Secure.putString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD, imeId)
    }.getOrDefault(false)

    /**
     * Fallback when InputMethodService.switchInputMethod reported success but the setting still
     * names this package. Does nothing when the platform already switched or the user chose another.
     */
    fun restoreSettingIfStillOwn(context: Context, previousImeId: String): Boolean {
        val selected = selectedIme(context)
        if (!ExternalDictationRules.shouldVerifyRestore(selected, context.packageName)) return false
        val written = writeDefaultIme(context, previousImeId)
        DiagnosticLog.record(TAG, "Settings restore written=$written")
        return written
    }
}

/**
 * Process-wide handoff from the transparent trampoline activity to [DictationInputMethod]. The
 * service and the activity run in the same process, so this survives the IME binding/startup
 * without sending any request data through the platform.
 */
internal object ExternalDictationSession {
    fun interface Listener {
        /** Fired when a request is armed or the session ends/times out. */
        fun onExternalDictationChanged(state: ExternalDictationState?)
    }

    private const val TAG = "ExternalDictation"
    private val handler = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<Listener>()
    private var nextId = 0L
    private var state: ExternalDictationState? = null
    private var stageSince = 0L
    private var appContext: Context? = null

    private val timeout: Runnable = Runnable {
        val current = state ?: return@Runnable
        val elapsed = SystemClock.elapsedRealtime() - stageSince
        if (!ExternalDictationRules.startupExpired(current, elapsed)) return@Runnable
        val context = appContext
        val previous = current.previousImeId
        state = null
        appContext = null
        DiagnosticLog.record(TAG, "Timed out waiting for capture stage=${current.stage}")
        notifyListeners()
        if (context != null && previous != null) {
            ExternalDictationRestore.restoreSettingIfStillOwn(context, previous)
        }
    }

    val current: ExternalDictationState? get() = state

    /** True while a [DictationInputMethod] service instance is alive to receive the handoff. */
    val hasListener: Boolean get() = listeners.isNotEmpty()

    fun addListener(listener: Listener) {
        listeners.add(listener)
    }

    fun removeListener(listener: Listener) {
        listeners.remove(listener)
    }

    fun arm(context: Context, previousImeId: String?, heightPx: Int): ExternalDictationState? {
        val next = ExternalDictationRules.arm(state, ++nextId, previousImeId, heightPx) ?: return null
        appContext = context.applicationContext
        state = next
        stageSince = SystemClock.elapsedRealtime()
        scheduleTimeout()
        notifyListeners()
        return next
    }

    fun activate(id: Long): ExternalDictationState? {
        val current = state?.takeIf { it.id == id } ?: return null
        if (current.stage != ExternalDictationStage.ARMED) {
            return current.takeIf { it.stage == ExternalDictationStage.ACTIVE || it.stage == ExternalDictationStage.RECORDING }
        }
        val next = ExternalDictationRules.activate(current) ?: return null
        state = next
        stageSince = SystemClock.elapsedRealtime()
        scheduleTimeout()
        return next
    }

    fun startCapture(id: Long): ExternalDictationState? =
        update(id) { ExternalDictationRules.startCapture(it) }?.also { scheduleTimeout() }

    fun registerWork(id: Long, workId: String): Boolean =
        update(id) { ExternalDictationRules.registerWork(it, workId) } != null

    fun stopCapture(id: Long): ExternalDictationState? =
        update(id) { ExternalDictationRules.stopCapture(it) }

    fun beginRestore(id: Long): ExternalDictationState? =
        update(id) { ExternalDictationRules.beginRestore(it) }?.also { handler.removeCallbacks(timeout) }

    /** Ends the session, notifying listeners. Returns false when [id] is no longer current. */
    fun finish(id: Long): Boolean {
        if (state?.id != id) return false
        state = null
        appContext = null
        handler.removeCallbacks(timeout)
        notifyListeners()
        return true
    }

    private fun update(
        id: Long, change: (ExternalDictationState) -> ExternalDictationState?
    ): ExternalDictationState? {
        val current = state?.takeIf { it.id == id } ?: return null
        val next = change(current) ?: return null
        state = next
        if (next.stage == ExternalDictationStage.RESTORING) {
            handler.removeCallbacks(timeout)
        }
        return next
    }

    private fun scheduleTimeout() {
        handler.removeCallbacks(timeout)
        val current = state ?: return
        val delay = when {
            current.stage == ExternalDictationStage.ARMED -> ExternalDictationRules.ARM_TIMEOUT_MS
            current.stage == ExternalDictationStage.ACTIVE && !current.started ->
                ExternalDictationRules.START_TIMEOUT_MS
            else -> return
        }
        handler.postDelayed(timeout, delay)
    }

    private fun notifyListeners() {
        val snapshot = state
        listeners.toList().forEach { listener ->
            try {
                listener.onExternalDictationChanged(snapshot)
            } catch (error: RuntimeException) {
                DiagnosticLog.recordFailure(TAG, "External dictation listener failed", error)
            }
        }
    }
}
