package com.tyraen.voicekeyboard.feature.recognition

import android.content.Context
import android.content.ContextParams
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.tyraen.voicekeyboard.app.ServiceLocator
import com.tyraen.voicekeyboard.core.config.AdvancedPreferences
import com.tyraen.voicekeyboard.core.logging.DiagnosticLog
import com.tyraen.voicekeyboard.feature.audio.CaptureFinalization
import com.tyraen.voicekeyboard.feature.audio.MicrophoneCaptureSession
import com.tyraen.voicekeyboard.feature.audio.MicrophoneGate
import com.tyraen.voicekeyboard.feature.audio.RecordingFeedbackSession
import com.tyraen.voicekeyboard.feature.audio.RecordingSoundPlayer
import com.tyraen.voicekeyboard.feature.setup.MicPermission
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import java.util.Locale

/** A short, caller-owned session in the active dictation mode. It never uses the keyboard queue or history. */
class DictationRecognitionService : RecognitionService() {
    private val scope = MainScope()
    private lateinit var options: AdvancedPreferences
    private lateinit var access: RecognitionAccess
    private var stopObservingMode: (() -> Unit)? = null
    private lateinit var recordingSounds: RecordingSoundPlayer
    private var active: Request? = null

    private class Request(
        val callback: Callback,
        val captureContext: Context,
        val recordingFeedback: RecordingFeedbackSession,
        val local: Boolean
    ) {
        var loading: Job? = null
        var capture: MicrophoneCaptureSession? = null
        var session: RecognitionSession? = null
        var early: OnDeviceSpeech.Early? = null
        var draftJob: Job? = null
        var route: OnDeviceSpeech.Route? = null
    }

    private val optionListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == AdvancedPreferences.RECOGNITION_ENABLED && !options.recognitionEnabled) {
            active?.let { fail(it, SpeechRecognizer.ERROR_CLIENT) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        recordingSounds = ServiceLocator.recordingSounds
        options = AdvancedPreferences(this)
        access = RecognitionAccess.create(this, options)
        options.register(optionListener)
        stopObservingMode = ServiceLocator.onDeviceSpeech?.observeMode {
            // A request never changes destination. Switching modes or choosing another local
            // model cancels it during mic capture, WAV finalization or a pending call instead
            // of continuing locally or on a server.
            val request = active ?: return@observeMode
            val changedRoute = request.local && request.route != null &&
                request.route != RecognitionAccess.selectedLocalRoute()
            if (RecognitionAccess.localMode() != request.local || changedRoute) {
                fail(request, SpeechRecognizer.ERROR_CLIENT)
            }
        }
    }

    override fun onStartListening(recognizerIntent: Intent, listener: Callback) {
        val input = recognizerIntent.readRecognitionInput()
        if (!MicPermission.isGranted(this)) {
            // Android 12+ checks the full caller/proxy permission chain after this method and
            // emits its own error. Sending another one here would duplicate the terminal event.
            if (Build.VERSION.SDK_INT < 31) error(listener, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
            return
        }
        // Direct clients expect actual segment callbacks. Only the window can
        // offer a single result and ask to use a provider for offline requests.
        if (!input.allowedInService) {
            DiagnosticLog.record("Recognition", "Service rejected request ($input)")
            error(listener, SpeechRecognizer.ERROR_CLIENT)
            return
        }
        val offline = try {
            recognizerIntent.extras.requestsOfflineRecognition()
        } catch (_: Exception) {
            DiagnosticLog.record("Recognition", "Service rejected malformed request")
            error(listener, SpeechRecognizer.ERROR_CLIENT)
            return
        }
        // On-device recognition fulfills an offline request without leaving the phone.
        if (offline && RecognitionAccess.serverMode()) {
            DiagnosticLog.record("Recognition", "Service rejected offline request")
            error(listener, SpeechRecognizer.ERROR_CLIENT)
            return
        }
        if (!options.recognitionEnabled) {
            error(listener, SpeechRecognizer.ERROR_CLIENT)
            return
        }
        if (active != null || MicrophoneGate.shared.isBusy) {
            error(listener, SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
            return
        }

        val language = try {
            // A few clients send Locale despite the documented String extra. Both represent a
            // language; arbitrary parcelables and malformed tags are rejected without a crash.
            @Suppress("DEPRECATION")
            val supplied = recognizerIntent.extras?.get(RecognizerIntent.EXTRA_LANGUAGE)
            val tag = when (supplied) {
                null -> null
                is String -> supplied
                is Locale -> supplied.toLanguageTag()
                else -> throw IllegalArgumentException("Invalid language")
            }
            RecognitionLanguage.resolve(tag, Locale.getDefault().toLanguageTag())
                ?: throw IllegalArgumentException("Invalid language")
        } catch (_: Exception) {
            error(listener, languageError())
            return
        }

        val windowProfile = try {
            if (recognizerIntent.hasExtra(WindowRecognitionProfiles.EXTRA)) {
                val id = requireNotNull(recognizerIntent.getStringExtra(WindowRecognitionProfiles.EXTRA))
                requireNotNull(WindowRecognitionProfiles.take(id))
            } else null
        } catch (_: Exception) {
            error(listener, SpeechRecognizer.ERROR_CLIENT)
            return
        }
        val attributed = try {
            if (Build.VERSION.SDK_INT >= 31) {
                createContext(ContextParams.Builder()
                    .setNextAttributionSource(listener.callingAttributionSource).build())
            } else this
        } catch (_: Exception) {
            error(listener, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
            return
        }
        val request = Request(listener, attributed, recordingSounds.newSession(), RecognitionAccess.localMode())
        active = request
        val load = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val decision = withTimeout(10_000) { access.check(windowProfile) }
                ensureActive()
                if (active !== request) return@launch
                // The mode was captured before the microphone opened. A change never falls back.
                if (RecognitionAccess.localMode() != request.local) {
                    fail(request, SpeechRecognizer.ERROR_CLIENT)
                    return@launch
                }
                if (decision !is RecognitionAccess.Allowed && decision !is RecognitionAccess.AllowedLocal) {
                    fail(request, if (decision == RecognitionAccess.Denied.DISCLOSURE)
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS else SpeechRecognizer.ERROR_CLIENT)
                    return@launch
                }
                if (MicrophoneGate.shared.isBusy) {
                    fail(request, SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
                    return@launch
                }
                val serverPrefs = (decision as? RecognitionAccess.Allowed)?.preferences
                val route = (decision as? RecognitionAccess.AllowedLocal)?.route
                val localDevice = if (route != null) ServiceLocator.onDeviceSpeech else null
                if (route != null && localDevice == null) {
                    fail(request, SpeechRecognizer.ERROR_CLIENT)
                    return@launch
                }
                request.route = route
                val capture = MicrophoneCaptureSession(request.captureContext)
                request.capture = capture
                // An external window is driven by its Stop button: do not end on silence or an
                // initial pause. The ten-minute ceiling matches the local capture limit.
                val sessionLimits = if (windowProfile != null) RecognitionSession.Limits(
                    maximumCaptureMs = OnDeviceSpeech.MAX_SECONDS * 1_000L,
                    maximumRequestMs = OnDeviceSpeech.MAX_SECONDS * 1_000L,
                    automaticStop = false
                ) else RecognitionSession.Limits()
                val session = RecognitionSession(
                    capture = object : RecognitionSession.Capture {
                        override fun start(onAmplitude: (Int) -> Unit): Boolean {
                            if (!MicPermission.isGranted(this@DictationRecognitionService)) throw SecurityException()
                            val began = if (route != null) {
                                // The external window always shows a live draft for TinyASR, even when
                                // the keyboard live-preview preference is off.
                                val early = runCatching { localDevice!!.beginEarly(route, preview = true) }.getOrNull()
                                request.early = early
                                early?.draft?.let { draft ->
                                    request.draftJob = scope.launch {
                                        draft.collect { WindowRecognitionDraft.update(it) }
                                    }
                                }
                                capture.beginPcm(
                                    maxDurationSeconds = OnDeviceSpeech.MAX_SECONDS,
                                    onAmplitude = onAmplitude,
                                    onPcm = null,
                                    onWritten = early?.let { it::progress },
                                    onUnexpectedStop = { request.session?.stop() }
                                )
                            } else {
                                capture.beginForUpload(serverPrefs!!.effectiveAudioUploadFormat, onAmplitude) {
                                    request.session?.stop()
                                }
                            }
                            if (began) request.recordingFeedback.started(serverPrefs?.recordingSoundsEnabled == true)
                            return began
                        }

                        override fun finish(): CaptureFinalization {
                            request.early?.stop()
                            WindowRecognitionDraft.clear()
                            val pending = capture.finalizeAsync()
                            request.recordingFeedback.stopped()
                            return pending
                        }

                        override fun abort() {
                            capture.abort()
                            request.recordingFeedback.stopped()
                            request.early?.cancel()
                            WindowRecognitionDraft.clear()
                        }
                    },
                    speechClient = if (route != null) localSpeechClient(localDevice!!) { request.early }
                        else ServiceLocator.speechToTextClient,
                    trustStillCurrent = {
                        // The comparison covers the pinned server profile or local route. Run it
                        // only once the final audio is ready.
                        val allowed = if (route != null) {
                            access.check(RecognitionAccess.RequestContext.Local(route)) is RecognitionAccess.AllowedLocal
                        } else {
                            access.check(RecognitionAccess.RequestContext.Server(serverPrefs!!)) is RecognitionAccess.Allowed
                        }
                        allowed && active === request &&
                            MicPermission.isGranted(this@DictationRecognitionService)
                    },
                    scope = scope,
                    elapsedRealtime = SystemClock::elapsedRealtime,
                    callbacks = object : RecognitionSession.Callbacks {
                        override fun onReady() = notify(request) { readyForSpeech(Bundle()) }
                        override fun onBeginningOfSpeech() = notify(request) { beginningOfSpeech() }
                        override fun onRmsChanged(value: Float) = notify(request) { rmsChanged(value) }
                        override fun onEndOfSpeech() = notify(request) { endOfSpeech() }
                        override fun onResults(text: String) {
                            complete(request) {
                                results(Bundle().apply {
                                    putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text))
                                })
                            }
                        }
                        override fun onError(error: RecognitionSession.Error) {
                            complete(request) { error(errorCode(error)) }
                        }
                    },
                    limits = sessionLimits
                )
                request.session = session
                val config = if (route != null) TranscriptionConfig(
                    apiKey = "", endpoint = OnDeviceSpeech.ENDPOINT, model = route.model,
                    language = route.language, prompt = "", candidates = route.candidates
                ) else TranscriptionConfig(
                    serverPrefs!!.apiKey, serverPrefs.endpoint, serverPrefs.model, language, "",
                    authMode = serverPrefs.authMode, privateCa = serverPrefs.privateCa
                )
                session.start(config)
            } catch (_: TimeoutCancellationException) {
                fail(request, SpeechRecognizer.ERROR_CLIENT)
            } catch (_: CancellationException) {
                // Cancellation by stop, client death, service destruction or option disable is
                // already handled by the corresponding owner. Never emit another terminal event.
            } catch (e: Exception) {
                DiagnosticLog.recordFailure("Recognition", "Could not start recognition", e)
                fail(request, SpeechRecognizer.ERROR_CLIENT)
            }
        }
        request.loading = load
        load.start()
    }

    override fun onStopListening(listener: Callback) {
        val request = active?.takeIf { it.callback === listener } ?: return
        // Stopping before settings have loaded must never start a microphone afterwards.
        val session = request.session
        if (session == null) fail(request, SpeechRecognizer.ERROR_NO_MATCH) else session.stop()
    }

    override fun onCancel(listener: Callback) {
        active?.takeIf { it.callback === listener }?.let(::cancel)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        active?.let(::cancel)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        active?.let(::cancel)
        stopObservingMode?.invoke()
        options.unregister(optionListener)
        scope.cancel()
        super.onDestroy()
    }

    private fun cancel(request: Request) {
        if (active !== request) {
            return
        }
        active = null
        request.loading?.cancel()
        request.draftJob?.cancel()
        request.session?.cancel()
        request.capture?.release()
        request.early?.cancel()
        request.early = null
        WindowRecognitionDraft.clear()
        request.recordingFeedback.stopped()
    }

    private fun fail(request: Request, code: Int) {
        if (active !== request) {
            return
        }
        cancel(request)
        error(request.callback, code)
    }

    private fun notify(request: Request, block: Callback.() -> Unit) {
        if (active !== request) return
        try { request.callback.block() } catch (_: Exception) { cancel(request) }
    }

    private fun complete(request: Request, block: Callback.() -> Unit) {
        if (active !== request) return
        active = null
        request.draftJob?.cancel()
        request.capture?.release()
        request.early?.cancel()
        request.early = null
        WindowRecognitionDraft.clear()
        request.recordingFeedback.stopped()
        try { request.callback.block() } catch (_: Exception) { /* Client has gone away. */ }
    }

    private fun error(callback: Callback, code: Int) {
        try { callback.error(code) } catch (_: Exception) { /* Client has gone away. */ }
    }

    private fun languageError() = if (Build.VERSION.SDK_INT >= 31) {
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
    } else SpeechRecognizer.ERROR_CLIENT

    private fun errorCode(error: RecognitionSession.Error): Int = when (error) {
        RecognitionSession.Error.AUDIO -> SpeechRecognizer.ERROR_AUDIO
        RecognitionSession.Error.SPEECH_TIMEOUT -> SpeechRecognizer.ERROR_SPEECH_TIMEOUT
        RecognitionSession.Error.NO_MATCH -> SpeechRecognizer.ERROR_NO_MATCH
        RecognitionSession.Error.NETWORK -> SpeechRecognizer.ERROR_NETWORK
        RecognitionSession.Error.NETWORK_TIMEOUT -> SpeechRecognizer.ERROR_NETWORK_TIMEOUT
        RecognitionSession.Error.SERVER -> SpeechRecognizer.ERROR_SERVER
        RecognitionSession.Error.CLIENT -> SpeechRecognizer.ERROR_CLIENT
        RecognitionSession.Error.INSUFFICIENT_PERMISSIONS -> SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
        RecognitionSession.Error.RECOGNIZER_BUSY -> SpeechRecognizer.ERROR_RECOGNIZER_BUSY
        RecognitionSession.Error.LANGUAGE_NOT_SUPPORTED -> languageError()
        RecognitionSession.Error.TOO_MANY_REQUESTS -> if (Build.VERSION.SDK_INT >= 31) {
            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS
        } else SpeechRecognizer.ERROR_SERVER
    }
}
