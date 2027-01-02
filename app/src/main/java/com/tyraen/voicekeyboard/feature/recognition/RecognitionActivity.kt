package com.tyraen.voicekeyboard.feature.recognition

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.app.ServiceLocator
import com.tyraen.voicekeyboard.core.config.AdvancedPreferences
import com.tyraen.voicekeyboard.core.config.UserPreferences
import com.tyraen.voicekeyboard.core.locale.InterfaceLanguageManager
import com.tyraen.voicekeyboard.core.logging.DiagnosticLog
import com.tyraen.voicekeyboard.core.ui.ImeHeightTracker
import com.tyraen.voicekeyboard.feature.ime.DictationInputMethod
import com.tyraen.voicekeyboard.feature.ime.ExternalDictationRestore
import com.tyraen.voicekeyboard.feature.ime.ExternalDictationRules
import com.tyraen.voicekeyboard.feature.ime.ExternalDictationSession
import com.tyraen.voicekeyboard.feature.setup.AdvancedSettingsActivity
import com.tyraen.voicekeyboard.feature.setup.MicPermission
import com.tyraen.voicekeyboard.feature.setup.MicrophonePermissionActivity
import com.tyraen.voicekeyboard.feature.setup.SettingsMode
import com.tyraen.voicekeyboard.feature.setup.SetupActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** Compact bottom sheet that returns a standard activity result for ACTION_RECOGNIZE_SPEECH. */
class RecognitionActivity : AppCompatActivity() {
    private val scope = MainScope()
    private val sheetState = RecognitionSheetState()
    private val draftBuffer = RecognitionDraftBuffer()
    private var recognizer: SpeechRecognizer? = null
    private var requestActive = false
    private var launchRequest = false
    private var returningFromSettings = false
    private var openSetup = false
    private var openLocalSetup = false
    private var messageRes: Int? = null
    private var generation = 0L
    private lateinit var options: AdvancedPreferences
    private lateinit var access: RecognitionAccess
    private var stopObservingMode: (() -> Unit)? = null
    private var consentProfile: UserPreferences? = null
    private var activeRequestLocal: Boolean? = null
    private var windowRequest: String? = null
    private lateinit var inputMode: RecognitionInput
    private lateinit var draftController: RecognitionDraftController
    private lateinit var status: TextView
    private lateinit var button: Button
    private lateinit var useOnce: Button
    private lateinit var progress: ProgressBar
    private lateinit var settings: Button
    private lateinit var stateIcon: ImageView
    private lateinit var sheet: View
    private var trampolinePending = false
    private var resumed = false

    override fun attachBaseContext(newBase: Context) =
        super.attachBaseContext(InterfaceLanguageManager.applyTo(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        // Android can recreate this window behind Settings after a theme or language change.
        // Only a fresh invocation by a caller can start a request automatically.
        launchRequest = savedInstanceState == null
        returningFromSettings = savedInstanceState != null
        options = AdvancedPreferences(this)
        access = RecognitionAccess.create(this, options)
        inputMode = intent.readRecognitionInput()
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        // FLAG_NOT_FOCUSABLE was tested on the Redmi Note 13 (HyperOS): it keeps SwiftKey alive
        // underneath, but leaves mCurrentFocus=null, drops Back so onBackPressed never runs, and
        // can trigger HyperOS' no-focused-window ANR. Keep the panel focusable for reliable Back.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
        }
        if (launchRequest && trampolineCandidate()) {
            trampolinePending = true
            scope.launch {
                val accepted = disclosureAccepted()
                if (isFinishing || isDestroyed) return@launch
                val route = ExternalDictationTrampoline.route(
                    freshLaunch = true,
                    recognitionEnabled = options.recognitionEnabled,
                    localMode = RecognitionAccess.localMode(),
                    localRouteSelected = RecognitionAccess.selectedLocalRoute() != null,
                    allowedInWindow = inputMode.allowedInWindow,
                    micGranted = MicPermission.isGranted(this@RecognitionActivity),
                    disclosureAccepted = accepted,
                    requestValid = validWindowRequest(),
                    sessionActive = ExternalDictationSession.current != null,
                    secureSettingsGranted = secureSettingsGranted(),
                    ownImeEnabled = ownImeEnabled(),
                    selectedIme = ExternalDictationRestore.selectedIme(this@RecognitionActivity),
                    ownPackage = packageName,
                    ownImeId = ownImeId(),
                    serviceListening = ExternalDictationSession.hasListener
                )
                if (route == ExternalDictationRoute.IME_SLOT && startInImeSlot()) {
                    trampolinePending = false
                    finishWithoutTransition()
                    return@launch
                }
                trampolinePending = false
                showSheet()
                if (resumed && launchRequest) {
                    launchRequest = false
                    startRecognition()
                }
            }
            return
        }
        showSheet()
    }

    private suspend fun disclosureAccepted(): Boolean {
        if (!MicPermission.requiresDisclosure) return true
        return try {
            withTimeoutOrNull(2_000) { ServiceLocator.preferenceStore.isMicDisclosureAccepted() } ?: false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    private fun validWindowRequest(): Boolean = try {
        val extras = intent.extras
        @Suppress("DEPRECATION")
        DictationWindowRequest(
            extras?.get(RecognizerIntent.EXTRA_LANGUAGE),
            extras.requestsOfflineRecognition()
        )
        true
    } catch (_: Exception) {
        false
    }

    private fun secureSettingsGranted(): Boolean =
        ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    private fun ownImeId(): String =
        ComponentName(this, DictationInputMethod::class.java).flattenToShortString()

    private fun ownImeEnabled(): Boolean = runCatching {
        getSystemService(InputMethodManager::class.java)?.enabledInputMethodList?.any {
            it.packageName == packageName && it.serviceName == DictationInputMethod::class.java.name
        } == true
    }.getOrDefault(false)

    /** Synchronous gates checked before waiting on the disclosure preference read. */
    private fun trampolineCandidate(): Boolean {
        if (!options.recognitionEnabled) return false
        if (!RecognitionAccess.localMode()) return false
        if (RecognitionAccess.selectedLocalRoute() == null) return false
        if (!inputMode.allowedInWindow) return false
        if (!MicPermission.isGranted(this)) return false
        if (ExternalDictationSession.current != null) return false
        if (!secureSettingsGranted()) return false
        if (!validWindowRequest()) return false
        if (!ownImeEnabled()) return false
        val selected = ExternalDictationRestore.selectedIme(this)
        if (selected.isNullOrBlank()) return false
        if (ExternalDictationRules.isOwnIme(selected, packageName, ownImeId()) &&
            !ExternalDictationSession.hasListener
        ) return false
        return true
    }

    /**
     * Arms the in-process handoff and asks Android to select Voice Keyboard's own IME. The forced
     * panel then replaces the keyboard slot exactly where the caller's keyboard was.
     */
    private fun startInImeSlot(): Boolean {
        if (isFinishing || isDestroyed) return false
        val ownIme = ownImeId()
        val selected = ExternalDictationRestore.selectedIme(this) ?: return false
        val ownSelected = ExternalDictationRules.isOwnIme(selected, packageName, ownIme)
        if (ownSelected && !ExternalDictationSession.hasListener) return false
        val previousImeId = ExternalDictationRules.previousImeToRestore(selected, packageName, ownIme)
        if (!ownSelected && previousImeId == null) return false
        // Capture the caller keyboard's height while it is still the selected keyboard.
        val heightPx = ImeHeightTracker.resolveHeightPx(this)
        val state = ExternalDictationSession.arm(this, previousImeId, heightPx) ?: return false
        if (previousImeId != null) {
            val written = ExternalDictationRestore.writeDefaultIme(this, ownIme)
            if (!written) {
                ExternalDictationSession.finish(state.id)
                DiagnosticLog.record("Recognition", "Trampoline switch write failed; using sheet")
                return false
            }
        }
        DiagnosticLog.record("Recognition", "Trampoline armed switch=${previousImeId != null} height=$heightPx")
        return true
    }

    /** The Round 3 focusable sheet; also the automatic fallback whenever the trampoline is ineligible. */
    private fun showSheet() {
        setContentView(R.layout.activity_recognition)
        sheet = findViewById(R.id.recognitionSheet)
        applySheetHeight(ImeHeightTracker.resolveHeightPx(this))
        val root = findViewById<View>(R.id.recognitionRoot)
        val sheetBaseBottom = sheet.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            sheet.updatePadding(bottom = sheetBaseBottom + bars.bottom)
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            if (ime > 0) ImeHeightTracker.record(this, ime)
            // Re-resolve on every inset pass so a rotation (handled in place) re-clamps the height.
            applySheetHeight(ImeHeightTracker.resolveHeightPx(this, ime.takeIf { it > 0 }))
            insets
        }
        root.setOnClickListener { cancelRequest() }

        status = findViewById(R.id.recognitionStatus)
        button = findViewById(R.id.btnRecognitionStartStop)
        useOnce = findViewById(R.id.btnRecognitionUseOnce)
        useOnce.setOnClickListener { startRecognition(allowOnce = true) }
        progress = findViewById(R.id.recognitionProgress)
        stateIcon = findViewById(R.id.recognitionStateIcon)
        button.setOnClickListener {
            when (sheetState.phase) {
                RecognitionPhase.RECORDING -> if (sheetState.stop()) beginTranscribing()
                RecognitionPhase.IDLE, RecognitionPhase.ERROR -> startRecognition()
                else -> Unit
            }
        }
        findViewById<Button>(R.id.btnRecognitionCancel).setOnClickListener { cancelRequest() }
        settings = findViewById(R.id.btnRecognitionAdvanced)
        settings.setOnClickListener { openSettings() }
        draftController = RecognitionDraftController(
            findViewById(R.id.recognitionDraftCard),
            findViewById(R.id.recognitionDraftScroll),
            findViewById(R.id.recognitionDraftText)
        )
        scope.launch {
            WindowRecognitionDraft.text.collect { value ->
                if (draftBuffer.accept(value, sheetState.phase)) draftController.render(draftBuffer.text)
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = cancelRequest()
        })
        stopObservingMode = ServiceLocator.onDeviceSpeech?.observeMode {
            val expected = activeRequestLocal ?: return@observeMode
            if (RecognitionAccess.localMode() != expected) {
                showError(if (!RecognitionAccess.serverMode() &&
                        RecognitionAccess.selectedLocalRoute() == null)
                    R.string.local_missing_model else R.string.recognition_start)
            }
        }
        render()
    }

    /** The panel replaces the keyboard slot exactly, edge to edge and flush with the bottom. */
    private fun applySheetHeight(heightPx: Int) {
        if (heightPx <= 0 || !::sheet.isInitialized) return
        val params = sheet.layoutParams
        if (params.height == heightPx) return
        params.height = heightPx
        sheet.layoutParams = params
    }

    private fun finishWithoutTransition() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, 0, 0)
            finish()
        } else {
            finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        // The trampoline resolves its disclosure/eligibility read asynchronously; do not consume
        // launchRequest until it either finishes the activity or falls back to showSheet().
        if (trampolinePending) return
        if (launchRequest) {
            launchRequest = false
            startRecognition()
        } else if (!requestActive && !sheetState.isActive &&
            (returningFromSettings || sheetState.phase == RecognitionPhase.CONSENT)) {
            returningFromSettings = false
            refreshIdleHint()
        }
    }

    override fun onPause() {
        resumed = false
        super.onPause()
    }

    private fun refreshIdleHint() {
        if (sheetState.phase == RecognitionPhase.REJECTED) return
        // Refresh the setup hint without recording or granting one-time consent.
        when {
            !options.recognitionEnabled -> showError(R.string.recognition_disabled)
            !inputMode.allowedInWindow -> rejectRequest(inputMode)
            !RecognitionAccess.serverMode() && RecognitionAccess.selectedLocalRoute() == null ->
                showError(R.string.local_missing_model)
            sheetState.phase != RecognitionPhase.CONSENT || options.allowProviderForOfflineRequests ->
                showError(R.string.recognition_start)
        }
    }

    private fun startRecognition(allowOnce: Boolean = false) {
        if (isFinishing || isDestroyed || requestActive) return
        val previous = if (allowOnce) {
            if (sheetState.phase != RecognitionPhase.CONSENT) return
            consentProfile ?: return
        } else {
            if (sheetState.phase == RecognitionPhase.REJECTED) return
            null
        }
        if (!options.recognitionEnabled) {
            showError(R.string.recognition_disabled)
            return
        }
        if (!inputMode.allowedInWindow) return rejectRequest(inputMode)
        val input = try {
            val extras = intent.extras
            @Suppress("DEPRECATION")
            DictationWindowRequest(
                extras?.get(RecognizerIntent.EXTRA_LANGUAGE),
                extras.requestsOfflineRecognition()
            )
        } catch (_: Exception) {
            return rejectRequest(RecognitionInput.MALFORMED)
        }
        if (allowOnce) {
            if (!sheetState.allowOnce()) return
        } else {
            if (!sheetState.start()) return
            consentProfile = null
        }
        messageRes = null
        openSetup = false
        openLocalSetup = false
        val attempt = ++generation
        requestActive = true
        render()
        scope.launch {
            val decision = try {
                withTimeout(10_000) {
                    access.check(previous?.let { RecognitionAccess.RequestContext.Server(it) })
                }
            } catch (_: TimeoutCancellationException) {
                RecognitionAccess.Denied.PROFILE
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                RecognitionAccess.Denied.PROFILE
            }
            if (generation != attempt || isFinishing || isDestroyed) return@launch
            requestActive = false
            when (decision) {
                RecognitionAccess.Denied.DISABLED -> showError(R.string.recognition_disabled)
                RecognitionAccess.Denied.LOCAL_MODEL -> showError(R.string.local_missing_model)
                RecognitionAccess.Denied.PROFILE -> showError(R.string.guide_save)
                RecognitionAccess.Denied.DISCLOSURE -> {
                    showError(R.string.guide_mic)
                    startActivity(Intent(this@RecognitionActivity, MicrophonePermissionActivity::class.java))
                }
                is RecognitionAccess.Allowed -> when {
                    !ensureMicrophone() -> Unit
                    input.needsConsent(options.allowProviderForOfflineRequests, allowOnce) -> {
                        consentProfile = decision.preferences
                        activeRequestLocal = false
                        if (sheetState.needsConsent()) {
                            messageRes = R.string.recognition_offline_prompt
                            render()
                        }
                    }
                    else -> requestService(input, RecognitionAccess.RequestContext.Server(decision.preferences))
                }
                is RecognitionAccess.AllowedLocal -> if (ensureMicrophone()) {
                    requestService(input, RecognitionAccess.RequestContext.Local(decision.route))
                }
            }
        }
    }

    /** A local recording stays on the phone, so it never asks for upload consent. */
    private suspend fun ensureMicrophone(): Boolean {
        if (MicPermission.isGranted(this)) return true
        showError(R.string.error_mic_permission)
        MicPermission.requestOrOpenSettings(this, ServiceLocator.preferenceStore)
        return false
    }

    private fun requestService(input: DictationWindowRequest, context: RecognitionAccess.RequestContext) {
        // The caller may include timing hints for segmented recognition (#24).
        // Only forward the language. This window returns one final transcript.
        dispose()
        activeRequestLocal = context is RecognitionAccess.RequestContext.Local
        windowRequest = WindowRecognitionProfiles.reserve(scope, context) { showError(R.string.recognition_failed) }
        val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(WindowRecognitionProfiles.EXTRA, windowRequest)
            input.languageTag?.let { putExtra(RecognizerIntent.EXTRA_LANGUAGE, it) }
        }
        requestActive = true
        render()
        try {
            val speech = SpeechRecognizer.createSpeechRecognizer(
                this, ComponentName(this, DictationRecognitionService::class.java))
            recognizer = speech
            val attempt = generation
            fun current() = requestActive && generation == attempt && recognizer === speech && !isFinishing && !isDestroyed
            speech.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (!current()) return
                    if (!sheetState.ready()) return
                    render()
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    if (!current()) return
                    if (sheetState.endOfSpeech()) render()
                }
                override fun onError(error: Int) {
                    if (!current()) return
                    DiagnosticLog.record("Recognition", "Window failed ($inputMode, code $error)")
                    showError(when (error) {
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> R.string.error_mic_permission
                        SpeechRecognizer.ERROR_AUDIO, SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> R.string.error_mic_unavailable
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> R.string.test_status_no_speech
                        else -> R.string.recognition_failed
                    })
                }
                override fun onResults(results: Bundle?) {
                    if (!current()) return
                    val texts = recognitionResultPayload(
                        results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
                    if (texts == null) {
                        showError(R.string.test_status_no_speech)
                        return
                    }
                    if (!sheetState.acceptResult()) return
                    dispose()
                    setResult(RESULT_OK, Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, texts))
                    DiagnosticLog.record("Recognition", "Window returned result ($inputMode)")
                    finishWithoutTransition()
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            speech.startListening(request)
        } catch (_: Exception) {
            DiagnosticLog.recordFailure("Recognition", "Could not open recognizer")
            showError(R.string.recognition_failed)
        }
    }

    /** Stop is single-shot: the button and the state machine both reject a second press. */
    private fun beginTranscribing() {
        render()
        runCatching { recognizer?.stopListening() }
    }

    private fun openSettings() {
        if (!sheetState.showsSettings) return
        returningFromSettings = true
        val destination = if (openSetup) {
            val local = if (openLocalSetup) ServiceLocator.onDeviceSpeech?.settingsActivity else null
            Intent(this, local ?: SetupActivity::class.java)
        } else {
            val section = if (sheetState.phase == RecognitionPhase.CONSENT) {
                R.string.recognition_offline_allow
            } else {
                R.string.recognition_apps_allow
            }
            Intent(this, AdvancedSettingsActivity::class.java).putExtra(SettingsMode.EXTRA_SECTION, section)
        }
        startActivity(destination)
    }

    private fun cancelRequest() {
        dispose()
        finishWithoutTransition()
    }

    private fun rejectRequest(reason: RecognitionInput) {
        DiagnosticLog.record("Recognition", "Window rejected request ($reason)")
        dispose()
        messageRes = R.string.recognition_unsupported
        openSetup = false
        openLocalSetup = false
        sheetState.reject()
        render()
    }

    private fun showError(message: Int) {
        dispose()
        messageRes = message
        openLocalSetup = message == R.string.local_missing_model
        openSetup = openLocalSetup || message == R.string.guide_save
        sheetState.error()
        render()
    }

    private fun render() {
        val phase = sheetState.phase
        val statusRes = when (phase) {
            RecognitionPhase.CHECKING -> R.string.recognition_start
            RecognitionPhase.RECORDING -> R.string.status_recording
            RecognitionPhase.TRANSCRIBING -> R.string.status_transcribing
            else -> messageRes ?: R.string.recognition_start
        }
        status.setText(statusRes)
        status.maxLines = if (sheetState.isActive) 2 else 6

        when (sheetState.primaryControl) {
            RecognitionPrimaryControl.START -> {
                button.visibility = View.VISIBLE
                button.isEnabled = true
                button.setText(R.string.recognition_start)
            }
            RecognitionPrimaryControl.CHECKING -> {
                button.visibility = View.VISIBLE
                button.isEnabled = false
                button.setText(R.string.recognition_start)
            }
            RecognitionPrimaryControl.STOP -> {
                button.visibility = View.VISIBLE
                button.isEnabled = true
                button.setText(R.string.test_stop)
            }
            RecognitionPrimaryControl.TRANSCRIBING -> {
                button.visibility = View.VISIBLE
                button.isEnabled = false
                button.setText(R.string.status_transcribing)
            }
            RecognitionPrimaryControl.HIDDEN -> button.visibility = View.GONE
        }
        useOnce.visibility = if (phase == RecognitionPhase.CONSENT) View.VISIBLE else View.GONE
        progress.visibility = if (phase == RecognitionPhase.CHECKING ||
            phase == RecognitionPhase.TRANSCRIBING) View.VISIBLE else View.INVISIBLE
        if (sheetState.showsSettings) {
            settings.visibility = View.VISIBLE
            settings.setText(if (openSetup) R.string.guide_settings else R.string.settings_additional_features)
        } else {
            settings.visibility = View.GONE
        }
        val tintRes = when (phase) {
            RecognitionPhase.RECORDING -> R.color.recognition_recording
            RecognitionPhase.TRANSCRIBING -> R.color.recognition_transcribing
            RecognitionPhase.ERROR -> R.color.recognition_warning
            else -> R.color.recognition_sheet_accent
        }
        stateIcon.setColorFilter(ContextCompat.getColor(this, tintRes))
    }

    private fun dispose() {
        generation++
        consentProfile = null
        activeRequestLocal = null
        windowRequest?.let { WindowRecognitionProfiles.take(it) }
        windowRequest = null
        val old = recognizer
        recognizer = null
        requestActive = false
        runCatching { old?.cancel() }
        runCatching { old?.destroy() }
        WindowRecognitionDraft.clear()
        if (draftBuffer.clear() && ::draftController.isInitialized) draftController.render(null)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == MicPermission.REQUEST_CODE) {
            scope.launch { MicPermission.recordResult(this@RecognitionActivity, ServiceLocator.preferenceStore, grantResults) }
            if (MicPermission.isGranted(this)) startRecognition()
        }
    }

    override fun onStop() {
        if (::status.isInitialized && requestActive) showError(R.string.recognition_start)
        super.onStop()
    }

    override fun onDestroy() {
        stopObservingMode?.invoke()
        dispose()
        scope.cancel()
        super.onDestroy()
    }
}
