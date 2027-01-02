package com.tyraen.voicekeyboard.feature.ime

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.ImageButton
import android.widget.ArrayAdapter
import android.widget.ListPopupWindow
import android.widget.ListView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.WindowInsetsControllerCompat
import com.tyraen.voicekeyboard.BuildConfig
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.locale.LocalLanguageNames
import com.tyraen.voicekeyboard.app.ServiceLocator
import com.tyraen.voicekeyboard.core.config.AdvancedPreferences
import com.tyraen.voicekeyboard.core.config.ThemeManager
import com.tyraen.voicekeyboard.core.locale.InterfaceLanguageManager
import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import com.tyraen.voicekeyboard.core.logging.DiagnosticLog
import com.tyraen.voicekeyboard.feature.audio.MicrophoneCaptureSession
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.feature.setup.MicrophonePermissionActivity
import com.tyraen.voicekeyboard.feature.setup.SetupActivity
import com.tyraen.voicekeyboard.feature.setup.SettingsMode
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

class DictationInputMethod : InputMethodService() {

    companion object {
        private const val TAG = "DictationIME"
        private val editorSessionSequence = AtomicLong()
        private const val FAILURE_DISPLAY_MS = 900L
        private const val FORCED_START_RETRY_MS = 150L
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(InterfaceLanguageManager.applyTo(newBase))
    }

    // The localized base context above hands out a LayoutInflater bound to itself. The platform
    // inflates the IME's own navigation bar (gesture navigation) with LayoutInflater.from(this), and
    // its back key only acts when its context is this InputMethodService, so the nav-bar hide button
    // silently did nothing. Hand out an inflater bound to the service instead.
    private val serviceInflater by lazy { LayoutInflater.from(baseContext).cloneInContext(this) }

    override fun getSystemService(name: String): Any? =
        if (name == LAYOUT_INFLATER_SERVICE) serviceInflater else super.getSystemService(name)

    private lateinit var panel: InputPanelController
    private lateinit var compactTerminalPanel: CompactTerminalPanel
    private val advancedPreferences by lazy { AdvancedPreferences(this) }
    private lateinit var orchestrator: InputOrchestrator
    // External RECOGNIZE_SPEECH handoff: the normal panel is detached while this session runs.
    private var normalKeyboardDetached = false
    private var forcedSessionId: Long? = null
    private var forcedViewSessionId: Long? = null
    private var forcedPanel: ForcedDictationPanel? = null
    private var forcedOrchestrator: InputOrchestrator? = null
    private var forcedStartRequested = false
    private var forcedPrefsLoaded = false
    private var forcedWorkId: String? = null
    private var forcedRestoring = false
    private var forcedRestoreRunnable: Runnable? = null
    private var forcedPendingSwitch: String? = null
    private var forcedPreviousImeId: String? = null
    private var forcedRestoreAttempts = 0
    private var forcedViewAttached = false
    private val forcedRestoreCheck = object : Runnable {
        override fun run() {
            val target = forcedPendingSwitch ?: return
            val selected = ExternalDictationRestore.selectedIme(this@DictationInputMethod)
            if (!ExternalDictationRules.shouldVerifyRestore(selected, packageName)) {
                forcedPendingSwitch = null
                forcedRestoreAttempts = 0
                // The switch or fallback setting write moved the selection away. If this service
                // instance is somehow still showing the forced view, put the normal panel back.
                if (forcedViewAttached && keyboardVisible && isInputViewShown) {
                    DiagnosticLog.record(TAG, "Forced restore selected away; showing normal panel")
                    showNormalKeyboardAfterExternal()
                }
                return
            }
            DiagnosticLog.record(TAG, "Forced restore: still own attempt=$forcedRestoreAttempts")
            if (forcedRestoreAttempts == 0) {
                forcedRestoreAttempts = 1
                // The platform reported a switch that did not happen: write the secure setting.
                val written = ExternalDictationRestore.restoreSettingIfStillOwn(
                    this@DictationInputMethod, target
                )
                DiagnosticLog.record(TAG, "Forced restore fallback written=$written")
                mainHandler.postDelayed(this, ReturnToPreviousKeyboard.VERIFY_DELAY_MS)
            } else {
                forcedPendingSwitch = null
                forcedRestoreAttempts = 0
                // Still selected after the fallback: never leave the forced panel in place.
                DiagnosticLog.record(TAG, "Forced restore failed; recovering normal panel")
                showNormalKeyboardAfterExternal()
            }
        }
    }
    private val forcedStartRetry = Runnable {
        val id = forcedSessionId ?: return@Runnable
        if (!forcedRestoring) maybeStartForcedCapture(id)
    }
    private lateinit var keystrokes: KeystrokeDispatcher
    private var pendingTranscriptsPanel: PendingTranscriptsPanel? = null
    private var quickCorrectionPanel: QuickCorrectionPanel? = null
    private var choiceMenu: ListPopupWindow? = null
    private var languageNotice: Toast? = null
    private var textActionsPanel: SelectedTextActionsPanel? = null
    private var experimentsBar: View? = null
    private var quickCorrectionButton: View? = null
    private var textActionsButton: View? = null
    private var editorSessionToken: Long? = null
    private val dictationPosition = DictationPosition()
    private val autoSendPolicy = AutoSendPolicy()
    private data class AutoSendCapture(
        val request: AutoSendPolicy.Request,
        val connection: InputConnection,
        val editorToken: Long,
        val route: SendRouteResolver.Route
    )
    private var autoSendCapture: AutoSendCapture? = null
    private var currentTheme: String = ""
    private var currentUiLanguage: String = ""
    private var clipboardListener: ClipboardManager.OnPrimaryClipChangedListener? = null
    private var clipboardInputViewStarted = false
    private var keyboardVisible = false
    private var returningFromModeSetup = false
    private var hidingWindow = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastDictationInserted = false
    private var savedResultSinceShown = false
    private val returnCheck = Runnable { returnToPreviousKeyboardIfDone() }
    private val switchCheck = Runnable { recoverIfSwitchDidNotHappen() }
    private var hideIfSwitchFails = false

    override fun onCreate() {
        super.onCreate()
        ExternalDictationSession.addListener(externalSessionListener)
    }

    private val externalSessionListener = ExternalDictationSession.Listener { state ->
        if (state == null) {
            // A session can disappear through timeout before or after this service attaches. If the
            // forced panel is up, run the same verified restore path as an explicit finish.
            val id = forcedSessionId
            if (id != null && !forcedRestoring) {
                performForcedRestore(id, forcedPreviousImeId)
                return@Listener
            }
            // The forced view was built for an ARMED session that timed out before activation.
            if (id == null && forcedViewSessionId != null) {
                resetForcedView()
                showNormalKeyboardAfterExternal()
            }
            return@Listener
        }
        if (forcedSessionId == state.id) return@Listener
        if (state.stage == ExternalDictationStage.RESTORING || state.stage == ExternalDictationStage.ENDED) {
            return@Listener
        }
        // Usually the platform switches to this IME and starts it; the listener covers the case
        // where Voice Keyboard is already the default keyboard and its service is still alive.
        val selected = ExternalDictationRestore.selectedIme(this)
        if (ExternalDictationRules.isOwnIme(selected, packageName, ownImeId())) {
            attachExternalSession(state, rebuild = forcedViewSessionId != state.id)
        }
    }

    private fun ownImeId(): String =
        ComponentName(this, DictationInputMethod::class.java).flattenToShortString()

    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onEvaluateInputViewShown(): Boolean =
        forcedSessionId != null || forcedViewSessionId != null || ExternalDictationSession.current != null ||
            super.onEvaluateInputViewShown()

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if ((forcedSessionId != null || forcedViewSessionId != null) && keyCode == KeyEvent.KEYCODE_BACK) {
            if (event?.repeatCount == 0) cancelForcedSession()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        // Consume Back in forced mode; the default InputMethodService handler hides the keyboard.
        if ((forcedSessionId != null || forcedViewSessionId != null) && keyCode == KeyEvent.KEYCODE_BACK) return true
        return super.onKeyUp(keyCode, event)
    }

    override fun hideWindow() {
        hidingWindow = true
        try {
            super.hideWindow()
        } finally {
            hidingWindow = false
        }
    }

    override fun onConfigureWindow(win: Window, isFullscreen: Boolean, isCandidatesOnly: Boolean) {
        // Android can request one last resize during hide, after removing the IME window.
        // The initial show also configures an unattached window and needs the normal layout.
        if (hidingWindow && win.peekDecorView()?.isAttachedToWindow != true) return
        try {
            super.onConfigureWindow(win, isFullscreen, isCandidatesOnly)
        } catch (e: IllegalArgumentException) {
            val origin = e.stackTrace.firstOrNull()
            if (!hidingWindow || origin?.className != "android.view.WindowManagerGlobal" ||
                origin.methodName != "findViewLocked") throw e
            DiagnosticLog.record(TAG, "Skipped final resize of detached keyboard window")
        }
    }

    override fun onCreateInputView(): View {
        DiagnosticLog.record(TAG, "onCreateInputView")
        val session = ExternalDictationSession.current
        if (session != null && session.stage != ExternalDictationStage.RESTORING &&
            session.stage != ExternalDictationStage.ENDED
        ) {
            DiagnosticLog.record(TAG, "onCreateInputView external stage=${session.stage}")
            return createForcedInputView(session)
        }
        return createInputView()
    }

    /** Removing the old button can synchronously cancel its pointer before detach. */
    private fun finishHeldMicrophone() {
        if (!normalKeyboardDetached && ::orchestrator.isInitialized) {
            orchestrator.releaseMicrophone(longPress = true)
        }
    }

    private fun createInputView(): View {
        normalKeyboardDetached = false
        forcedViewAttached = false
        choiceMenu?.dismiss()
        stopClipboardMonitor()
        invalidateAutoSend()
        finishHeldMicrophone()
        quickCorrectionPanel?.destroy()
        quickCorrectionPanel = null
        textActionsPanel?.destroy()
        textActionsPanel = null
        pendingTranscriptsPanel?.destroy()
        pendingTranscriptsPanel = null
        if (::keystrokes.isInitialized) keystrokes.stopBackspaceRepeat()
        // Releasing the previous orchestrator unbinds it from the shared queue and frees its mic
        // session. The queue itself (and any parked recordings) is process-wide and survives this.
        // The rebuild runs on every configuration change (rotation, dark mode, font size) without
        // onWindowHidden, so a recording in progress is queued first; the new orchestrator binds to
        // the queue at once and types the text as usual.
        if (::orchestrator.isInitialized) {
            orchestrator.gracefulShutdown()
            orchestrator.destroy()
        }

        currentTheme = ThemeManager.current(this)
        currentUiLanguage = InterfaceLanguageManager.resolveActive(this)
        val themedContext = ThemeManager.applyToContext(InterfaceLanguageManager.applyTo(this))
        val fullPanel = LayoutInflater.from(themedContext).inflate(R.layout.input_panel, null) as ConstraintLayout
        compactTerminalPanel = CompactTerminalPanel(fullPanel)
        val view = compactTerminalPanel.root
        val draft = LiveDraftPanel(themedContext)
        val keyboard = LinearLayout(themedContext).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = themedContext.resources.configuration.layoutDirection
            setBackgroundColor(ContextCompat.getColor(context, R.color.keyboard_bg))
            addView(draft, -1, -2)
            addView(view, -1, -2)
        }
        // The IME window can retain its original direction after an in-app language change.
        view.layoutDirection = themedContext.resources.configuration.layoutDirection
        matchNavigationBarToPanel(themedContext)

        val voicePanel = InputPanelController(view)
        panel = voicePanel
        // A sheet can occlude the status without changing TextView.isShown. Check again
        // when the sheet closes, including when a setting changed underneath it.
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener, ViewTreeObserver.OnPreDrawListener {
            override fun onViewAttachedToWindow(v: View) = v.viewTreeObserver.addOnPreDrawListener(this)
            override fun onViewDetachedFromWindow(v: View) = v.viewTreeObserver.removeOnPreDrawListener(this)
            override fun onPreDraw(): Boolean {
                if (keyboardVisible && panel === voicePanel && voicePanel.needsRecipient &&
                    !compactTerminalPanel.hasVisibleSheet) voicePanel.checkVisibleRecipient()
                return true
            }
        })
        panel.modeKey.setOnClickListener { showDictationMenu(it) }
        keystrokes = KeystrokeDispatcher { currentInputConnection }

        orchestrator = InputOrchestrator(
            context = themedContext,
            preferenceStore = ServiceLocator.preferenceStore,
            processingQueue = ServiceLocator.transcriptionQueue,
            capture = MicrophoneCaptureSession(this),
            editorSessionToken = { editorSessionToken },
            captureAnchor = { requireSelection -> dictationPosition.capture(dictationTarget(), requireSelection) },
            onPositionLost = {
                savedResultSinceShown = true
                suspendAutomaticReturn()
            },
            dictationTarget = ::dictationTarget,
            onTerminalTextReady = { text ->
                val inserted = keyboardVisible && keystrokes.insertTerminalText(text, dictationPosition)
                scheduleReturnToPreviousKeyboard(inserted)
                inserted
            },
            onCommandSaved = { id ->
                suspendAutomaticReturn()
                savedResultSinceShown = true
                // A saved result must prevent auto-return even during the next recording.
                if (keyboardVisible && orchestrator.currentPhase !is InputPhase.Capturing &&
                    quickCorrectionPanel?.visible != true && textActionsPanel?.isVisible != true
                ) {
                    pendingTranscriptsPanel?.reviewCommand(id)
                }
            },
            createAutoSendRequest = { enabled -> prepareAutoSend(enabled) },
            invalidateAutoSend = { invalidateAutoSend() },
            onTextReady = { text, addTrailingSpace, originSessionToken, autoSendRequest ->
                acceptDictation(text, addTrailingSpace, originSessionToken, autoSendRequest)
            },
            onPhaseChanged = { phase ->
                view.keepScreenOn = orchestrator.shouldKeepScreenOn
                refreshModeKey()
                if (phase is InputPhase.Capturing) choiceMenu?.dismiss()
                panel.transitionTo(phase)
                quickCorrectionPanel?.showRecording(phase is InputPhase.Capturing)
                if (orchestrator.isLocalEnabled()) {
                    panel.btnLanguage.isEnabled = phase !is InputPhase.Capturing
                }
            },
            onAmplitude = voicePanel::onAmplitude,
            onDraft = { value ->
                if (quickCorrectionPanel?.showDraft(value) == true) draft.render(null)
                else draft.render(value)
            },
            onQueueCountChanged = { count ->
                panel.updateQueueCount(count)
                quickCorrectionPanel?.showQueue(count)
                // A queue that drains without a delivery (a blank transcript, say) gets the check too.
                if (count == 0) postReturnCheck()
            },
            onProcessingPhaseChanged = { phase -> panel.updateProcessingPhase(phase) },
            onSpeechRouteChanged = panel::updateSpeechRoute,
            onEmptyLocalDictation = {
                if (isInputViewShown && choiceMenu?.isShowing != true && !compactTerminalPanel.hasVisibleSheet) {
                    panel.showEmptyLocalDictation()
                }
            },
            onFailedCountChanged = { count -> panel.updateFailedCount(count) },
            onCancellableWorkChanged = { available -> panel.updateCancellableWork(available) },
            shownConsent = {
                val letters = quickCorrectionPanel
                when {
                    !keyboardVisible || panel !== voicePanel -> null
                    letters?.visible == true -> letters.heldRecipient
                    compactTerminalPanel.hasVisibleSheet -> null
                    else -> voicePanel.displayedConsent
                }
            },
            afterRecipientShown = { start ->
                // Auto-record must let the status render before pinning the destination.
                voicePanel.refreshIdleStatus()
                view.doOnPreDraw {
                    view.post { if (panel === voicePanel && view.isShown && !compactTerminalPanel.hasVisibleSheet) start() }
                }
                view.invalidate()
            },
            onPreferencesLoaded = {
                // A manual recording can start while the saved setting is still loading.
                view.keepScreenOn = orchestrator.shouldKeepScreenOn
                panel.renderSilenceAutoStop(orchestrator.isSilenceAutoStopEnabled())
                panel.setCaptureLoading(orchestrator.isCaptureLoading())
                refreshPostProcessingUI()
                refreshExperimentalControls()
                refreshLanguageKey()
            },
            onPermissionNeeded = { requestMicPermission() },
            voiceAllowed = { !isVoiceBlocked() },
            onVoiceBlocked = { panel.showPasswordFieldNotice() },
            onApiKeyNeeded = {
                if (ServiceLocator.onDeviceSpeech != null) openModeSetup(orchestrator.isLocalEnabled())
                else openSettings()
            },
            onRecordingHaptic = {
                // This view owns the capture. A rebuilt/detached view must not vibrate a newer one.
                if (view.isAttachedToWindow) {
                    view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                }
            }
        )
        orchestrator.viewVisible = keyboardVisible

        orchestrator.loadPreferences()
        panel.setCaptureLoading(orchestrator.isCaptureLoading())
        wireControls(view)
        applyFieldToPanel(currentInputEditorInfo)
        pendingTranscriptsPanel = PendingTranscriptsPanel(
            view,
            ServiceLocator.pendingTranscriptStore,
            savedActionsPosition = ServiceLocator.preferenceStore.savedActionsPosition,
            isTerminalTarget = ::isTerminalTarget,
            onOpening = {
                // Stop a live microphone and revoke any delayed start/send before covering its controls.
                suspendAutomaticReturn()
                orchestrator.gracefulShutdown()
            },
            onInsert = { transcript ->
                beforeManualEdit()
                val targetSessionToken = editorSessionToken
                fun stillValid() = targetSessionToken != null && targetSessionToken == editorSessionToken &&
                    keyboardVisible && !isVoiceBlocked() && transcript.canInsertInto(isTerminalTarget())
                if (transcript.terminal || isTerminalTarget()) {
                    stillValid() && keystrokes.insertTerminalText(transcript.text)
                } else {
                    keystrokes.insertDictation(transcript.text, transcript.addTrailingSpace, canInsert = ::stillValid)
                }
            },
            onNotice = { message -> Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
        )
        textActionsPanel = SelectedTextActionsPanel(
            root = view,
            inputConnection = { currentInputConnection },
            editorInfo = { currentInputEditorInfo },
            editorSession = { editorSessionToken },
            allowed = { keyboardVisible && !isVoiceBlocked() && !orchestrator.isLocalEnabled() },
            isTerminalTarget = ::isTerminalTarget,
            onNotice = { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() }
        )
        quickCorrectionPanel = QuickCorrectionPanel(
            root = view,
            onEdit = ::beforeManualEdit,
            getInputConnection = { currentInputConnection },
            getInputType = { currentInputEditorInfo?.inputType ?: InputType.TYPE_NULL },
            getImeOptions = { currentInputEditorInfo?.imeOptions ?: 0 },
            getDictationLanguages = { orchestrator.getLanguageCodes().map(TranscriptionLocale::primaryCode).distinct() },
            isTerminalTarget = ::isTerminalTarget,
            onEnter = { keystrokes.pressEnter(enterFor(currentInputEditorInfo)) },
            onShown = { shown -> if (shown) suspendAutomaticReturn() },
            onNotice = { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() }
        )
        quickCorrectionPanel?.let { letters ->
            if (BuildConfig.COMBINED_KEYBOARD) {
                letters.showQueue(ServiceLocator.transcriptionQueue.pendingCount)
                bindLanguageKey(letters.dictationKey)
                bindMicrophone(letters.microphone, letters)
            }
        }
        refreshLanguageKey()
        textActionsPanel?.onInstructionKeyboardRequested = {
            textActionsPanel?.let { actions ->
                quickCorrectionPanel?.showForInstruction(actions.instructionEditor) { actions.show() }
            }
        }
        refreshExperimentalControls()
        return keyboard
    }

    /**
     * Builds the panel that replaces the normal keyboard while an external RECOGNIZE_SPEECH
     * request runs. The panel is exactly as tall as the keyboard slot captured by the trampoline.
     */
    private fun createForcedInputView(session: ExternalDictationState): View {
        DiagnosticLog.record(TAG, "createForcedInputView stage=${session.stage} height=${session.heightPx}")
        val rebuildingActiveCapture = forcedOrchestrator != null &&
            session.stage == ExternalDictationStage.RECORDING
        choiceMenu?.dismiss()
        stopClipboardMonitor()
        invalidateAutoSend()
        finishHeldMicrophone()
        quickCorrectionPanel?.destroy()
        quickCorrectionPanel = null
        textActionsPanel?.destroy()
        textActionsPanel = null
        pendingTranscriptsPanel?.destroy()
        pendingTranscriptsPanel = null
        if (::keystrokes.isInitialized) keystrokes.stopBackspaceRepeat()
        mainHandler.removeCallbacks(forcedStartRetry)
        forcedRestoreRunnable?.let { mainHandler.removeCallbacks(it) }
        forcedRestoreRunnable = null
        forcedOrchestrator?.let {
            it.gracefulShutdown()
            it.destroy()
        }
        forcedOrchestrator = null
        forcedPanel = null
        if (rebuildingActiveCapture) ExternalDictationSession.stopCapture(session.id)
        if (!normalKeyboardDetached && ::orchestrator.isInitialized) {
            orchestrator.gracefulShutdown()
            orchestrator.destroy()
        }
        normalKeyboardDetached = true
        forcedViewAttached = true

        val themedContext = ThemeManager.applyToContext(InterfaceLanguageManager.applyTo(this))
        val root = LayoutInflater.from(themedContext).inflate(R.layout.ime_external_dictation, null)
        root.layoutDirection = themedContext.resources.configuration.layoutDirection
        if (forcedViewSessionId != session.id) forcedWorkId = null
        if (forcedSessionId != session.id) forcedPreviousImeId = session.previousImeId
        forcedViewSessionId = session.id
        forcedPrefsLoaded = false
        forcedStartRequested = session.started || rebuildingActiveCapture
        val panel = ForcedDictationPanel(
            root,
            onStop = { stopForcedCapture() },
            onCancel = { cancelForcedSession() }
        )
        forcedPanel = panel
        panel.applyHeight(session.heightPx)
        matchNavigationBarToForcedPanel(themedContext)
        val fallbackInset = (6f * root.resources.displayMetrics.density).roundToInt()
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            panel.updateBottomInset(maxOf(bars.bottom, fallbackInset))
            insets
        }
        keystrokes = KeystrokeDispatcher { currentInputConnection }

        val token = session.id
        var createdOrchestrator: InputOrchestrator? = null
        val created = InputOrchestrator(
            context = themedContext,
            preferenceStore = ServiceLocator.preferenceStore,
            processingQueue = ServiceLocator.transcriptionQueue,
            capture = MicrophoneCaptureSession(this),
            editorSessionToken = { editorSessionToken },
            captureAnchor = { requireSelection -> dictationPosition.capture(dictationTarget(), requireSelection) },
            onPositionLost = {},
            // External dictation always targets the ordinary editor; terminal targets fall back to
            // saving the transcript rather than inventing a command.
            dictationTarget = { DictationTarget.EDITOR },
            onTextReady = { text, addTrailingSpace, originToken, _ ->
                acceptForcedDictation(token, text, addTrailingSpace, originToken)
            },
            onPhaseChanged = { phase ->
                if (forcedViewSessionId == token) {
                    createdOrchestrator?.let { root.keepScreenOn = it.shouldKeepScreenOn }
                    when (phase) {
                        is InputPhase.Capturing -> {
                            ExternalDictationSession.startCapture(token)
                            panel.renderCapturing(phase)
                        }
                        is InputPhase.Failed -> {
                            panel.renderFailed(phase.reasonRes)
                            finishForcedSession(token, messageRes = phase.reasonRes)
                        }
                        is InputPhase.Ready -> {
                            // Max-length/unexpected stop leaves RECORDING without the Stop button
                            // path; still treat the capture as finished and transcribing.
                            if (ExternalDictationSession.current?.takeIf { it.id == token }?.stage ==
                                ExternalDictationStage.RECORDING
                            ) {
                                ExternalDictationSession.stopCapture(token)
                                panel.renderTranscribing()
                            }
                        }
                    }
                }
            },
            onAmplitude = { if (forcedViewSessionId == token) panel.onAmplitude() },
            onDraft = { value -> if (forcedViewSessionId == token) panel.renderDraft(value) },
            onQueueCountChanged = {},
            onProcessingPhaseChanged = {},
            onEmptyLocalDictation = {},
            onFailedCountChanged = {},
            onPreferencesLoaded = {
                if (forcedViewSessionId == token) {
                    forcedPrefsLoaded = true
                    maybeStartForcedCapture(token)
                }
            },
            shownConsent = { null },
            onPermissionNeeded = {},
            voiceAllowed = { !isVoiceBlocked() },
            onVoiceBlocked = {},
            onCaptureWorkId = { workId ->
                if (forcedViewSessionId == token || forcedSessionId == token) {
                    forcedWorkId = workId
                    ExternalDictationSession.registerWork(token, workId)
                }
            },
            onLocalWorkEmpty = { workId ->
                if (forcedViewSessionId == token && isForcedWork(token, workId)) {
                    finishForcedSession(token, messageRes = R.string.status_no_text_recognized)
                }
            },
            onWorkFailed = { workId ->
                if (forcedViewSessionId == token && isForcedWork(token, workId)) {
                    finishForcedSession(token, messageRes = R.string.recognition_failed)
                }
            },
            onCaptureLost = {
                if (forcedViewSessionId == token && !forcedRestoring) {
                    finishForcedSession(token, messageRes = R.string.test_status_no_speech)
                }
            },
            onRecordingHaptic = {}
        )
        createdOrchestrator = created
        forcedOrchestrator = created
        created.viewVisible = keyboardVisible
        created.loadPreferences()
        val stageAfter = ExternalDictationSession.current?.takeIf { it.id == token }?.stage
        if (stageAfter == ExternalDictationStage.TRANSCRIBING) panel.renderTranscribing()
        return root
    }

    private fun matchNavigationBarToForcedPanel(themedContext: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val imeWindow = window.window ?: return
        imeWindow.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        imeWindow.navigationBarColor = ContextCompat.getColor(themedContext, R.color.recognition_sheet_bg)
        WindowInsetsControllerCompat(imeWindow, imeWindow.decorView).isAppearanceLightNavigationBars = false
    }

    /** Called when this service starts showing/being told about an armed external request. */
    private fun maybeActivateExternalSession() {
        val state = ExternalDictationSession.current ?: return
        if (forcedSessionId == state.id) return
        if (state.stage == ExternalDictationStage.RESTORING ||
            state.stage == ExternalDictationStage.ENDED
        ) return
        attachExternalSession(state, rebuild = forcedViewSessionId != state.id)
    }

    private fun attachExternalSession(state: ExternalDictationState, rebuild: Boolean) {
        val current = ExternalDictationSession.current?.takeIf { it.id == state.id } ?: return
        val active = if (current.stage == ExternalDictationStage.ARMED) {
            ExternalDictationSession.activate(current.id) ?: return
        } else current
        if (active.stage != ExternalDictationStage.ACTIVE &&
            active.stage != ExternalDictationStage.RECORDING &&
            active.stage != ExternalDictationStage.TRANSCRIBING
        ) return
        forcedSessionId = active.id
        forcedRestoring = false
        forcedPreviousImeId = active.previousImeId
        forcedStartRequested = active.started
        if (rebuild || forcedPanel == null || forcedViewSessionId != active.id) {
            val view = createForcedInputView(active)
            setInputView(view)
            ViewCompat.requestApplyInsets(view)
        }
        // In the already-default case the window may not be shown yet; this asks the platform to
        // show it (onWindowShown then starts the capture).
        if (!keyboardVisible) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) requestShowSelf(0) else showWindow(true)
        }
        if (active.stage == ExternalDictationStage.TRANSCRIBING) forcedPanel?.renderTranscribing()
        maybeStartForcedCapture(active.id)
    }

    private fun maybeStartForcedCapture(token: Long) {
        if (forcedSessionId != token || forcedRestoring) return
        val session = ExternalDictationSession.current?.takeIf { it.id == token } ?: return
        if (session.started || forcedStartRequested) return
        if (!keyboardVisible || !forcedPrefsLoaded) return
        val owner = forcedOrchestrator ?: return
        if (isVoiceBlocked()) {
            finishForcedSession(token, messageRes = R.string.status_password_field)
            return
        }
        if (!owner.isLocalEnabled()) {
            finishForcedSession(token, messageRes = R.string.local_missing_model)
            return
        }
        if (owner.isCaptureLoading()) {
            scheduleForcedStartRetry()
            return
        }
        forcedStartRequested = true
        owner.beginCapture(
            userInitiated = false,
            preview = true,
            localEditingGrant = false,
            enableSilenceAutoStop = false
        )
        if (owner.currentPhase !is InputPhase.Capturing) {
            forcedStartRequested = false
            // A transient guard (for example a still-loading preference read) must not leave the
            // panel idle forever; the session timeout clears it if startup never succeeds.
            if (!forcedRestoring && forcedSessionId == token &&
                ExternalDictationSession.current?.takeIf { it.id == token }?.stage ==
                    ExternalDictationStage.ACTIVE
            ) scheduleForcedStartRetry()
        }
    }

    private fun scheduleForcedStartRetry() {
        mainHandler.removeCallbacks(forcedStartRetry)
        mainHandler.postDelayed(forcedStartRetry, FORCED_START_RETRY_MS)
    }

    private fun stopForcedCapture() {
        val id = forcedSessionId ?: return
        if (forcedRestoring) return
        val owner = forcedOrchestrator ?: return
        if (owner.currentPhase is InputPhase.Capturing) {
            ExternalDictationSession.stopCapture(id)
            forcedPanel?.renderTranscribing()
            owner.handleAction(InputAction.ToggleCapture)
        }
    }

    private fun isForcedWork(token: Long, workId: String): Boolean {
        if (forcedSessionId != token && forcedViewSessionId != token) return false
        val expected = forcedWorkId ?: ExternalDictationSession.current?.takeIf { it.id == token }?.workId
        return expected != null && expected == workId
    }

    private fun acceptForcedDictation(
        token: Long, text: String, addTrailingSpace: Boolean, originSessionToken: Long
    ): Boolean {
        if (forcedSessionId != token || forcedRestoring) return false
        val anchor = dictationPosition.anchor
        val inserted = anchor?.valid != false && originSessionToken == editorSessionToken &&
            quickCorrectionPanel?.finishComposition() != false &&
            keystrokes.insertDictation(text, addTrailingSpace, dictationPosition) {
                anchor?.valid != false && originSessionToken == editorSessionToken &&
                    keyboardVisible && !isVoiceBlocked() && !isTerminalTarget()
            }
        finishForcedSession(token, fromDelivery = true)
        return inserted
    }

    private fun cancelForcedSession() {
        val id = forcedSessionId ?: return
        if (forcedRestoring) return
        val stage = ExternalDictationSession.current?.takeIf { it.id == id }?.stage
        val workId = forcedWorkId ?: ExternalDictationSession.current?.takeIf { it.id == id }?.workId
        when (stage) {
            ExternalDictationStage.RECORDING, ExternalDictationStage.TRANSCRIBING,
            ExternalDictationStage.ACTIVE -> {
                if (workId == null) {
                    finishForcedSession(id)
                } else {
                    val cancelled = ServiceLocator.transcriptionQueue.cancelWork(workId)
                    DiagnosticLog.record(TAG, "Forced cancel stage=$stage cancelled=$cancelled")
                    val stillPending = ServiceLocator.transcriptionQueue.hasWork(workId)
                    if (cancelled || stage != ExternalDictationStage.TRANSCRIBING || !stillPending) {
                        finishForcedSession(id)
                    }
                    // Otherwise a commit is already in flight; onTextReady restores the keyboard.
                }
            }
            else -> finishForcedSession(id)
        }
    }

    private fun cancelForcedWork(id: Long) {
        val session = ExternalDictationSession.current?.takeIf { it.id == id }
        val workId = forcedWorkId ?: session?.workId
        if (workId != null) {
            ServiceLocator.transcriptionQueue.cancelWork(workId)
        } else if (session?.stage == ExternalDictationStage.RECORDING) {
            ServiceLocator.transcriptionQueue.cancelLatest()
        }
    }

    private fun finishForcedSession(token: Long, messageRes: Int? = null, fromDelivery: Boolean = false) {
        if (forcedSessionId != token || forcedRestoring) return
        forcedRestoring = true
        val session = ExternalDictationSession.current?.takeIf { it.id == token }
        val previousImeId = session?.previousImeId ?: forcedPreviousImeId
        DiagnosticLog.record(TAG, "finishForcedSession restore=${previousImeId != null} message=${messageRes != null}")
        if (messageRes != null) {
            forcedPanel?.renderFailed(messageRes)
            Toast.makeText(this, messageRes, Toast.LENGTH_SHORT).show()
        }
        ExternalDictationSession.beginRestore(token)
        val action = Runnable { performForcedRestore(token, previousImeId) }
        forcedRestoreRunnable = action
        // Leave a failure readable for a moment instead of vanishing on the next frame; a
        // delivered transcript waits the usual short pause before switching keyboards.
        val delay = when {
            fromDelivery -> ReturnToPreviousKeyboard.DELAY_MS
            messageRes != null -> FAILURE_DISPLAY_MS
            else -> 0L
        }
        if (delay > 0L) mainHandler.postDelayed(action, delay) else mainHandler.post(action)
    }

    private fun performForcedRestore(token: Long, previousImeId: String?) {
        if (forcedSessionId != token) return
        forcedRestoreRunnable = null
        ExternalDictationSession.finish(token)
        if (previousImeId == null) {
            // Already Voice Keyboard before the request: show the ordinary keyboard panel again.
            resetForcedView()
            showNormalKeyboardAfterExternal()
            return
        }
        // The forced capture and panel are done. Clear them now so a surviving service instance
        // cannot keep stale forced state, then switch and verify (with a Settings fallback).
        clearForcedPanelState()
        mainHandler.removeCallbacks(forcedRestoreCheck)
        val selected = ExternalDictationRestore.selectedIme(this)
        if (!ExternalDictationRules.isOwnIme(selected, packageName, ownImeId())) {
            // The timeout already restored the caller's keyboard or the user picked another one.
            forcedPendingSwitch = null
            forcedRestoreAttempts = 0
            DiagnosticLog.record(TAG, "Forced restore skipped; no longer selected ($selected)")
            if (forcedViewAttached && keyboardVisible && isInputViewShown) {
                showNormalKeyboardAfterExternal()
            }
            return
        }
        forcedPendingSwitch = previousImeId
        forcedRestoreAttempts = 0
        val switched = switchToIme(previousImeId)
        DiagnosticLog.record(TAG, "Forced restore reported=$switched")
        mainHandler.postDelayed(forcedRestoreCheck, ReturnToPreviousKeyboard.VERIFY_DELAY_MS)
    }

    private fun switchToIme(imeId: String): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            switchInputMethod(imeId)
            true
        } else false
    }.onFailure {
        DiagnosticLog.recordFailure(TAG, "Switching back from external dictation failed", it)
    }.getOrDefault(false)

    /** Tears down the forced panel/orchestrator and clears every per-session field. */
    private fun clearForcedPanelState() {
        // Clear identities first so teardown callbacks from the old orchestrator are ignored.
        val owner = forcedOrchestrator
        forcedOrchestrator = null
        forcedPanel = null
        forcedViewSessionId = null
        forcedSessionId = null
        forcedStartRequested = false
        forcedPrefsLoaded = false
        forcedWorkId = null
        forcedRestoring = false
        forcedPreviousImeId = null
        mainHandler.removeCallbacks(forcedStartRetry)
        forcedRestoreRunnable?.let { mainHandler.removeCallbacks(it) }
        forcedRestoreRunnable = null
        owner?.let {
            it.gracefulShutdown()
            it.destroy()
        }
    }

    private fun resetForcedView() {
        forcedPendingSwitch = null
        forcedRestoreAttempts = 0
        mainHandler.removeCallbacks(forcedRestoreCheck)
        clearForcedPanelState()
    }

    private fun showNormalKeyboardAfterExternal() {
        DiagnosticLog.record(TAG, "showNormalKeyboardAfterExternal visible=$keyboardVisible")
        val view = createInputView()
        setInputView(view)
        ViewCompat.requestApplyInsets(view)
        if (keyboardVisible) refreshNormalWindowAfterShown()
    }

    /** Everything the normal keyboard needs once its window is visible (also after the forced panel). */
    private fun refreshNormalWindowAfterShown() {
        // Recreate view if theme changed in settings
        val newTheme = ThemeManager.current(this)
        val newLanguage = InterfaceLanguageManager.resolveActive(this)
        if (newTheme != currentTheme || newLanguage != currentUiLanguage) {
            setInputView(createInputView())
        }

        if (::orchestrator.isInitialized) {
            orchestrator.viewVisible = true
            // Both setup editors require a mic gesture. Search starts on letters when enabled.
            val ownEditor = currentInputEditorInfo?.takeIf { it.packageName == packageName }?.privateImeOptions
            val searching = ownEditor == SettingsMode.LANGUAGE_SEARCH || ownEditor == SettingsMode.SETUP_INPUT
            val skipAutoStart = returningFromModeSetup || searching || ownEditor == SettingsMode.QUICK_EDITOR
            returningFromModeSetup = false
            if (orchestrator.isLocalEnabled()) {
                refreshPostProcessingUI()
                refreshLanguageKey()
            }
            if ((searching || advancedPreferences.lettersFirst) && advancedPreferences.quickCorrectionEnabled) {
                // Starting on letters must never open the microphone behind the keyboard.
                orchestrator.loadPreferences()
                quickCorrectionPanel?.show()
            } else {
                orchestrator.reloadAndAutoStart(allowAutoStart = !skipAutoStart)
            }
            panel.setCaptureLoading(orchestrator.isCaptureLoading())
            refreshModeKey()
            panel.refreshIdleStatus()
        }
        setupClipboardMonitor()
        refreshExperimentalControls()
    }

    private fun handleForcedWindowHidden(id: Long) {
        choiceMenu?.dismiss()
        stopClipboardMonitor()
        invalidateAutoSend()
        super.onWindowHidden()
        keyboardVisible = false
        forcedOrchestrator?.viewVisible = false
        mainHandler.removeCallbacks(returnCheck)
        mainHandler.removeCallbacks(switchCheck)
        mainHandler.removeCallbacks(forcedStartRetry)
        DiagnosticLog.record(TAG, "onWindowHidden forced restoring=$forcedRestoring")
        if (!forcedRestoring) {
            cancelForcedWork(id)
            finishForcedSession(id)
        }
    }

    override fun onStartInput(info: EditorInfo?, restarting: Boolean) {
        if (forcedSessionId != null) {
            if (restarting && !forcedRestoring) {
                // restartInput keeps the same editor; keep its token so an in-flight external
                // dictation can still commit, and do not shut down the capture.
                super.onStartInput(info, restarting)
                return
            }
            val id = forcedSessionId!!
            if (!forcedRestoring) {
                cancelForcedWork(id)
                finishForcedSession(id)
            }
        }
        super.onStartInput(info, restarting)
        dictationPosition.reset(info?.initialSelStart ?: -1, info?.initialSelEnd ?: -1)
        clipboardInputViewStarted = false
        stopClipboardMonitor()
        invalidateAutoSend()
        choiceMenu?.dismiss()
        finishHeldMicrophone()
        quickCorrectionPanel?.stopRepeatingKeys()
        // Even restartInput can represent another DOM field in a browser. Treat replacement
        // editor connections conservatively; recreating just our panel keeps the token intact.
        if (::orchestrator.isInitialized &&
            (orchestrator.hasPreviewOrEditing || (!restarting && editorSessionToken != null))
        ) {
            orchestrator.gracefulShutdown()
        }
        editorSessionToken = editorSessionSequence.incrementAndGet()
        if (::panel.isInitialized) panel.clearSpeechResult()
        pendingTranscriptsPanel?.hide()
        if (quickCorrectionPanel?.isInstructionMode == true) quickCorrectionPanel?.hide()
        textActionsPanel?.onEditorChanged()
        lastDictationInserted = false
        mainHandler.removeCallbacks(returnCheck)
        if (::keystrokes.isInitialized) keystrokes.stopBackspaceRepeat()
        val contextAllowed = info != null &&
            !EditorField.isPassword(info.inputType) &&
            info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING == 0
        ServiceLocator.transcriptionQueue.setPostProcessingContextScope(
            if (contextAllowed) info?.packageName else null
        )
    }

    override fun onFinishInput() {
        if (forcedSessionId != null) {
            val id = forcedSessionId!!
            if (!forcedRestoring) {
                cancelForcedWork(id)
                finishForcedSession(id)
            }
            super.onFinishInput()
            return
        }
        dictationPosition.reset()
        clipboardInputViewStarted = false
        stopClipboardMonitor()
        invalidateAutoSend()
        finishHeldMicrophone()
        quickCorrectionPanel?.stopRepeatingKeys()
        editorSessionToken = null
        pendingTranscriptsPanel?.hide()
        if (quickCorrectionPanel?.isInstructionMode == true) quickCorrectionPanel?.hide()
        textActionsPanel?.onEditorChanged()
        lastDictationInserted = false
        mainHandler.removeCallbacks(returnCheck)
        if (::keystrokes.isInitialized) keystrokes.stopBackspaceRepeat()
        if (::orchestrator.isInitialized) orchestrator.gracefulShutdown()
        super.onFinishInput()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        if (forcedSessionId != null) {
            choiceMenu?.dismiss()
            super.onFinishInputView(finishingInput)
            return
        }
        choiceMenu?.dismiss()
        if (::panel.isInitialized) panel.clearSpeechResult()
        clipboardInputViewStarted = false
        stopClipboardMonitor()
        // Android finishes the input view before hiding it and cancelling its pointer stream.
        // Hand off a held dictation now so the later touch cancellation cannot discard it.
        finishHeldMicrophone()
        if (::keystrokes.isInitialized) keystrokes.stopBackspaceRepeat()
        quickCorrectionPanel?.stopRepeatingKeys()
        super.onFinishInputView(finishingInput)
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        dictationPosition.selection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        textActionsPanel?.onUpdateSelection(newSelStart, newSelEnd)
        quickCorrectionPanel?.onSelection(newSelStart, newSelEnd, candidatesStart, candidatesEnd)
    }

    /** Focus moved to another field (or the keyboard opened on one): follow what it asks for. */
    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        maybeActivateExternalSession()
        if (forcedSessionId != null) {
            clipboardInputViewStarted = false
            stopClipboardMonitor()
            return
        }
        applyFieldToPanel(info)
        quickCorrectionPanel?.onEditorReady()
        clipboardInputViewStarted = info != null
        setupClipboardMonitor()
        // A recording started in the previous field (a login's user name, say) stops when focus
        // moves into a password field, so the mic is not left open there. What was said is still
        // queued, and its result is saved for later insertion.
        if (::orchestrator.isInitialized && isVoiceBlocked(info)) {
            orchestrator.gracefulShutdown()
        }
    }

    private fun applyFieldToPanel(info: EditorInfo?) {
        if (!::panel.isInitialized) return
        val inputType = info?.inputType ?: InputType.TYPE_NULL
        val enter = enterFor(info)
        panel.setVoiceBlocked(isVoiceBlocked(info))
        refreshExperimentalControls()
        panel.updateEnterKey(enter, newLineOnLongPress = enter is EditorField.Enter.Action && EditorField.isMultiLine(inputType))
    }

    private fun dictationTarget() = TerminalInput.target(
        currentInputEditorInfo?.packageName,
        ::orchestrator.isInitialized && orchestrator.isPostProcessingEnabled() && orchestrator.toggles.terminalActive,
        advancedPreferences.reviewTerminalDictation
    )

    private fun isTerminalTarget() = dictationTarget() != DictationTarget.EDITOR

    private fun isVoiceBlocked(info: EditorInfo? = currentInputEditorInfo): Boolean {
        val inputType = info?.inputType ?: InputType.TYPE_NULL
        if (!EditorField.isPassword(inputType)) return false
        if (info?.packageName != EditorField.TERMIUS_PACKAGE) return true
        val fieldResourceName = try {
            packageManager.getResourcesForApplication(info.packageName).getResourceName(info.fieldId)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        } catch (_: Resources.NotFoundException) {
            null
        }
        return EditorField.blocksVoice(inputType, info.packageName, fieldResourceName)
    }

    private fun enterFor(info: EditorInfo?): EditorField.Enter =
        if (info == null) EditorField.Enter.NewLine
        else EditorField.enter(info.imeOptions, info.actionId, info.actionLabel)

    private fun sendRouteFor(info: EditorInfo?): SendRouteResolver.Route = SendRouteResolver.resolve(
        info?.packageName, info?.inputType ?: InputType.TYPE_NULL, info?.imeOptions ?: 0,
        info?.actionId ?: 0, info?.actionLabel,
        if (info == null) emptyArray() else EditorInfoCompat.getContentMimeTypes(info)
    )

    private fun logSendRoute(stage: String, reason: String, route: SendRouteResolver.Route = sendRouteFor(currentInputEditorInfo)) {
        DiagnosticLog.record(TAG, route.diagnostic(stage, reason))
    }

    private fun invalidateAutoSend(reason: String = "user_or_runtime_action") {
        if (autoSendCapture?.request?.isPending == true) logSendRoute("invalidate", reason)
        autoSendPolicy.invalidate()
        autoSendCapture = null
    }

    private fun beforeManualEdit() {
        dictationPosition.edited()
        invalidateAutoSend()
    }

    private fun prepareAutoSend(enabled: Boolean): AutoSendPolicy.Request? {
        invalidateAutoSend("new_capture")
        val route = sendRouteFor(currentInputEditorInfo)
        val token = editorSessionToken
        val connection = currentInputConnection
        val reason = when {
            !enabled -> orchestrator.autoSendReadinessReason() ?: "capture_disabled"
            !keyboardVisible -> "keyboard_hidden"
            isVoiceBlocked() -> "field_blocked"
            !route.automatic -> "unsupported"
            !dictationPosition.canAutoSend -> "position_unavailable"
            token == null || connection == null -> "editor_unavailable"
            else -> null
        }
        logSendRoute("prepare", reason ?: "ready", route)
        if (reason != null) return null
        val request = autoSendPolicy.prepare(true) ?: return null
        autoSendCapture = AutoSendCapture(request, connection!!, token!!, route)
        return request
    }

    private fun autoSendBlockReason(request: AutoSendPolicy.Request?): String? {
        if (request == null) return "not_requested"
        val target = autoSendCapture
        if (target == null || target.request !== request || !autoSendPolicy.isCurrent(request)) return "request_revoked"
        if (target.connection !== currentInputConnection || target.editorToken != editorSessionToken) return "editor_changed"
        if (!keyboardVisible) return "keyboard_hidden"
        if (isVoiceBlocked()) return "field_blocked"
        if (!dictationPosition.canAutoSend) return "position_unavailable"
        orchestrator.autoSendReadinessReason()?.let { return it }
        val route = sendRouteFor(currentInputEditorInfo)
        if (!route.automatic) return "unsupported"
        if (target.route.kind != route.kind || target.route.action?.id != route.action?.id) return "route_changed"
        return null
    }

    private fun currentAutoSendCapture(request: AutoSendPolicy.Request?): AutoSendCapture? =
        autoSendCapture?.takeIf { autoSendBlockReason(request) == null }

    private fun acceptDictation(
        text: String, addTrailingSpace: Boolean, originSessionToken: Long,
        autoSendRequest: AutoSendPolicy.Request?
    ): Boolean {
        // Keep the accepted position through finishComposition and the remote spacing reads.
        val anchor = dictationPosition.anchor
        val blockReason = autoSendBlockReason(autoSendRequest)
        logSendRoute("auto_delivery", blockReason ?: "ready")
        val target = currentAutoSendCapture(autoSendRequest)
        val maySend = target != null
        if (!maySend) autoSendRequest?.cancel()
        // The queue saves a result only if insertion fails. Sending has its own contained failure
        // path: a rejected/throwing SEND must never create a duplicate saved transcript.
        val inserted = anchor?.valid != false && originSessionToken == editorSessionToken &&
            quickCorrectionPanel?.finishComposition() != false &&
            keystrokes.insertDictation(text, addTrailingSpace, dictationPosition) {
                anchor?.valid != false && originSessionToken == editorSessionToken &&
                    keyboardVisible && !isVoiceBlocked() && !isTerminalTarget()
            }
        if (inserted && maySend) {
            try {
                val route = sendRouteFor(currentInputEditorInfo)
                val action = route.action
                if (target === currentAutoSendCapture(autoSendRequest) && route.automatic && action != null &&
                    anchor?.valid != false && autoSendPolicy.isCurrent(autoSendRequest)
                ) {
                    autoSendCapture = null
                    val accepted = autoSendPolicy.dispatchOnce(autoSendRequest) { keystrokes.pressSend(action) }
                    logSendRoute("auto_dispatch", "accepted=$accepted", route)
                } else {
                    logSendRoute("auto_dispatch", autoSendBlockReason(autoSendRequest) ?: "request_revoked", route)
                    autoSendRequest?.cancel()
                }
            } catch (error: RuntimeException) {
                autoSendRequest?.cancel()
                // Host exceptions may contain editor contents; log only the failure category.
                DiagnosticLog.record(TAG, "Automatic send unavailable: ${error.javaClass.simpleName}")
            }
        } else {
            if (!inserted) logSendRoute("auto_dispatch", "insertion_rejected")
            autoSendRequest?.cancel()
        }
        if (!inserted && keyboardVisible) savedResultSinceShown = true
        scheduleReturnToPreviousKeyboard(inserted)
        return inserted
    }

    /**
     * Paints the navigation bar under the panel in the panel's background, with dark buttons on the
     * light theme, instead of the default black strip. Android 9+: 8.1 draws no bar colour for the
     * keyboard window and forces light buttons while it is shown, so there the bar stays as it was.
     * Re-run on every view rebuild, which is what a theme change triggers.
     */
    private fun matchNavigationBarToPanel(themedContext: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        val imeWindow = window.window ?: return
        imeWindow.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        imeWindow.navigationBarColor = ContextCompat.getColor(themedContext, R.color.keyboard_bg)
        WindowInsetsControllerCompat(imeWindow, imeWindow.decorView).isAppearanceLightNavigationBars =
            themedContext.resources.getBoolean(R.bool.light_system_bars)
    }

    override fun onWindowShown() {
        super.onWindowShown()
        DiagnosticLog.record(TAG, "onWindowShown")
        keyboardVisible = true
        lastDictationInserted = false
        savedResultSinceShown = false

        maybeActivateExternalSession()
        val forcedId = forcedSessionId
        if (forcedId != null) {
            matchNavigationBarToForcedPanel(forcedPanel?.root?.context ?: this)
            forcedOrchestrator?.viewVisible = true
            maybeStartForcedCapture(forcedId)
            return
        }
        if ((forcedPanel != null || forcedViewAttached) && forcedSessionId == null) {
            // A request ended before this window finished showing, or a restore fallback left the
            // forced view in the window: restore the normal panel before the usual refresh.
            resetForcedView()
            setInputView(createInputView())
        }

        refreshNormalWindowAfterShown()
    }

    override fun onWindowHidden() {
        val forcedId = forcedSessionId
        if (forcedId != null) {
            handleForcedWindowHidden(forcedId)
            return
        }
        dictationPosition.edited()
        choiceMenu?.dismiss()
        languageNotice?.cancel()
        languageNotice = null
        invalidateAutoSend()
        finishHeldMicrophone()
        super.onWindowHidden()
        keyboardVisible = false
        if (::panel.isInitialized) panel.onKeyboardHidden()
        stopClipboardMonitor()
        lastDictationInserted = false
        mainHandler.removeCallbacks(returnCheck)
        mainHandler.removeCallbacks(switchCheck)
        if (::keystrokes.isInitialized) keystrokes.stopBackspaceRepeat()
        pendingTranscriptsPanel?.hide()
        quickCorrectionPanel?.hide()
        textActionsPanel?.hide()
        if (::orchestrator.isInitialized) {
            orchestrator.viewVisible = false
            orchestrator.gracefulShutdown()
        }
        DiagnosticLog.record(TAG, "onWindowHidden")
    }

    /**
     * An InputMethodService cannot ask for runtime permissions itself; a transparent activity
     * does it on the keyboard's behalf (or opens app settings after "Don't ask again").
     */
    private fun requestMicPermission() {
        startActivity(Intent(this, MicrophonePermissionActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }

    private fun openSettings() {
        invalidateAutoSend()
        // SINGLE_TOP reuses a settings screen that is already open instead of stacking a second
        // one on top of it.
        startActivity(Intent(this, SetupActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        })
    }

    private fun openModeSetup(local: Boolean) {
        suspendAutomaticReturn()
        returningFromModeSetup = true
        startActivity(SetupActivity.modeSetup(this, local))
    }

    private fun refreshModeKey() {
        panel.renderDictationMode(orchestrator.dictationModes())
    }

    private fun showDictationMenu(key: View) {
        val owner = orchestrator
        val shown = owner.dictationModes()
        fun canChoose() = keyboardVisible && key.isShown && key.isEnabled && owner === orchestrator &&
            !isVoiceBlocked() && quickCorrectionPanel?.visible != true
        if (!canChoose() || !shown.canSwitch || shown.loading) return
        suspendAutomaticReturn()
        val setup = key.context.getString(R.string.mode_setup)
        val options = listOf(
            key.context.getString(R.string.guide_device) + " · " + (shown.model ?: setup) +
                (shown.recipientDetail?.let { "\n" + key.context.getString(R.string.local_edit_route, it) } ?: ""),
            key.context.getString(R.string.guide_remote) + " · " + (shown.server ?: setup)
        )
        showChoiceMenu(key, options, shown.selectedIndex) { index ->
            if (!canChoose()) return@showChoiceMenu
            val local = index == 0
            when (owner.selectDictationMode(local, shown)) {
                DictationModes.Action.IGNORE -> refreshModeKey()
                DictationModes.Action.SETUP -> openModeSetup(local)
                DictationModes.Action.SWITCH -> {
                    suspendAutomaticReturn()
                    panel.clearSpeechResult()
                    panel.setCaptureLoading(owner.isCaptureLoading())
                    refreshPostProcessingUI()
                    refreshExperimentalControls()
                    refreshLanguageKey()
                }
            }
        }
    }

    /**
     * With "Return to previous keyboard" on, hands the screen back to the keyboard that opened
     * this one (another keyboard's mic key, say) once the last queued dictation has been typed.
     * The check runs [ReturnToPreviousKeyboard.DELAY_MS] later rather than inside the delivery; each
     * new delivery restarts the wait, so only the last one can trigger it.
     */
    private fun scheduleReturnToPreviousKeyboard(inserted: Boolean) {
        lastDictationInserted = inserted
        postReturnCheck()
    }

    private fun postReturnCheck() {
        mainHandler.removeCallbacks(returnCheck)
        if (!lastDictationInserted || !::orchestrator.isInitialized) return
        if (orchestrator.isReturnToPreviousKeyboardEnabled()) {
            mainHandler.postDelayed(returnCheck, ReturnToPreviousKeyboard.DELAY_MS)
        }
    }

    private fun returnToPreviousKeyboardIfDone() {
        // A queued dictation may finish after the user opened the chooser.
        if (!::orchestrator.isInitialized || choiceMenu?.isShowing == true) return
        if (compactTerminalPanel.hasVisibleSheet) return
        val parked = ServiceLocator.parkedRecordingStore
        val handBack = ReturnToPreviousKeyboard.shouldReturnToPreviousKeyboard(
            enabled = orchestrator.isReturnToPreviousKeyboardEnabled(),
            visible = keyboardVisible,
            inserted = lastDictationInserted && !savedResultSinceShown,
            idle = orchestrator.currentPhase is InputPhase.Ready,
            pendingCount = ServiceLocator.transcriptionQueue.pendingCount,
            failedCount = parked.count.value,
            parkedLoaded = parked.isLoaded
        )
        // If there is no previous keyboard to go back to, stay put: hiding would only bring this
        // one back on the next field.
        if (handBack) switchToPreviousKeyboard(hideIfItFails = false)
    }

    /**
     * Switches to the keyboard that was active before this one; false when there is none or the
     * platform declines. Below API 28 the service has no such call, so it goes through
     * InputMethodManager with the window token, like other voice keyboards do. A reported switch is
     * checked a moment later; [hideIfItFails] says what to do if it did not happen after all.
     */
    private fun switchToPreviousKeyboard(hideIfItFails: Boolean): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            switchToPreviousInputMethod()
        } else {
            val token = window?.window?.attributes?.token
            @Suppress("DEPRECATION")
            token != null &&
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).switchToLastInputMethod(token)
        }
    }.onFailure { DiagnosticLog.recordFailure(TAG, "Switching to the previous keyboard failed", it) }
        .getOrDefault(false)
        .also { switched ->
            DiagnosticLog.record(TAG, "Switch to previous keyboard: ${if (switched) "done" else "nothing to switch to"}")
            if (!switched) return@also
            // The service lives on until onDestroy, still holding the editor's connection, which the
            // app has already deactivated: anything delivered in that gap is saved for later.
            keyboardVisible = false
            panel.onKeyboardHidden()
            stopClipboardMonitor()
            orchestrator.viewVisible = false
            mainHandler.removeCallbacks(returnCheck)
            hideIfSwitchFails = hideIfItFails
            mainHandler.removeCallbacks(switchCheck)
            mainHandler.postDelayed(switchCheck, ReturnToPreviousKeyboard.VERIFY_DELAY_MS)
        }

    /**
     * A real switch destroys this service within moments, which cancels this check. If it is still
     * here, still shown and still the selected keyboard, the platform said "done" without
     * switching: undo the invisible state set for the switch, so dictations reach the field again,
     * and hide if the user asked to leave.
     */
    private fun recoverIfSwitchDidNotHappen() {
        val selected = runCatching {
            Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        }.getOrNull()
        if (!ReturnToPreviousKeyboard.switchDidNotHappen(selected, packageName) || !isInputViewShown) return
        DiagnosticLog.record(TAG, "Switch to previous keyboard: reported done, but this keyboard is still selected")
        keyboardVisible = true
        setupClipboardMonitor()
        if (::orchestrator.isInitialized) orchestrator.viewVisible = true
        panel.refreshIdleStatus()
        if (hideIfSwitchFails) showKeyboardPickerOrHide()
    }

    /** A manual return must still offer a way out when Android has no usable keyboard history. */
    private fun showKeyboardPickerOrHide() {
        try {
            val imm = getSystemService(InputMethodManager::class.java)
            if (imm != null && imm.enabledInputMethodList.any { it.packageName != packageName }) {
                imm.showInputMethodPicker()
            } else requestHideSelf(0)
        } catch (error: RuntimeException) {
            DiagnosticLog.recordFailure(TAG, "Opening the keyboard picker failed", error)
            requestHideSelf(0)
        }
    }

    override fun onDestroy() {
        val forcedId = forcedSessionId
        val forcedViewId = forcedViewSessionId
        forcedRestoreRunnable?.let { mainHandler.removeCallbacks(it) }
        forcedRestoreRunnable = null
        mainHandler.removeCallbacks(forcedRestoreCheck)
        mainHandler.removeCallbacks(forcedStartRetry)
        if (forcedId != null) {
            val session = ExternalDictationSession.current?.takeIf { it.id == forcedId }
            val restoring = forcedRestoring
            forcedRestoring = true
            if (session != null) {
                if (!restoring) {
                    cancelForcedWork(forcedId)
                    ExternalDictationSession.beginRestore(forcedId)
                }
                ExternalDictationSession.finish(forcedId)
                // If the service dies before the restore switch takes effect, at least put the
                // caller's keyboard back in the setting; this is a no-op after a real switch.
                session.previousImeId?.let {
                    ExternalDictationRestore.restoreSettingIfStillOwn(this, it)
                }
            }
        } else if (forcedViewId != null) {
            // An armed session built its forced view but never activated. End it cleanly and put
            // the caller's keyboard back rather than leaving the request hanging.
            val session = ExternalDictationSession.current?.takeIf { it.id == forcedViewId }
            forcedRestoring = true
            if (session != null) {
                ExternalDictationSession.beginRestore(forcedViewId)
                ExternalDictationSession.finish(forcedViewId)
                session.previousImeId?.let {
                    ExternalDictationRestore.restoreSettingIfStillOwn(this, it)
                }
            }
        }
        // A verified restore was still pending when Android tore this service down: put the
        // caller's keyboard back if the switch has not taken effect yet.
        forcedPendingSwitch?.let { target ->
            if (ExternalDictationRules.shouldVerifyRestore(
                    ExternalDictationRestore.selectedIme(this), packageName
                )
            ) {
                ExternalDictationRestore.restoreSettingIfStillOwn(this, target)
            }
        }
        forcedPendingSwitch = null
        forcedRestoreAttempts = 0
        forcedOrchestrator?.let {
            it.gracefulShutdown()
            it.destroy()
        }
        forcedOrchestrator = null
        forcedPanel = null
        forcedViewSessionId = null
        forcedSessionId = null
        forcedViewAttached = false
        forcedRestoring = false
        forcedWorkId = null
        forcedPreviousImeId = null
        ExternalDictationSession.removeListener(externalSessionListener)
        dictationPosition.reset()
        clipboardInputViewStarted = false
        stopClipboardMonitor()
        invalidateAutoSend()
        finishHeldMicrophone()
        super.onDestroy()
        mainHandler.removeCallbacks(returnCheck)
        mainHandler.removeCallbacks(switchCheck)
        editorSessionToken = null
        quickCorrectionPanel?.destroy()
        quickCorrectionPanel = null
        textActionsPanel?.destroy()
        textActionsPanel = null
        pendingTranscriptsPanel?.destroy()
        pendingTranscriptsPanel = null
        if (::keystrokes.isInitialized) keystrokes.stopBackspaceRepeat()
        if (!normalKeyboardDetached && ::orchestrator.isInitialized) {
            // Switching keyboards (the back key, the system picker) destroys this service without
            // onWindowHidden: queue a recording still in progress, or destroy() would discard it.
            orchestrator.gracefulShutdown()
            orchestrator.destroy()
        }
    }

    private fun wireControls(view: View) {
        val btnMic: ImageButton = view.findViewById(R.id.btnMic)
        val btnCancel: ImageButton = view.findViewById(R.id.btnCancel)
        val btnBackspace: ImageButton = view.findViewById(R.id.btnBackspace)
        val btnSpace: Button = view.findViewById(R.id.btnSpace)
        val btnEnter: ImageButton = view.findViewById(R.id.btnEnter)
        val btnPeriod: Button = view.findViewById(R.id.btnPeriod)
        val btnExclamation: Button = view.findViewById(R.id.btnExclamation)
        val btnCutAll: ImageButton = view.findViewById(R.id.btnCutAll)
        val btnSettings: ImageButton = view.findViewById(R.id.btnSettings)
        val btnPreviousKeyboard: ImageButton = view.findViewById(R.id.btnPreviousKeyboard)
        val btnSend: ImageButton = view.findViewById(R.id.btnSend)
        val btnRetryFailed: ImageButton = view.findViewById(R.id.btnRetryFailed)
        experimentsBar = view.findViewById(R.id.experimentalActionsBar)
        quickCorrectionButton = view.findViewById<View>(R.id.btnQuickCorrection).apply {
            ViewCompat.setTooltipText(this, contentDescription)
            setOnClickListener {
                if (!advancedPreferences.quickCorrectionEnabled) return@setOnClickListener
                suspendAutomaticReturn()
                orchestrator.gracefulShutdown()
                pendingTranscriptsPanel?.hide()
                textActionsPanel?.hide()
                quickCorrectionPanel?.toggle()
            }
        }
        textActionsButton = view.findViewById<View>(R.id.btnTextActions).apply {
            ViewCompat.setTooltipText(this, contentDescription)
            setOnClickListener {
                if (!advancedPreferences.textActionsEnabled || orchestrator.isLocalEnabled()) return@setOnClickListener
                suspendAutomaticReturn()
                orchestrator.gracefulShutdown()
                pendingTranscriptsPanel?.hide()
                quickCorrectionPanel?.hide()
                textActionsPanel?.toggle()
                // A late dictation must not overwrite the passage being reviewed.
                if (textActionsPanel?.isVisible == true) dictationPosition.edited()
            }
        }

        bindMicrophone(btnMic)
        btnCancel.setOnClickListener { invalidateAutoSend(); orchestrator.handleAction(InputAction.CancelOperation) }
        btnRetryFailed.setOnClickListener { invalidateAutoSend(); orchestrator.retryFailed() }
        panel.btnSilenceAutoStop.setOnClickListener {
            panel.renderSilenceAutoStop(orchestrator.toggleSilenceAutoStop())
        }
        panel.renderSilenceAutoStop(orchestrator.isSilenceAutoStopEnabled())
        // Deleting failed recordings is destructive, so it takes two long-presses: the first one
        // explains what a second one will do, and the offer expires with the notice.
        btnRetryFailed.setOnLongClickListener {
            if (panel.noticeShowing(InputPanelController.Notice.DISCARD_CONFIRM)) {
                orchestrator.discardFailed { removed ->
                    panel.showNotice(getString(R.string.notice_discard_failed_done, removed))
                }
            } else {
                panel.showNotice(
                    getString(R.string.notice_discard_failed_confirm),
                    kind = InputPanelController.Notice.DISCARD_CONFIRM
                )
            }
            true
        }

        // Touch deletes immediately and repeats while held. Accessibility and hardware clicks
        // use the click listener; suppress only the click announced for an already-handled touch.
        var announcingHandledTouch = false
        btnBackspace.setOnClickListener {
            beforeManualEdit()
            if (!announcingHandledTouch) keystrokes.deleteBack()
        }
        btnBackspace.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    beforeManualEdit()
                    keystrokes.startBackspaceRepeat()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    keystrokes.stopBackspaceRepeat()
                    announcingHandledTouch = true
                    try {
                        v.performClick()
                    } finally {
                        announcingHandledTouch = false
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    keystrokes.stopBackspaceRepeat()
                    true
                }
                else -> false
            }
        }

        btnCutAll.setOnClickListener { beforeManualEdit(); keystrokes.cutAll() }

        btnSpace.setOnClickListener { beforeManualEdit(); keystrokes.insertText(" ") }
        btnSpace.setOnLongClickListener {
            try {
                getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
            } catch (error: RuntimeException) {
                DiagnosticLog.recordFailure(TAG, "Opening the keyboard picker failed", error)
            }
            true
        }
        btnEnter.setOnClickListener { beforeManualEdit(); keystrokes.pressEnter(enterFor(currentInputEditorInfo)) }
        // Only long-clickable where Enter runs an action in a multi-line field (see updateEnterKey).
        btnEnter.setOnLongClickListener {
            beforeManualEdit()
            keystrokes.insertNewLine()
            true
        }
        btnPeriod.setOnClickListener { beforeManualEdit(); keystrokes.insertPunctuation(".") }
        panel.btnQuestion.setOnClickListener {
            beforeManualEdit()
            keystrokes.insertPunctuation(panel.btnQuestion.text.toString())
        }
        btnExclamation.setOnClickListener { beforeManualEdit(); keystrokes.insertPunctuation("!") }

        btnSettings.setOnClickListener { openSettings() }

        // Back to the keyboard the user came from: Gboard via the keyboard list, HeliBoard's mic
        // key, or whichever keyboard they type with. Just hiding is left to the system back gesture
        // and button. If Android has no usable history, offer its keyboard picker instead.
        btnPreviousKeyboard.setOnClickListener {
            invalidateAutoSend()
            // A reported switch is still under way (the panel lingers until the app restarts
            // input): a second tap would have the platform switch straight back to this keyboard.
            if (!keyboardVisible) return@setOnClickListener
            // The switch skips onWindowHidden, so a recording in progress is queued here first.
            orchestrator.gracefulShutdown()
            if (!switchToPreviousKeyboard(hideIfItFails = true)) showKeyboardPickerOrHide()
        }
        // Long-press names the key, like the mode toggles (see bindToggle).
        ViewCompat.setTooltipText(btnPreviousKeyboard, btnPreviousKeyboard.contentDescription)

        btnSend.setOnClickListener {
            beforeManualEdit()
            val route = sendRouteFor(currentInputEditorInfo)
            logSendRoute("manual", "requested", route)
            val accepted = keystrokes.pressSend(route.action)
            logSendRoute("manual_dispatch", "accepted=$accepted", route)
        }

        // Dictation language: tap cycles through the configured codes, long-press picks one.
        bindLanguageKey(panel.btnLanguage)

        // Clipboard bar
        panel.clipboardBar.setOnClickListener {
            beforeManualEdit()
            keystrokes.pasteFromClipboard(this, isTerminalTarget())
        }
        setupClipboardMonitor()

        // Post-processing toggle buttons
        wirePostProcessingToggles()
    }

    /** The key only earns its space when there is something to switch between. */
    private fun refreshLanguageKey() {
        if (!::panel.isInitialized) return
        refreshModeKey()
        val local = orchestrator.isLocalEnabled()
        val pairs = if (local) orchestrator.localShortcuts() else emptyList()
        val active = pairs.firstOrNull { it.active }
        val current = if (local) active?.code else orchestrator.getActiveLanguage()
        val code = current?.takeIf { if (local) pairs.size > 1 else orchestrator.getLanguageCodes().size > 1 }
        val language = active?.label(describe = true) ?: code?.let(TranscriptionLocale::longLabel)
        val description = panel.btnLanguage.context.getString(R.string.cd_dictation_language) +
            (language?.let { ", $it" } ?: "")
        val key = when {
            active?.code == OnDeviceSpeech.TINY_AUTO -> "AUTO"
            local && current != null -> LocalLanguageNames.key(current)
            else -> current.orEmpty()
        }
        panel.updateLanguageKey(key, visible = code != null)
        panel.btnLanguage.isEnabled = !local || orchestrator.currentPhase !is InputPhase.Capturing
        panel.btnLanguage.contentDescription = description
        quickCorrectionPanel?.setDictationKey(code?.let { key }, description)
    }

    private fun suspendAutomaticReturn() {
        invalidateAutoSend()
        lastDictationInserted = false
        mainHandler.removeCallbacks(returnCheck)
    }

    private fun refreshExperimentalControls() {
        val letters = advancedPreferences.quickCorrectionEnabled
        val actions = advancedPreferences.textActionsEnabled && !isVoiceBlocked() &&
            ::orchestrator.isInitialized && !orchestrator.isLocalEnabled()
        quickCorrectionButton?.visibility = if (letters) View.VISIBLE else View.GONE
        textActionsButton?.visibility = if (actions) View.VISIBLE else View.GONE
        experimentsBar?.visibility = if (letters || actions) View.VISIBLE else View.GONE
        if (!letters && quickCorrectionPanel?.isInstructionMode != true) quickCorrectionPanel?.hide()
        if (!actions) {
            if (quickCorrectionPanel?.isInstructionMode == true) quickCorrectionPanel?.hide()
            textActionsPanel?.hide()
        }
    }

    private fun OnDeviceSpeech.Shortcut.label(describe: Boolean = false): String {
        val ui = panel.btnLanguage.context
        if (code == OnDeviceSpeech.TINY_AUTO && !describe) {
            // The one-line menu and the brief notice need room for the actual language codes.
            return ui.getString(R.string.tiny_auto) + " · " + LocalLanguageNames.summary(candidates.map { it.language })
        }
        val language = when (code) {
            OnDeviceSpeech.TINY_AUTO -> ui.getString(R.string.tiny_detect)
            "auto" -> ui.getString(if (describe) R.string.dictation_auto else R.string.tiny_auto)
            else -> LocalLanguageNames.display(ui, code, explicitScript)
        }
        return "$language · $keyboardTitle"
    }

    private fun bindLanguageKey(key: Button) {
        val owner = orchestrator
        fun choose(pair: OnDeviceSpeech.Shortcut) {
            if (owner !== orchestrator || !keyboardVisible) return
            if (owner.selectLocal(pair)) {
                languageNotice?.cancel()
                if (quickCorrectionPanel?.visible == true) {
                    languageNotice = Toast.makeText(this, pair.label(), Toast.LENGTH_SHORT).also { it.show() }
                } else panel.showNotice(pair.label(), durationMs = 1600L)
            }
            refreshLanguageKey()
        }
        key.setOnClickListener {
            if (owner !== orchestrator || !keyboardVisible) return@setOnClickListener
            invalidateAutoSend()
            if (!owner.isLocalEnabled()) {
                owner.cycleLanguage()
                refreshLanguageKey()
            } else {
                val pairs = owner.localShortcuts()
                val current = pairs.indexOfFirst { it.active }
                if (pairs.size > 1 && current >= 0) choose(pairs[(current + 1) % pairs.size])
                else refreshLanguageKey()
            }
        }
        key.setOnLongClickListener {
            if (owner !== orchestrator || !keyboardVisible) return@setOnLongClickListener true
            invalidateAutoSend()
            val local = owner.isLocalEnabled()
            val pairs = if (local) owner.localShortcuts() else emptyList()
            val codes = if (local) pairs.map { it.code } else owner.getLanguageCodes()
            if (codes.size < 2) return@setOnLongClickListener true
            val labels = if (local) pairs.map { it.label() } else codes.map(TranscriptionLocale::longLabel)
            val selected = if (local) pairs.indexOfFirst { it.active } else codes.indexOf(owner.getActiveLanguage())
            showChoiceMenu(key, labels, selected) { index ->
                if (keyboardVisible && owner === orchestrator && owner.isLocalEnabled() == local) {
                    if (local) choose(pairs[index])
                    else if (codes[index] in owner.getLanguageCodes()) {
                        owner.selectLanguage(codes[index])
                        refreshLanguageKey()
                    }
                }
            }
            true
        }
    }

    private fun showChoiceMenu(key: View, labels: List<String>, selected: Int, choose: (Int) -> Unit) {
        choiceMenu?.dismiss()
        val menu = ListPopupWindow(key.context)
        choiceMenu = menu
        menu.anchorView = key
        menu.isModal = true
        // A focusable popup owned by an IME must not request its own keyboard.
        menu.inputMethodMode = ListPopupWindow.INPUT_METHOD_NOT_NEEDED
        menu.width = minOf(key.rootView.width, (340 * key.resources.displayMetrics.density).toInt())
        menu.setBackgroundDrawable(ContextCompat.getDrawable(key.context, R.drawable.bg_settings_options))
        menu.setAdapter(ArrayAdapter(key.context, R.layout.settings_choice_option, labels))
        menu.setOnItemClickListener { _, _, index, _ ->
            if (choiceMenu !== menu) return@setOnItemClickListener
            menu.dismiss()
            if (index in labels.indices) choose(index)
        }
        menu.setOnDismissListener { if (choiceMenu === menu) choiceMenu = null }
        menu.show()
        menu.listView?.apply {
            choiceMode = ListView.CHOICE_MODE_SINGLE
            if (selected in labels.indices) setItemChecked(selected, true)
        }
    }

    private fun setupClipboardMonitor() {
        if (!::panel.isInitialized || !keyboardVisible || !clipboardInputViewStarted) {
            stopClipboardMonitor()
            return
        }
        if (clipboardListener == null) {
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager ?: return
            val listener = ClipboardManager.OnPrimaryClipChangedListener { refreshClipboardBar() }
            try {
                clipboard.addPrimaryClipChangedListener(listener)
                clipboardListener = listener
            } catch (_: RuntimeException) {
                panel.updateClipboard(null)
                return
            }
        }
        refreshClipboardBar()
    }

    private fun stopClipboardMonitor() {
        if (::panel.isInitialized) panel.updateClipboard(null)
        val listener = clipboardListener ?: return
        clipboardListener = null
        try {
            (getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager)?.removePrimaryClipChangedListener(listener)
        } catch (_: RuntimeException) {
            // A late callback still has to pass the visibility and editor checks.
        }
    }

    private fun refreshClipboardBar() {
        if (clipboardListener == null || !keyboardVisible || !clipboardInputViewStarted) return
        val info = currentInputEditorInfo
        if (editorSessionToken == null || currentInputConnection == null || info == null || info.packageName.isNullOrBlank()) {
            panel.updateClipboard(null)
            return
        }
        val label = try {
            clipboardLabel(info)
        } catch (_: RuntimeException) {
            null // Denied access or a malformed clip must also erase the previous preview.
        }
        panel.updateClipboard(label)
    }

    // The string key is inlined on older releases where apps may already send this extra.
    @android.annotation.SuppressLint("InlinedApi")
    private fun ClipDescription.isSensitive() = extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true

    private fun clipboardLabel(info: EditorInfo): String? {
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val paste = panel.clipboardBar.context.getString(android.R.string.paste)
        if (!ClipboardPreview.allowsText(info.inputType, info.imeOptions)) {
            return if (clipboard.hasPrimaryClip()) paste else null
        }
        val description = clipboard.primaryClipDescription ?: return null
        if (description.isSensitive() ||
            !(description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) ||
                description.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML))
        ) return paste
        val clip = clipboard.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        // The clip can change between the metadata and content reads. Recheck before accessing
        // an item. Never resolve a clipboard URI in the background or render its spans.
        val sensitive = clip.description.isSensitive()
        return ClipboardPreview.text(sensitive) { clip.getItemAt(0).text } ?: paste
    }

    private fun wirePostProcessingToggles() {
        bindToggle(panel.btnPpFix, InputOrchestrator.PpMode.FIX)
        bindToggle(panel.btnPpShorten, InputOrchestrator.PpMode.SHORTEN)
        bindToggle(panel.btnPpEmoji, InputOrchestrator.PpMode.EMOJI)
        bindToggle(panel.btnPpRhyme, InputOrchestrator.PpMode.RHYME)
        bindToggle(panel.btnPpTerminal, InputOrchestrator.PpMode.TERMINAL)
        bindToggle(panel.btnPpTranslate, InputOrchestrator.PpMode.TRANSLATE)
    }

    /** The voice panel records immediately. A tap on letters must never open the microphone. */
    private fun bindMicrophone(button: View, letters: QuickCorrectionPanel? = null) {
        val owner = orchestrator
        val slop = ViewConfiguration.get(button.context).scaledTouchSlop
        val bounds = MicrophoneTouchBounds(slop)
        var pointer = MotionEvent.INVALID_POINTER_ID
        var pressedAt = 0L
        var editor: Long? = null
        var announcingTouch = false
        var heldOnLetters = false
        var startRevision: Pair<Long, String?>? = null

        fun sameEditor() = keyboardVisible && owner === orchestrator && button.isShown &&
            editor != null && editor == editorSessionToken && clipboardInputViewStarted
        val startHeld = Runnable {
            if (pointer == MotionEvent.INVALID_POINTER_ID || letters == null) return@Runnable
            heldOnLetters = true
            if (startRevision == null || startRevision != owner.pendingMicrophoneStart() ||
                !sameEditor() || letters.isInstructionMode || !letters.visible ||
                owner.currentPhase is InputPhase.Capturing) return@Runnable
            if (isVoiceBlocked()) {
                Toast.makeText(this, R.string.status_password_field, Toast.LENGTH_SHORT).show()
                return@Runnable
            }
            suspendAutomaticReturn()
            owner.pressMicrophone()
            val failure = owner.currentPhase as? InputPhase.Failed
            if (failure != null) Toast.makeText(this, failure.reasonRes, Toast.LENGTH_SHORT).show()
        }

        fun clearPress() {
            button.removeCallbacks(startHeld)
            letters?.clearRecipientHint()
            button.parent?.requestDisallowInterceptTouchEvent(false)
            pointer = MotionEvent.INVALID_POINTER_ID
            button.isPressed = false
        }
        fun cancelTouch() {
            if (pointer == MotionEvent.INVALID_POINTER_ID) return
            clearPress()
            if (letters == null || heldOnLetters) owner.cancelMicrophonePress()
        }
        fun inside(event: MotionEvent, index: Int): Boolean {
            if (index < 0) return false
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                bounds.contains(event.getRawX(index), event.getRawY(index))
            } else {
                bounds.containsTranslated(event.rawX, event.rawY, event.x, event.y, event.getX(index), event.getY(index))
            }
        }

        if (letters == null) button.setOnClickListener {
            // TalkBack and hardware buttons click without a touch gesture.
            if (!announcingTouch && keyboardVisible && owner === orchestrator) {
                invalidateAutoSend()
                owner.handleAction(InputAction.ToggleCapture)
            }
        }
        button.setOnTouchListener { _, event ->
            if (letters?.isInstructionMode == true && pointer == MotionEvent.INVALID_POINTER_ID)
                return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!keyboardVisible || owner !== orchestrator) return@setOnTouchListener false
                    pointer = event.getPointerId(0)
                    bounds.down(event.rawX, event.rawY, event.x, event.y, button.width, button.height)
                    // A header resize must not let an ancestor take ownership of the gesture.
                    button.parent?.requestDisallowInterceptTouchEvent(true)
                    pressedAt = event.eventTime
                    editor = editorSessionToken
                    heldOnLetters = false
                    button.isPressed = true
                    invalidateAutoSend()
                    if (letters == null) owner.pressMicrophone()
                    else {
                        startRevision = owner.pendingMicrophoneStart()
                        if (startRevision?.second != null && !isVoiceBlocked()) {
                            letters.showRecipientHint(owner.dictationModes())
                        }
                        button.postDelayed(startHeld, letterMicHoldDelayMs(ViewConfiguration.getLongPressTimeout()))
                    }
                }
                MotionEvent.ACTION_MOVE -> if (!inside(event, event.findPointerIndex(pointer))) cancelTouch()
                MotionEvent.ACTION_CANCEL -> cancelTouch()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                    val index = event.actionIndex
                    if (event.getPointerId(index) == pointer) {
                        if (inside(event, index) && event.flags and MotionEvent.FLAG_CANCELED == 0) {
                            clearPress()
                            if (letters != null) {
                                if (heldOnLetters) owner.releaseMicrophone(longPress = true)
                                else if (sameEditor() && !letters.isInstructionMode) button.performClick()
                            } else {
                                val held = event.eventTime - pressedAt >= ViewConfiguration.getLongPressTimeout()
                                owner.releaseMicrophone(held)
                                if (!held) {
                                    announcingTouch = true
                                    try { button.performClick() } finally { announcingTouch = false }
                                }
                            }
                        } else cancelTouch()
                    }
                }
            }
            true
        }
        button.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                if (pointer != MotionEvent.INVALID_POINTER_ID) {
                    clearPress()
                    if (letters == null || heldOnLetters) owner.releaseMicrophone(longPress = true)
                }
            }
        })
    }

    private fun bindToggle(button: View, mode: InputOrchestrator.PpMode) {
        // Long-press names the mode. ViewCompat skips API 24-25: appcompat's fallback there needs
        // an AppCompat theme the IME doesn't have. Same text as the content description, so
        // TalkBack reads it once; updateTranslateToggle replaces Translate's with its target.
        ViewCompat.setTooltipText(button, button.contentDescription)
        button.setOnClickListener {
            invalidateAutoSend()
            orchestrator.togglePpMode(mode)
            updateToggleUI()
        }
    }

    private fun refreshPostProcessingUI() {
        val show = orchestrator.isPostProcessingEnabled()
        panel.showPostProcessingButtons(show)
        if (show) {
            panel.showTerminalButton(orchestrator.isTerminalVisible())
            updateToggleUI()
        } else {
            refreshCompactTerminal()
        }
    }

    private fun updateToggleUI() {
        val s = orchestrator.toggles
        panel.updateToggleAppearance(panel.btnPpFix, s.fixActive)
        panel.updateToggleAppearance(panel.btnPpShorten, s.shortenActive)
        panel.updateToggleAppearance(panel.btnPpEmoji, s.emojiActive)
        panel.updateToggleAppearance(panel.btnPpRhyme, s.rhymeActive)
        panel.updateToggleAppearance(panel.btnPpTerminal, s.terminalActive)
        panel.updateTranslateToggle(s.translateActive, orchestrator.getTranslateLang())
        refreshCompactTerminal()
    }

    private fun refreshCompactTerminal() {
        compactTerminalPanel.updateOptions(
            advancedPreferences.compactTerminal,
            orchestrator.isPostProcessingEnabled(),
            orchestrator.isTerminalVisible(),
            orchestrator.toggles.terminalActive
        )
    }
}
