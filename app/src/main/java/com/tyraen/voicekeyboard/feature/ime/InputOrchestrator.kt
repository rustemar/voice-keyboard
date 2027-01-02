package com.tyraen.voicekeyboard.feature.ime

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.tyraen.voicekeyboard.BuildConfig
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.app.ServiceLocator
import com.tyraen.voicekeyboard.core.config.AudioUploadFormat
import com.tyraen.voicekeyboard.core.config.ConnectionChecks
import com.tyraen.voicekeyboard.core.config.DictationMode
import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences
import com.tyraen.voicekeyboard.core.config.PreferenceStore
import com.tyraen.voicekeyboard.core.config.PreferenceStore.KeyboardSnapshot
import com.tyraen.voicekeyboard.core.config.SettingsWrites
import com.tyraen.voicekeyboard.core.config.SilenceAutoStopSettings
import com.tyraen.voicekeyboard.core.config.TextDictionaryPreferences
import com.tyraen.voicekeyboard.core.config.UserPreferences
import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import com.tyraen.voicekeyboard.core.logging.DiagnosticLog
import com.tyraen.voicekeyboard.feature.audio.UploadAudioEncoder
import com.tyraen.voicekeyboard.feature.audio.PreparedUploadAudio
import com.tyraen.voicekeyboard.feature.audio.MicrophoneCaptureSession
import com.tyraen.voicekeyboard.feature.audio.SileroVoiceDetector
import com.tyraen.voicekeyboard.feature.audio.SpeechProbabilityEndpointer
import com.tyraen.voicekeyboard.feature.setup.MicPermission
import com.tyraen.voicekeyboard.feature.postprocessing.localRecipient
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig
import com.tyraen.voicekeyboard.feature.transcription.WhisperPromptBuilder
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.catch
import java.io.File

/**
 * Fixed before opening the microphone. An absent model is a setup error even when there is
 * a working server. Endpoint settings from a later reload must not change this destination.
 */
internal class CaptureDestination private constructor(
    val local: OnDeviceSpeech.Route?,
    private val provider: UserPreferences?,
    val localEditing: PostProcessingPreferences? = null
) {
    companion object {
        /** UI labels can be identical even when the recipient or its backup has changed. */
        fun sameServer(before: UserPreferences, now: UserPreferences): Boolean =
            before.endpointProfileId == now.endpointProfileId && before.endpoint == now.endpoint &&
                before.apiKey == now.apiKey && before.model == now.model && before.authMode == now.authMode &&
                before.privateCa == now.privateCa && before.audioUploadFormat == now.audioUploadFormat &&
                before.backupProfile == now.backupProfile

        fun pin(
            device: OnDeviceSpeech?, loaded: UserPreferences?, combined: Boolean = device != null,
            expectsLocalEngine: Boolean = combined,
            displayedEditing: PostProcessingPreferences? = null
        ): CaptureDestination? {
            if (expectsLocalEngine && device == null) return null
            if (device?.localEnabled == true) {
                val route = device.selectedRoute() ?: return null
                val grant = displayedEditing?.takeIf { loaded != null && it.permitsLocalRequest(it) }
                return CaptureDestination(route, null, grant)
            }
            // In the combined keyboard, wait for the user's active server before opening the mic.
            if (combined && loaded == null) return null
            return CaptureDestination(null, loaded)
        }
    }

    /** The server-only keyboard still accepts a tap during startup, without retroactive failover. */
    fun preferencesAtStop(current: UserPreferences): UserPreferences {
        val route = local ?: return provider ?: current.copy(backupProfile = null)
        return UserPreferences(
            apiKey = "", endpoint = OnDeviceSpeech.ENDPOINT, model = route.model,
            languages = "", activeLanguage = "", autoRecord = false, prompt = "",
            addTrailingSpace = current.addTrailingSpace,
            singleWordStripPunctuation = current.singleWordStripPunctuation,
            audioUploadFormat = AudioUploadFormat.WAV
        )
    }

    fun postProcessing(settings: PostProcessingPreferences?): PostProcessingPreferences? =
        settings.takeIf { local == null }
}

internal fun canShowEmptyDictation(
    origin: Long, currentEditor: Long?, visible: Boolean, voiceAllowed: Boolean, phase: InputPhase
): Boolean = origin == currentEditor && visible && voiceAllowed && phase is InputPhase.Ready

class InputOrchestrator(
    private val context: Context,
    private val preferenceStore: PreferenceStore,
    private val processingQueue: ProcessingQueue,
    private val capture: MicrophoneCaptureSession,
    private val onTextReady: (text: String, addTrailingSpace: Boolean, editorSessionToken: Long, autoSendRequest: AutoSendPolicy.Request?) -> Boolean,
    private val onPhaseChanged: (InputPhase) -> Unit,
    private val onAmplitude: (Int) -> Unit,
    private val onDraft: (String?) -> Unit = {},
    private val onQueueCountChanged: (Int) -> Unit,
    private val onProcessingPhaseChanged: (ProcessingQueue.ProcessingPhase) -> Unit,
    private val onSpeechRouteChanged: (SpeechRoute?) -> Unit = {},
    private val onEmptyLocalDictation: () -> Unit = {},
    private val onFailedCountChanged: (Int) -> Unit = {},
    private val onPreferencesLoaded: () -> Unit = {},
    private val shownConsent: () -> String? = { null },
    private val afterRecipientShown: (() -> Unit) -> Unit = { it() },
    /** The user tapped the mic without RECORD_AUDIO; the host should start the permission flow. */
    private val onPermissionNeeded: () -> Unit = {},
    /** False in fields where dictation must not start, such as passwords; asked on every start. */
    private val voiceAllowed: () -> Boolean = { true },
    /** The user tapped the mic where [voiceAllowed] says no; the host explains why. */
    private val onVoiceBlocked: () -> Unit = {},
    /** The user tapped the mic or resend with no API key saved; the host opens the settings. */
    private val onApiKeyNeeded: () -> Unit = {},
    private val onCancellableWorkChanged: (Boolean) -> Unit = {},
    /** The live editor's RAM-only identity, captured when recording starts, not when it finishes. */
    private val editorSessionToken: () -> Long? = { null },
    private val captureAnchor: (requireSelection: Boolean) -> DictationAnchor,
    private val onPositionLost: () -> Unit,
    private val dictationTarget: () -> DictationTarget = { DictationTarget.EDITOR },
    private val onTerminalTextReady: (String) -> Boolean = { false },
    private val onCommandSaved: (String) -> Unit = {},
    private val createAutoSendRequest: (enabled: Boolean) -> AutoSendPolicy.Request? = { null },
    private val invalidateAutoSend: () -> Unit = {},
    /** The host view supplies haptics at the same capture transitions as the sound cues. */
    onRecordingHaptic: () -> Unit = {},
    /** Correlates a local empty transcript with the exact capture that produced it. */
    private val onLocalWorkEmpty: (String) -> Unit = {},
    /** Correlates a parked failed transcription with the exact capture that produced it. */
    private val onWorkFailed: (String) -> Unit = {},
    /** Publishes the work identity as soon as a capture reserves its place in the queue. */
    private val onCaptureWorkId: (String) -> Unit = {},
    /** A stopped capture produced no usable audio or could not be handed to the queue. */
    private val onCaptureLost: () -> Unit = {}
) {

    companion object {
        private const val TAG = "Orchestrator"

        /**
         * A recording that ends before the preferences finished loading waits for them here, on a
         * process-wide scope: the view's own scope dies with the view, and that would orphan the
         * file in the cache.
         */
        private val handoverScope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
        private val captureHandovers = CaptureHandoverSequencer(handoverScope)
    }

    private val scope = MainScope()
    private val recordingFeedback = ServiceLocator.recordingSounds.newSession(onRecordingHaptic)
    private var preferences: UserPreferences? = null

    private val preferenceLoader = ImePreferenceLoader(::loadPreferencesInternal)
    private var settingsUnavailable = false
    private var editingRevision = 0L
    private var ppPreferences: PostProcessingPreferences? = null
    private var vocabulary: String = ""
    private var textDictionary = TextDictionaryPreferences()
    private var captureContextToken: Long? = null
    private var captureEditor: DictationOrigin? = null
    internal val hasPreviewOrEditing get() = earlyRecognition?.hasPreview == true || captureDestination?.localEditing != null
    private var captureIdentity: ProcessingQueue.WorkIdentity? = null
    private val connectionChecks by lazy { ConnectionChecks(context) }
    private val onDevice = ServiceLocator.onDeviceSpeech
    private val combined = BuildConfig.COMBINED_KEYBOARD
    private var checkingServer = false
    private var writingMode = false
    private var refreshModeAfterStop = false
    private var captureDestination: CaptureDestination? = null
    private var earlyRecognition: OnDeviceSpeech.Early? = null
    private var draftJob: Job? = null
    private var localLimit: Job? = null
    private var captureAutoSendRequest: AutoSendPolicy.Request? = null
    private val microphonePress = MicrophonePressGuard()
    private var microphoneRevision = 0L
    private var speechEndpointer: SpeechProbabilityEndpointer? = null
    private var silenceAutoStopEnabled = false

    /** Whether the input view is currently shown. Set by the host from its window callbacks. */
    var viewVisible: Boolean = false

    private val stopObservingMode = onDevice?.observeMode {
        if (!writingMode && viewVisible) {
            microphoneRevision++
            invalidateAutoSend()
            // Settings can be open in another window. Keep the recording's route, language
            // and processing controls together until its snapshot has been handed off.
            if (currentPhase is InputPhase.Capturing) refreshModeAfterStop = true
            else refreshExternalMode()
        }
    }

    private fun refreshExternalMode() {
        if (!viewVisible) return
        loadPreferences()
        if (preferenceLoader.isLoading) onPreferencesLoaded()
    }

    // Forwards the shared queue's callbacks to this view's UI. Bound on creation, unbound on
    // destroy so a torn-down panel stops receiving updates (the next panel rebinds instantly).
    private val queueListener = object : ProcessingQueue.Listener {
        override fun onTextReady(text: String, addTrailingSpace: Boolean, editorSessionToken: Long): Boolean =
            onTextReady(text, addTrailingSpace, editorSessionToken, null)
        override fun onTextReady(
            text: String, addTrailingSpace: Boolean, editorSessionToken: Long,
            autoSendRequest: AutoSendPolicy.Request?
        ): Boolean = viewVisible && this@InputOrchestrator.onTextReady(
            text, addTrailingSpace, editorSessionToken, autoSendRequest
        )
        override fun dictationTarget(editorSessionToken: Long): DictationTarget =
            if (editorSessionToken == this@InputOrchestrator.editorSessionToken()) this@InputOrchestrator.dictationTarget()
            else DictationTarget.EDITOR

        override fun onTerminalTextReady(text: String, editorSessionToken: Long): Boolean =
            viewVisible && voiceAllowed() && editorSessionToken == this@InputOrchestrator.editorSessionToken() &&
                this@InputOrchestrator.onTerminalTextReady(text)

        override fun onPositionLost() {
            if (viewVisible) this@InputOrchestrator.onPositionLost()
        }

        override fun onCommandSaved(id: String, editorSessionToken: Long) {
            if (viewVisible && editorSessionToken == this@InputOrchestrator.editorSessionToken() &&
                voiceAllowed()
            ) this@InputOrchestrator.onCommandSaved(id)
        }
        override fun onQueueCountChanged(count: Int) = this@InputOrchestrator.onQueueCountChanged(count)
        override fun onProcessingPhaseChanged(phase: ProcessingQueue.ProcessingPhase) =
            this@InputOrchestrator.onProcessingPhaseChanged(phase)
        override fun onSpeechRouteChanged(route: SpeechRoute?) =
            this@InputOrchestrator.onSpeechRouteChanged(route?.takeUnless { it.completed && !viewVisible })
        override fun onEmptyLocalDictation(editorSessionToken: Long) {
            if (canShowEmptyDictation(
                    editorSessionToken, this@InputOrchestrator.editorSessionToken(),
                    viewVisible, voiceAllowed(), currentPhase
                ) && isLocalEnabled()
            ) this@InputOrchestrator.onEmptyLocalDictation()
        }
        override fun onLocalDictationEmpty(workId: String) = this@InputOrchestrator.onLocalWorkEmpty(workId)
        override fun onDictationFailed(workId: String) = this@InputOrchestrator.onWorkFailed(workId)
        override fun onFailedCountChanged(count: Int) = this@InputOrchestrator.onFailedCountChanged(count)
        override fun onCancellableWorkChanged(available: Boolean) =
            this@InputOrchestrator.onCancellableWorkChanged(available)
        override fun onAutoSendInvalidated() {
            captureAutoSendRequest?.cancel()
            invalidateAutoSend()
        }
        override fun onError(message: String) {
            // Provider errors may echo the dictated text or credentials.
            DiagnosticLog.record(TAG, "Queue error reported")
        }
    }

    init {
        processingQueue.bindListener(queueListener)
        // The server switches can change in another window even on a server-only device.
        scope.launch {
            preferenceStore.postProcessingSettings.catch { emit(PostProcessingPreferences()) }.collect { live ->
                editingRevision++
                val grantChanged = ppPreferences?.localConsent.orEmpty() != live.localConsent
                val serverChanged = !isLocalEnabled() && ppPreferences != null && ppPreferences != live
                if (viewVisible && (grantChanged || serverChanged)) {
                    if (currentPhase is InputPhase.Capturing) {
                        refreshModeAfterStop = true
                        captureAutoSendRequest?.cancel()
                    } else if (!preferenceLoader.isLoading) {
                        microphoneRevision++
                        refreshExternalMode()
                    }
                }
            }
        }
    }

    /** Retry with the credentials of each recording's original speech profile. */
    fun retryFailed() = processingQueue.retryFailed()

    /** Delete every recording that failed permanently; [onDone] receives how many were removed. */
    fun discardFailed(onDone: (Int) -> Unit) {
        processingQueue.discardFailed(onDone)
    }

    var currentPhase: InputPhase = InputPhase.Ready
        private set

    enum class PpMode { FIX, SHORTEN, EMOJI, RHYME, TRANSLATE, TERMINAL }

    var toggles: PreferenceStore.ToggleStates = PreferenceStore.ToggleStates()
        private set

    /**
     * Apply a click on a post-processing toggle, enforcing exclusivity rules:
     * - FIX/SHORTEN/RHYME are mutually exclusive (only one can be on at a time).
     * - TERMINAL excludes everything else.
     * - EMOJI and TRANSLATE are independent toggles, but TERMINAL clears them too.
     */
    fun togglePpMode(mode: PpMode) {
        if (isLocalEnabled()) return
        val s = toggles
        toggles = when (mode) {
            PpMode.FIX -> if (s.fixActive) s.copy(fixActive = false)
                else s.copy(fixActive = true, shortenActive = false, rhymeActive = false, terminalActive = false)
            PpMode.SHORTEN -> if (s.shortenActive) s.copy(shortenActive = false)
                else s.copy(shortenActive = true, fixActive = false, rhymeActive = false, terminalActive = false)
            PpMode.RHYME -> if (s.rhymeActive) s.copy(rhymeActive = false)
                else s.copy(rhymeActive = true, fixActive = false, shortenActive = false, terminalActive = false)
            PpMode.EMOJI -> s.copy(emojiActive = !s.emojiActive)
            PpMode.TRANSLATE -> s.copy(translateActive = !s.translateActive)
            PpMode.TERMINAL -> if (s.terminalActive) s.copy(terminalActive = false)
                else PreferenceStore.ToggleStates(terminalActive = true)
        }
        val selected = toggles
        saveKeyboardChoice { saveToggleStates(selected) }
    }

    fun loadPreferences() {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (preferenceLoader.loadForPanel(::settingsReadFailed)) onPreferencesLoaded()
        }
    }

    private fun settingsReadFailed(error: Exception) {
        DiagnosticLog.record(TAG, "Settings unavailable: ${error.javaClass.simpleName}")
        settingsUnavailable = true
        microphoneRevision++
        captureAutoSendRequest?.cancel()
        invalidateAutoSend()
        if (currentPhase is InputPhase.Capturing) {
            // The recording still owns its pinned route and must remain stoppable.
            refreshModeAfterStop = true
            return
        }
        preferences = null
        ppPreferences = null
        toggles = PreferenceStore.ToggleStates()
        silenceAutoStopEnabled = false
        moveTo(InputPhase.Failed(R.string.settings_load_failed))
        onPreferencesLoaded()
    }

    fun reloadAndAutoStart(allowAutoStart: Boolean = true) {
        val revision = microphoneRevision
        val editor = editorSessionToken()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (!preferenceLoader.loadForPanel(::settingsReadFailed)) return@launch
            onPreferencesLoaded()
            // Coming back from the permission prompt or from the settings: the error that sent the
            // user there is stale once the permission is granted or a key is saved.
            val failed = currentPhase as? InputPhase.Failed
            if (failed?.reasonRes == R.string.error_mic_permission && hasMicPermission()) {
                moveTo(InputPhase.Ready)
            }
            if (failed?.reasonRes == R.string.guide_save &&
                (isLocalEnabled() || preferences?.let { !connectionChecks.needsCheck(it.endpointProfileId) } == true)
            ) moveTo(InputPhase.Ready)
            if (failed?.reasonRes == R.string.error_api_key_missing ||
                failed?.reasonRes == R.string.local_missing_model
            ) {
                val configured = if (isLocalEnabled()) onDevice?.selectedRoute() != null
                    else preferences?.speechAuthConfigured == true
                if (configured) moveTo(InputPhase.Ready)
                else moveTo(InputPhase.Failed(missingRecognitionMessage()))
            }
            // The load suspends. If the panel was hidden in the meantime, starting now would
            // record with no window on screen until the next show/hide. Without permission the
            // idle panel is also better than an error on every appearance; the mic tap asks.
            if (allowAutoStart && preferences?.autoRecord == true) {
                val start = {
                    if (viewVisible && revision == microphoneRevision && editor == editorSessionToken() &&
                        currentPhase is InputPhase.Ready &&
                        hasMicPermission() && voiceAllowed()) beginCapture(userInitiated = false)
                }
                if (isLocalEnabled() && localEditing() != null) afterRecipientShown(start) else start()
            }
        }
    }

    private var disclosureReady = !MicPermission.requiresDisclosure

    private suspend fun loadKeyboardSnapshot(): KeyboardSnapshot {
        // A revoke or an import can also arrive from outside the write queue during this read.
        while (true) {
            val revision = editingRevision
            val snapshot = SettingsWrites.shared.readLatest { preferenceStore.loadForKeyboard() }
            if (revision == editingRevision) return snapshot
        }
    }

    private suspend fun loadPreferencesInternal() {
        if (!disclosureReady) disclosureReady = preferenceStore.isMicDisclosureAccepted()
        applyKeyboardSnapshot(loadKeyboardSnapshot())
    }

    private fun applyKeyboardSnapshot(
        snapshot: KeyboardSnapshot, loaded: UserPreferences = withCheckedBackup(snapshot.prefs)
    ) {
        preferences = loaded
        silenceAutoStopEnabled = loaded.silenceAutoStopEnabled
        if (!silenceAutoStopEnabled || !loaded.autoSendAfterSilenceEnabled) {
            captureAutoSendRequest?.cancel()
            invalidateAutoSend()
        }
        val now = SystemClock.elapsedRealtime()
        speechEndpointer?.setPauseMs(loaded.silenceAutoStopPauseMs.toLong(), now)
        speechEndpointer?.setEnabled(silenceAutoStopEnabled, now)
        toggles = snapshot.toggles
        vocabulary = snapshot.vocabulary
        textDictionary = snapshot.dictionary
        ppPreferences = snapshot.postProcessing
        settingsUnavailable = false
        if ((currentPhase as? InputPhase.Failed)?.reasonRes == R.string.settings_load_failed) {
            moveTo(InputPhase.Ready)
        }
        DiagnosticLog.record(TAG, if (isLocalEnabled()) "Preferences loaded, local dictation"
            else "Preferences loaded, apiKey=${if (preferences?.apiKey.isNullOrBlank()) "EMPTY" else "SET"}, pp=${ppPreferences?.enabled}")
    }

    fun isLocalEnabled() = captureDestination?.let { it.local != null } ?: onDevice?.localEnabled
        ?: ServiceLocator.expectsLocalEngine

    /** A backup still being tested cannot silently become available after we showed the primary. */
    private fun withCheckedBackup(prefs: UserPreferences): UserPreferences =
        if (combined && prefs.backupProfile?.let { connectionChecks.needsCheck(it.id) } == true)
            prefs.copy(backupProfile = null) else prefs

    private fun serverLabel(prefs: UserPreferences): String? {
        if (!DictationMode.serverReady(prefs, connectionChecks)) return null
        val backup = prefs.backupProfile?.takeUnless { connectionChecks.needsCheck(it.id) }
        return DictationMode.routeLabel(prefs.endpoint, backup?.endpoint) { primary, fallback ->
            context.getString(R.string.guide_backup, primary, fallback)
        }
    }

    internal fun localEditing(): PostProcessingPreferences? {
        captureDestination?.let { return it.localEditing }
        return ppPreferences?.takeIf { it.permitsLocalRequest(it) }
    }

    internal fun dictationModes(): DictationModes {
        val loaded = preferences?.takeIf { !preferenceLoader.isLoading && !checkingServer }
        return DictationModes(
            local = isLocalEnabled(),
            model = onDevice?.keyboardModelTitle,
            server = loaded?.let(::serverLabel),
            loading = loaded == null,
            provider = loaded?.let { DictationMode.providerName(it.endpoint) },
            canSwitch = onDevice != null,
            route = onDevice?.selectedRoute(),
            textRecipient = localEditing()?.localRecipient(context, compact = true),
            recipientDetail = localEditing()?.localRecipient(context),
            editingGrant = localEditing()?.localConsent
        )
    }

    /** The mode applies to future mic presses. Every prior recording owns its pinned route. */
    internal fun selectDictationMode(wantLocal: Boolean, shown: DictationModes): DictationModes.Action {
        val device = onDevice ?: return DictationModes.Action.IGNORE
        if (!viewVisible) return DictationModes.Action.IGNORE
        val modes = dictationModes()
        val action = modes.action(wantLocal, shown, capture.isActive || currentPhase is InputPhase.Capturing)
        if (action == DictationModes.Action.IGNORE) return action
        microphoneRevision++
        if (action == DictationModes.Action.SWITCH) {
            if (wantLocal) {
                if (device.selectedRoute() == null) return DictationModes.Action.SETUP
                applyMode(device, true)
            } else {
                checkServerAndSwitch(device, checkNotNull(preferences), shown)
            }
        }
        return action
    }

    private fun applyMode(device: OnDeviceSpeech, local: Boolean) {
        writingMode = true
        try {
            device.localEnabled = local
        } finally {
            writingMode = false
        }
        if (currentPhase is InputPhase.Failed) moveTo(InputPhase.Ready)
    }

    private fun checkServerAndSwitch(device: OnDeviceSpeech, before: UserPreferences, shown: DictationModes) {
        val revision = microphoneRevision
        checkingServer = true
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                // No suspension between validating both profiles and committing the choice.
                val snapshot = loadKeyboardSnapshot()
                val latest = withCheckedBackup(snapshot.prefs)
                if (revision == microphoneRevision && !preferenceLoader.isLoading && viewVisible &&
                    device.localEnabled && currentPhase !is InputPhase.Capturing && !capture.isActive
                ) {
                    if (CaptureDestination.sameServer(before, latest) && serverLabel(latest) == shown.server) {
                        applyKeyboardSnapshot(snapshot, latest)
                        applyMode(device, false)
                    } else {
                        // Show the new destination and wait for an explicit tap on it.
                        preferenceLoader.load()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (!preferenceLoader.isLoading && revision == microphoneRevision) settingsReadFailed(error)
            } finally {
                checkingServer = false
            }
            onPreferencesLoaded()
        }
    }

    /** Do not offer a provider tap until its destination is known. A running capture can always stop. */
    fun isCaptureLoading(): Boolean = checkingServer || (combined && preferenceLoader.isLoading &&
        (!isLocalEnabled() || !disclosureReady))

    /** A long press scheduled on letters cannot authorize a different destination later. */
    internal fun pendingMicrophoneStart(): Pair<Long, String?>? {
        if (isCaptureLoading()) return null
        // Letters display the recipient during the hold. Pin the expected grant at touch down.
        return microphoneRevision to localEditing()?.localConsent?.takeIf { isLocalEnabled() }
    }

    private fun missingRecognitionMessage() =
        if (isLocalEnabled()) R.string.local_missing_model else R.string.error_api_key_missing

    fun isPostProcessingEnabled(): Boolean = !isLocalEnabled() && ppPreferences?.enabled == true

    val shouldKeepScreenOn: Boolean
        get() = currentPhase is InputPhase.Capturing && preferences?.keepScreenOnWhileRecording == true

    fun isReturnToPreviousKeyboardEnabled(): Boolean = preferences?.returnToPreviousKeyboard == true

    fun isSilenceAutoStopEnabled(): Boolean = silenceAutoStopEnabled

    /** Stable reason codes for diagnostics; never include dictated text or editor contents. */
    fun autoSendReadinessReason(): String? = when {
        preferenceLoader.isLoading -> "settings_loading"
        preferences?.autoSendAfterSilenceEnabled != true -> "option_off"
        !silenceAutoStopEnabled -> "timer_off"
        !isLocalEnabled() && toggles.terminalActive -> "terminal_mode"
        currentPhase !is InputPhase.Ready -> "capturing"
        else -> null
    }

    fun canAutoSendNow(): Boolean = autoSendReadinessReason() == null

    /** Changes only automatic endpointing; toggling never pauses, discards or restarts audio. */
    fun toggleSilenceAutoStop(): Boolean {
        val enabled = !silenceAutoStopEnabled
        silenceAutoStopEnabled = enabled
        if (!enabled) {
            captureAutoSendRequest?.cancel()
            invalidateAutoSend()
        }
        preferences = preferences?.copy(silenceAutoStopEnabled = enabled)
        speechEndpointer?.setEnabled(enabled, SystemClock.elapsedRealtime())
        saveKeyboardChoice { setSilenceAutoStopEnabled(enabled) }
        return enabled
    }

    /** Every dictation language the user configured, in the order they listed them. */
    fun localShortcuts() = onDevice?.shortcuts().orEmpty()

    fun getLanguageCodes(): List<String> = if (isLocalEnabled()) localShortcuts().map { it.code }
        else preferences?.languageCodes.orEmpty()

    fun selectLocal(shortcut: OnDeviceSpeech.Shortcut): Boolean =
        viewVisible && currentPhase !is InputPhase.Capturing && isLocalEnabled() &&
            onDevice?.useShortcut(shortcut) == true

    /** The dictation language the next recording will use. Blank means Whisper auto-detects. */
    fun getActiveLanguage(): String = preferences?.effectiveLanguage ?: ""

    /** Advance to the next configured dictation language, wrapping around. */
    fun cycleLanguage(): String = selectLanguage(
        TranscriptionLocale.nextCode(getLanguageCodes(), getActiveLanguage())
    )

    /** Switch to a specific dictation language and remember it across sessions. */
    fun selectLanguage(code: String): String {
        val prefs = preferences ?: return code
        if (code.isBlank() || code == prefs.effectiveLanguage) return prefs.effectiveLanguage

        preferences = prefs.copy(activeLanguage = code)
        DiagnosticLog.record(TAG, "Dictation language switched to $code")
        saveKeyboardChoice { saveActiveLanguage(code) }
        return code
    }

    fun getTranslateLang(): String = ppPreferences?.translateLang ?: "en"

    fun isTerminalVisible(): Boolean = !isLocalEnabled() && ppPreferences?.terminalVisible == true

    private fun saveKeyboardChoice(write: suspend PreferenceStore.() -> Unit) {
        val store = preferenceStore
        val save = SettingsWrites.shared.enqueue(TAG) { store.write() }
        // The write outlives this panel. Only a visible, surviving panel needs to roll back.
        scope.launch {
            if (save.await().isFailure && viewVisible) {
                if (currentPhase is InputPhase.Capturing) refreshModeAfterStop = true
                else refreshExternalMode()
            }
        }
    }

    fun handleAction(action: InputAction) {
        if (action is InputAction.CancelOperation) {
            if (processingQueue.cancelLatest() && currentPhase is InputPhase.Failed) {
                moveTo(InputPhase.Ready)
            }
            return
        }
        microphoneRevision++
        if (settingsUnavailable && currentPhase !is InputPhase.Capturing) {
            // A tap retries the settings read. Require a fresh gesture for the recovered route.
            if (!preferenceLoader.isLoading) loadPreferences()
            return
        }
        when (currentPhase) {
            is InputPhase.Ready -> when (action) {
                InputAction.ToggleCapture -> beginCaptureIfAllowed()
                InputAction.CancelOperation -> {}
            }
            is InputPhase.Capturing -> when (action) {
                InputAction.ToggleCapture -> finishCaptureAndEnqueue()
                InputAction.CancelOperation -> {}
            }
            is InputPhase.Failed -> {
                moveTo(InputPhase.Ready)
                if (action is InputAction.ToggleCapture) beginCaptureIfAllowed()
            }
        }
    }

    fun pressMicrophone() {
        val before = currentPhase
        if (before !is InputPhase.Capturing) handleAction(InputAction.ToggleCapture)
        microphonePress.press(before, currentPhase)
    }

    fun releaseMicrophone(longPress: Boolean) {
        if (microphonePress.shouldFinish(currentPhase, longPress)) {
            microphoneRevision++
            finishCaptureAndEnqueue()
        }
    }

    fun cancelMicrophonePress() {
        if (microphonePress.shouldDiscard(currentPhase)) {
            microphoneRevision++
            captureIdentity?.let { processingQueue.releaseReservation(it) }
            cancelCapture()
        }
    }

    /** A mic tap. Stopping a recording is never blocked, only starting one where voice is off. */
    private fun beginCaptureIfAllowed() {
        if (!voiceAllowed()) {
            onVoiceBlocked()
            return
        }
        beginCapture()
    }

    private fun hasMicPermission(): Boolean =
        disclosureReady && ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * [preview] streams the local draft even when the keyboard preview preference is off.
     * [localEditingGrant] keeps an external/caller-owned dictation on the raw transcript.
     * [enableSilenceAutoStop] is off for external dictation, which ends only on Stop or Cancel.
     */
    fun beginCapture(
        userInitiated: Boolean = true,
        preview: Boolean = false,
        localEditingGrant: Boolean = true,
        enableSilenceAutoStop: Boolean = true
    ) {
        if (settingsUnavailable || capture.isActive || currentPhase is InputPhase.Capturing || isCaptureLoading()) return
        if (!hasMicPermission()) {
            moveTo(InputPhase.Failed(R.string.error_mic_permission))
            if (userInitiated) onPermissionNeeded()
            return
        }
        var loaded = preferences?.takeIf { !preferenceLoader.isLoading }
        if (combined && !isLocalEnabled() && loaded != null) {
            // Saving a provider precedes its test. Never record for a pending or rejected profile.
            if (!DictationMode.serverReady(loaded, connectionChecks)) {
                moveTo(InputPhase.Failed(if (loaded.speechAuthConfigured) R.string.guide_save
                    else R.string.error_api_key_missing))
                if (userInitiated) onApiKeyNeeded()
                return
            }
            loaded = withCheckedBackup(loaded)
        }
        val displayedEditing = if (localEditingGrant) {
            localEditing()?.takeIf { it.localConsent == shownConsent() }
        } else null
        val destination = CaptureDestination.pin(onDevice, loaded, combined, ServiceLocator.expectsLocalEngine,
            displayedEditing)
        if (destination == null && !isLocalEnabled()) return // The provider is still loading.
        if (destination == null || (destination.local == null && loaded?.speechAuthConfigured == false)) {
            DiagnosticLog.record(TAG, "beginCapture: speech recognition not configured")
            moveTo(InputPhase.Failed(missingRecognitionMessage()))
            if (userInitiated) onApiKeyNeeded()
            return
        }

        DiagnosticLog.record(TAG, "beginCapture")
        val pauseMs = (preferences?.silenceAutoStopPauseMs ?: SilenceAutoStopSettings.DEFAULT_PAUSE_MS).toLong()
        val now = SystemClock.elapsedRealtime()
        val route = destination.local
        val early = route?.let { onDevice?.beginEarly(it, preview) }
        val editor = DictationOrigin(
            editorSessionToken(),
            captureAnchor(early?.hasPreview == true || destination.localEditing != null)
        )
        val began = run {
            val endpointer = SpeechProbabilityEndpointer(pauseMs, now, silenceAutoStopEnabled && enableSilenceAutoStop)
            speechEndpointer = endpointer
            // Each recording owns its recurrent model state. Creation and inference stay on the
            // analysis worker; the recorder writes independently even while the model warms up.
            var detector: SileroVoiceDetector? = null
            var nextDiagnosticAt = 0L
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            capture.beginPcm(
                maxDurationSeconds = if (route != null) OnDeviceSpeech.MAX_SECONDS else null,
                onWritten = early?.let { it::progress },
                onAmplitude = onAmplitude,
                onPcm = { samples, count, observedAt ->
                    val current = detector ?: SileroVoiceDetector.create(context).also { detector = it }
                    current.accept(samples, count, observedAt) { probability, frameAt ->
                        endpointer.quietEvidence.onProbability(probability)
                        main.post {
                            if (speechEndpointer === endpointer) {
                                endpointer.onProbability(probability, frameAt)
                                if (frameAt >= nextDiagnosticAt) {
                                    DiagnosticLog.record("SpeechDetector", "probability=${(probability * 1000).toInt()} " +
                                        "enabled=$silenceAutoStopEnabled frameMs=$frameAt")
                                    nextDiagnosticAt = frameAt + 1_000
                                }
                                if (captureIdentity != null && currentPhase is InputPhase.Capturing &&
                                    !microphonePress.holds(currentPhase) &&
                                    endpointer.shouldStop(SystemClock.elapsedRealtime())
                                ) {
                                    DiagnosticLog.record(TAG, "Auto-stop after speech detector pause")
                                    finishCaptureAndEnqueue(FinishReason.SILENCE)
                                }
                            }
                        }
                    }
                    endpointer.quietEvidence.onChunkProcessed(count)
                },
                onClosed = { detector?.close(); detector = null },
                onUnexpectedStop = {
                    if (speechEndpointer === endpointer && captureIdentity != null &&
                        currentPhase is InputPhase.Capturing
                    ) finishCaptureAndEnqueue()
                }
            )
        }
        if (!began) {
            early?.cancel()
            speechEndpointer = null
            moveTo(InputPhase.Failed(R.string.error_mic_unavailable))
            return
        }
        captureAutoSendRequest = createAutoSendRequest(
            !preferenceLoader.isLoading && preferences?.autoSendAfterSilenceEnabled == true &&
                (route == null || localEditing() == null || destination.localEditing != null) &&
                silenceAutoStopEnabled && (route != null || !toggles.terminalActive)
        )
        lateinit var identity: ProcessingQueue.WorkIdentity
        identity = processingQueue.reserveDictation(local = route != null) {
            if (captureIdentity == identity) cancelCapture()
        }
        captureIdentity = identity
        captureDestination = destination
        earlyRecognition = early
        if (route != null) {
            localLimit = scope.launch {
                // Allow a second for the last PCM buffer and timer scheduling.
                delay((OnDeviceSpeech.MAX_SECONDS - 1) * 1000L)
                if (captureIdentity == identity) finishCaptureAndEnqueue()
            }
        }
        captureContextToken = if (route == null) processingQueue.capturePostProcessingContextToken() else null
        captureEditor = editor
        // Keep capture immediate and intact: no delay or trimming of the user's first syllable.
        recordingFeedback.started(
            soundsEnabled = !preferenceLoader.isLoading && preferences?.recordingSoundsEnabled == true,
            hapticsEnabled = !preferenceLoader.isLoading && preferences?.microphoneHapticsEnabled == true
        )
        moveTo(InputPhase.Capturing(SystemClock.elapsedRealtime()))
        onCaptureWorkId(identity.workId)
        early?.draft?.let { words ->
            draftJob = scope.launch {
                words.collect { if (earlyRecognition === early) onDraft(it) }
            }
        }
    }

    private fun enqueueSnapshot(prefs: UserPreferences) = KeyboardSnapshot(
        prefs, ppPreferences, toggles, vocabulary, textDictionary
    )

    enum class FinishReason { MANUAL, SILENCE }

    fun finishCaptureAndEnqueue(reason: FinishReason = FinishReason.MANUAL) {
        val quietEvidence = speechEndpointer?.quietEvidence
        speechEndpointer = null
        val identity = captureIdentity ?: return
        captureIdentity = null
        val early = earlyRecognition
        earlyRecognition = null
        early?.stop()
        val destination = checkNotNull(captureDestination)
        val route = destination.local
        captureDestination = null
        localLimit?.cancel()
        localLimit = null
        val contextToken = captureContextToken
        captureContextToken = null
        val editor = checkNotNull(captureEditor)
        captureEditor = null
        val autoSendRequest = captureAutoSendRequest?.takeIf {
            reason == FinishReason.SILENCE && silenceAutoStopEnabled && !preferenceLoader.isLoading &&
                preferences?.autoSendAfterSilenceEnabled == true && (route != null || !toggles.terminalActive)
        }
        if (autoSendRequest == null) captureAutoSendRequest?.cancel()
        captureAutoSendRequest = null
        val pending = capture.finalizeAsync()
        recordingFeedback.stopped()
        val snapshot = preferences?.takeIf { !preferenceLoader.isLoading }?.let { enqueueSnapshot(it) }
        var handoverJob: Job? = null
        if (!processingQueue.updateReservation(identity) {
                early?.cancel()
                pending.cancel()
                handoverJob?.cancel()
            }) {
            early?.cancel()
            pending.cancel()
            moveTo(InputPhase.Ready)
            onCaptureLost()
            return
        }
        // Stopping relinquishes the microphone immediately. Closing the WAV header and analysis
        // happens off Main; neither an IME rebuild nor the next capture owns this handed-off file.
        moveTo(InputPhase.Ready)
        handoverJob = captureHandovers.reserve {
            var transferred = false
            var ownedFile: File? = null
            var prepared: PreparedUploadAudio? = null
            try {
                val file = pending.result.await()
                if (file == null) {
                    autoSendRequest?.cancel()
                    processingQueue.invalidatePendingAutoSend("empty_capture")
                    processingQueue.releaseReservation(identity)
                    DiagnosticLog.record(TAG, "finishCapture: nothing usable captured (${pending.durationMs}ms)")
                    onCaptureLost()
                    return@reserve
                }
                ownedFile = file
                early?.finalized()
                currentCoroutineContext().ensureActive()
                val current = snapshot ?: loadEnqueueSnapshotUntilAvailable()
                val readySnapshot = current.copy(
                    prefs = destination.preferencesAtStop(current.prefs),
                    postProcessing = destination.postProcessing(current.postProcessing)
                )
                currentCoroutineContext().ensureActive()
                prepared = UploadAudioEncoder.prepare(file, readySnapshot.prefs.keyboardAudioUploadFormat)
                currentCoroutineContext().ensureActive()
                val quietRecording = quietEvidence?.coversFinalizedPcm(file) == true
                val upload = prepared.file
                DiagnosticLog.record(TAG, "finishCapture, file=${upload.name}, size=${upload.length()}, dur=${pending.durationMs}ms")
                enqueue(upload, pending.durationMs, quietRecording, readySnapshot,
                    contextToken, editor, identity, autoSendRequest, route, early, destination.localEditing)
                transferred = true
                prepared.markEnqueued()
                ownedFile = null // The process-wide queue now owns it.
            } catch (cancelled: CancellationException) {
                pending.cancel()
                prepared?.cancel()
                ownedFile?.delete()
                processingQueue.releaseReservation(identity)
                throw cancelled
            } catch (error: Exception) {
                // Keep the source file for diagnosis rather than silently deleting usable audio.
                prepared?.retainSource()
                autoSendRequest?.cancel()
                processingQueue.invalidatePendingAutoSend("capture_handover_failed")
                processingQueue.releaseReservation(identity)
                DiagnosticLog.recordFailure(TAG, "Capture handover failed; source retained", error)
                onCaptureLost()
            } finally {
                if (!transferred) early?.cancel()
            }
        }
        checkNotNull(handoverJob).start()
    }

    /** A detached recording must not mutate a newer view's live settings while waiting for disk. */
    private suspend fun loadEnqueueSnapshotUntilAvailable(): KeyboardSnapshot {
        var retryDelayMs = 250L
        while (true) {
            currentCoroutineContext().ensureActive()
            try {
                // This delayed read can observe opt-in granted after recording stopped.
                val snapshot = loadKeyboardSnapshot()
                return snapshot.copy(prefs = snapshot.prefs.copy(backupProfile = null))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                DiagnosticLog.recordFailure(TAG, "Capture waiting for saved settings", error)
                delay(retryDelayMs)
                retryDelayMs = (retryDelayMs * 2).coerceAtMost(5_000)
            }
        }
    }

    private fun enqueue(
        file: File, durationMs: Long, quietRecording: Boolean, snapshot: KeyboardSnapshot,
        contextToken: Long?, editor: DictationOrigin,
        identity: ProcessingQueue.WorkIdentity, autoSendRequest: AutoSendPolicy.Request?,
        route: OnDeviceSpeech.Route?, early: OnDeviceSpeech.Early?, localEditing: PostProcessingPreferences?
    ) {
        val prefs = snapshot.prefs
        if (route == null && !prefs.speechAuthConfigured && currentPhase !is InputPhase.Capturing) {
            // Still queued: the queue parks it as "needs attention", so the recording survives
            // until a key is entered and resend is tapped.
            moveTo(InputPhase.Failed(R.string.error_api_key_missing))
        }

        val language = prefs.effectiveLanguage
        val config = if (route != null) TranscriptionConfig(
            apiKey = "", endpoint = OnDeviceSpeech.ENDPOINT, model = route.model, language = route.language,
            prompt = "", recordingDurationMs = durationMs, quietRecording = quietRecording,
            candidates = route.candidates
        ) else TranscriptionConfig(
            apiKey = prefs.apiKey,
            authMode = prefs.authMode,
            privateCa = prefs.privateCa,
            endpoint = prefs.endpoint,
            model = prefs.model,
            language = language,
            prompt = WhisperPromptBuilder.build(
                TranscriptionLocale.promptFor(language, prefs.prompt), snapshot.vocabulary
            ),
            vocabulary = snapshot.vocabulary,
            recordingDurationMs = durationMs,
            quietRecording = quietRecording
        )

        // Snapshot current post-processing state at enqueue time
        val ppEnabled = route == null && snapshot.postProcessing?.enabled == true
        val s = snapshot.toggles
        val item = ProcessingQueue.QueueItem(
            earlyRecognition = early,
            localEditing = localEditing,
            audioFile = file,
            transcriptionConfig = config,
            endpointProfileId = prefs.endpointProfileId,
            backupProfile = prefs.backupProfile.takeIf { route == null },
            addTrailingSpace = prefs.addTrailingSpace,
            singleWordStripPunctuation = prefs.singleWordStripPunctuation,
            vocabulary = snapshot.vocabulary,
            ppPreferences = if (ppEnabled) snapshot.postProcessing else null,
            ppFix = ppEnabled && s.fixActive,
            ppShorten = ppEnabled && s.shortenActive,
            ppEmoji = ppEnabled && s.emojiActive,
            ppRhyme = ppEnabled && s.rhymeActive,
            ppTranslate = ppEnabled && s.translateActive,
            ppTerminal = ppEnabled && snapshot.postProcessing?.terminalVisible == true && s.terminalActive,
            contextToken = contextToken,
            editorSessionToken = editor.session,
            anchor = editor.anchor,
            autoSendRequest = autoSendRequest,
            workId = identity.workId,
            createdAt = identity.createdAt,
            postProcessingVocabulary = snapshot.dictionary.postProcessingVocabulary,
            replacementRules = snapshot.dictionary.replacementRules
        )
        processingQueue.enqueue(item)
    }

    /** Cancel only the current recording; the queue keeps processing. */
    private fun abandonEarlyRecognition() {
        earlyRecognition?.cancel()
        earlyRecognition = null
        localLimit?.cancel()
        localLimit = null
        captureDestination = null
    }

    private fun cancelCapture() {
        speechEndpointer = null
        abandonEarlyRecognition()
        captureIdentity = null
        captureContextToken = null
        captureEditor = null
        captureAutoSendRequest?.cancel()
        captureAutoSendRequest = null
        if (capture.isActive) {
            capture.abort()
        }
        recordingFeedback.stopped()
        moveTo(InputPhase.Ready)
    }

    /** Cancel everything: current recording + the entire queue. */
    fun cancelAll() {
        abandonEarlyRecognition()
        speechEndpointer = null
        captureIdentity?.let { processingQueue.releaseReservation(it) }
        captureIdentity = null
        captureContextToken = null
        captureEditor = null
        captureAutoSendRequest?.cancel()
        captureAutoSendRequest = null
        if (capture.isActive) {
            capture.abort()
        }
        recordingFeedback.stopped()
        processingQueue.cancelPending()
        moveTo(InputPhase.Ready)
    }

    /**
     * Graceful shutdown: if recording is active, finalize and enqueue it.
     * The queue keeps processing in background and saves results if the original editor is gone.
     */
    fun gracefulShutdown() {
        microphoneRevision++
        if (currentPhase is InputPhase.Capturing) {
            finishCaptureAndEnqueue()
        }
        // Don't cancel the queue — let it finish in background
    }

    fun destroy() {
        stopObservingMode?.invoke()
        abandonEarlyRecognition()
        invalidateAutoSend()
        speechEndpointer = null
        // Releases only a capture still in progress; files already handed to the queue are its own.
        captureIdentity?.let { processingQueue.releaseReservation(it) }
        captureIdentity = null
        captureContextToken = null
        captureEditor = null
        capture.release()
        recordingFeedback.stopped()
        // The queue is a process-wide singleton — never destroy it here, just stop receiving its
        // callbacks. Parked recordings and in-flight work survive this input view.
        processingQueue.unbindListener(queueListener)
        scope.cancel()
    }

    private fun moveTo(phase: InputPhase) {
        if (phase !is InputPhase.Capturing && draftJob != null) {
            draftJob?.cancel()
            draftJob = null
            onDraft(null)
        }
        currentPhase = phase
        onPhaseChanged(phase)
        if (refreshModeAfterStop && phase !is InputPhase.Capturing) {
            refreshModeAfterStop = false
            refreshExternalMode()
        }
    }
}
