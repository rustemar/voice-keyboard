package com.tyraen.voicekeyboard.app

import android.app.Application
import android.content.Context
import android.os.Build
import com.tyraen.voicekeyboard.BuildConfig
import com.tyraen.voicekeyboard.core.config.ThemeManager
import com.tyraen.voicekeyboard.core.locale.InterfaceLanguageManager
import com.tyraen.voicekeyboard.core.logging.DiagnosticLog
import com.tyraen.voicekeyboard.core.logging.FaultCapture
import com.tyraen.voicekeyboard.core.ui.ImeHeightTracker
import com.tyraen.voicekeyboard.feature.audio.MicrophoneCaptureSession
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

open class DictationApp : Application() {

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(InterfaceLanguageManager.applyTo(base))
    }

    override fun onCreate() {
        super.onCreate()
        ServiceLocator.initialize(this)
        ThemeManager.apply(this)
        FaultCapture.attach(this)
        registerActivityLifecycleCallbacks(ImeHeightTracker.activityCallbacks())
        DiagnosticLog.init(filesDir)
        DiagnosticLog.record(
            "App",
            "Application started, v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}), " +
                "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        )

        // Resume any recordings that failed to transcribe in a previous session, and keep retrying
        // them whenever validated internet becomes available. Registered exactly once, process-wide.
        // The same queue can hold provider recordings made before a switch to local speech.
        ServiceLocator.connectivityMonitor.register {
            ServiceLocator.transcriptionQueue.onNetworkAvailable()
        }
        ServiceLocator.transcriptionQueue.bootstrap()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                ServiceLocator.pendingTranscriptStore.ensureLoaded()
            } catch (e: Exception) {
                DiagnosticLog.recordFailure("App", "Could not load saved dictations", e)
            }
            try {
                ServiceLocator.preferenceStore.normalizeStoredPrompts()
            } catch (e: IOException) {
                // A failed migration must not crash every entry point or reset saved profiles.
                DiagnosticLog.recordFailure("App", "Could not normalize saved prompts", e)
            }
            MicrophoneCaptureSession.deleteLegacyRecordings(this@DictationApp)
            // Releases 1.17.0 and 1.17.1 saved the per-app keyboard selection here.
            try {
                deleteSharedPreferences("app_keyboards")
            } catch (e: RuntimeException) {
                DiagnosticLog.recordFailure("App", "Could not remove retired keyboard preferences", e)
            }
        }
    }
}
