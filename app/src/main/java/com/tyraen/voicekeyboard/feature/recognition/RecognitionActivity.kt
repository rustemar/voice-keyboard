package com.tyraen.voicekeyboard.feature.recognition

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.app.ServiceLocator
import com.tyraen.voicekeyboard.core.config.AdvancedPreferences
import com.tyraen.voicekeyboard.core.config.UserPreferences
import com.tyraen.voicekeyboard.core.locale.InterfaceLanguageManager
import com.tyraen.voicekeyboard.core.logging.DiagnosticLog
import com.tyraen.voicekeyboard.feature.setup.AdvancedSettingsActivity
import com.tyraen.voicekeyboard.feature.setup.MicPermission
import com.tyraen.voicekeyboard.feature.setup.MicrophonePermissionActivity
import com.tyraen.voicekeyboard.feature.setup.SettingsMode
import com.tyraen.voicekeyboard.feature.setup.SetupActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** Standard visible activity result for apps that launch ACTION_RECOGNIZE_SPEECH. */
class RecognitionActivity : AppCompatActivity() {
    private val scope = MainScope()
    private var recognizer: SpeechRecognizer? = null
    private var listening = false
    private var requestActive = false
    private var launchRequest = false
    private var returningFromSettings = false
    private var openSetup = false
    private var generation = 0L
    private lateinit var options: AdvancedPreferences
    private lateinit var access: RecognitionAccess
    private var stopObservingMode: (() -> Unit)? = null
    private var consentProfile: UserPreferences? = null
    private var windowRequest: String? = null
    private lateinit var inputMode: RecognitionInput
    private lateinit var status: TextView
    private lateinit var button: Button
    private lateinit var useOnce: Button
    private lateinit var progress: ProgressBar
    private lateinit var settings: Button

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
        setContentView(R.layout.activity_recognition)
        status = findViewById(R.id.recognitionStatus)
        button = findViewById(R.id.btnRecognitionStartStop)
        useOnce = findViewById(R.id.btnRecognitionUseOnce)
        useOnce.setOnClickListener {
            if (useOnce.isShown) startRecognition(allowOnce = true)
        }
        progress = findViewById(R.id.recognitionProgress)
        button.setOnClickListener {
            if (listening) {
                listening = false
                button.isEnabled = false
                status.setText(R.string.status_transcribing)
                progress.visibility = View.VISIBLE
                recognizer?.stopListening()
            } else if (!requestActive) startRecognition()
        }
        findViewById<Button>(R.id.btnRecognitionCancel).setOnClickListener { dispose(); finish() }
        settings = findViewById(R.id.btnRecognitionAdvanced)
        settings.setOnClickListener {
            returningFromSettings = true
            val destination = if (openSetup) Intent(this, SetupActivity::class.java) else {
                val section = if (useOnce.isShown) R.string.recognition_offline_allow else R.string.recognition_apps_allow
                Intent(this, AdvancedSettingsActivity::class.java).putExtra(SettingsMode.EXTRA_SECTION, section)
            }
            startActivity(destination)
        }
        stopObservingMode = ServiceLocator.onDeviceSpeech?.observeMode {
            if (!RecognitionAccess.serverMode() && (requestActive || consentProfile != null)) {
                showError(R.string.recognition_server_only)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (launchRequest) {
            launchRequest = false
            startRecognition()
        } else if (!requestActive && (returningFromSettings || useOnce.visibility == View.VISIBLE)) {
            returningFromSettings = false
            // Refresh the setup hint without recording or granting one-time consent.
            if (!options.recognitionEnabled) showError(R.string.recognition_disabled)
            else if (!inputMode.allowedInWindow) rejectRequest(inputMode)
            else if (!RecognitionAccess.serverMode()) showError(R.string.recognition_server_only)
            else if (useOnce.visibility != View.VISIBLE || options.allowProviderForOfflineRequests) {
                showError(R.string.recognition_start)
            }
        }
    }

    private fun startRecognition(allowOnce: Boolean = false) {
        if (isFinishing || isDestroyed || requestActive) return
        val previous = if (allowOnce) consentProfile ?: return else null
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
        val attempt = ++generation
        requestActive = true
        button.isEnabled = false
        useOnce.visibility = View.GONE
        progress.visibility = View.VISIBLE
        scope.launch {
            val decision = try {
                withTimeout(10_000) { access.check(previous) }
            } catch (_: TimeoutCancellationException) {
                RecognitionAccess.Denied.PROFILE
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                RecognitionAccess.Denied.PROFILE
            }
            if (generation != attempt || isFinishing || isDestroyed) return@launch
            requestActive = false
            progress.visibility = View.INVISIBLE
            when (decision) {
                RecognitionAccess.Denied.DISABLED -> showError(R.string.recognition_disabled)
                RecognitionAccess.Denied.SERVER_ONLY -> showError(R.string.recognition_server_only)
                RecognitionAccess.Denied.PROFILE -> showError(R.string.guide_save)
                RecognitionAccess.Denied.DISCLOSURE -> {
                    showError(R.string.guide_mic)
                    startActivity(Intent(this@RecognitionActivity, MicrophonePermissionActivity::class.java))
                }
                is RecognitionAccess.Allowed -> when {
                    !MicPermission.isGranted(this@RecognitionActivity) -> {
                        showError(R.string.error_mic_permission)
                        MicPermission.requestOrOpenSettings(this@RecognitionActivity, ServiceLocator.preferenceStore)
                    }
                    input.needsConsent(options.allowProviderForOfflineRequests, allowOnce) -> {
                        consentProfile = decision.preferences
                        status.setText(R.string.recognition_offline_prompt)
                        button.visibility = View.GONE
                        useOnce.visibility = View.VISIBLE
                    }
                    else -> requestService(input, decision.preferences)
                }
            }
        }
    }

    private fun requestService(input: DictationWindowRequest, profile: UserPreferences) {
        // The caller may include timing hints for segmented recognition (#24).
        // Only forward the language. This window returns one final transcript.
        dispose()
        windowRequest = WindowRecognitionProfiles.reserve(scope, profile) { showError(R.string.recognition_failed) }
        val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(WindowRecognitionProfiles.EXTRA, windowRequest)
            input.languageTag?.let { putExtra(RecognizerIntent.EXTRA_LANGUAGE, it) }
        }
        useOnce.visibility = View.GONE
        button.visibility = View.VISIBLE
        requestActive = true
        button.isEnabled = false
        progress.visibility = View.VISIBLE
        status.setText(R.string.recognition_start)
        try {
            val speech = SpeechRecognizer.createSpeechRecognizer(
                this, ComponentName(this, DictationRecognitionService::class.java))
            recognizer = speech
            val attempt = generation
            fun current() = requestActive && generation == attempt && recognizer === speech && !isFinishing && !isDestroyed
            speech.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (!current()) return
                    listening = true
                    button.isEnabled = true
                    button.setText(R.string.test_stop)
                    status.setText(R.string.status_recording)
                    progress.visibility = View.INVISIBLE
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    if (!current()) return
                    listening = false
                    button.isEnabled = false
                    status.setText(R.string.status_transcribing)
                    progress.visibility = View.VISIBLE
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
                    val texts = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    if (texts.isNullOrEmpty()) { showError(R.string.test_status_no_speech); return }
                    dispose()
                    setResult(RESULT_OK, Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, texts))
                    DiagnosticLog.record("Recognition", "Window returned result ($inputMode)")
                    finish()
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

    private fun rejectRequest(reason: RecognitionInput) {
        DiagnosticLog.record("Recognition", "Window rejected request ($reason)")
        showError(R.string.recognition_unsupported)
        // Neither retrying the same input nor changing provider settings can fix it.
        button.visibility = View.GONE
        settings.visibility = View.GONE
    }

    private fun showError(message: Int) {
        dispose()
        status.setText(message)
        progress.visibility = View.INVISIBLE
        useOnce.visibility = View.GONE
        button.visibility = View.VISIBLE
        button.isEnabled = true
        button.setText(R.string.recognition_start)
        openSetup = message == R.string.recognition_server_only || message == R.string.guide_save
        settings.setText(if (openSetup) R.string.guide_settings else R.string.settings_additional_features)
    }

    private fun dispose() {
        generation++
        consentProfile = null
        windowRequest?.let { WindowRecognitionProfiles.take(it) }
        windowRequest = null
        val old = recognizer
        recognizer = null
        requestActive = false
        listening = false
        runCatching { old?.cancel() }
        runCatching { old?.destroy() }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == MicPermission.REQUEST_CODE) {
            scope.launch { MicPermission.recordResult(this@RecognitionActivity, ServiceLocator.preferenceStore, grantResults) }
            if (MicPermission.isGranted(this)) startRecognition()
        }
    }

    override fun onStop() {
        if (requestActive) showError(R.string.recognition_start)
        super.onStop()
    }

    override fun onDestroy() {
        stopObservingMode?.invoke()
        dispose()
        scope.cancel()
        super.onDestroy()
    }
}
