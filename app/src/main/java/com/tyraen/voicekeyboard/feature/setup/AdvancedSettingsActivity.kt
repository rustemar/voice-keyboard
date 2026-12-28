package com.tyraen.voicekeyboard.feature.setup

import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.Build
import android.provider.Settings
import android.speech.RecognitionService
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.app.ServiceLocator
import com.tyraen.voicekeyboard.core.config.AdvancedPreferences
import com.tyraen.voicekeyboard.core.locale.InterfaceLanguageManager
import com.tyraen.voicekeyboard.core.ui.LinkOpener
import com.tyraen.voicekeyboard.feature.recognition.RecognitionAccess
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val SETTINGS_ONLY_STATE = "advanced.settings_only"

class AdvancedSettingsActivity : AppCompatActivity() {
    private val scope = MainScope()
    private lateinit var options: AdvancedPreferences
    private var stopObservingMode: (() -> Unit)? = null

    override fun attachBaseContext(newBase: Context) =
        super.attachBaseContext(InterfaceLanguageManager.applyTo(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        // 1.17.1 could save the removed app picker in FragmentManager's state. All options
        // on this screen are persisted immediately, so rebuild it from preferences on upgrade.
        if (savedInstanceState != null && !savedInstanceState.containsKey(SETTINGS_ONLY_STATE)) {
            savedInstanceState.clear()
        }
        super.onCreate(savedInstanceState)
        setSettingsContent(R.layout.activity_advanced_settings, R.string.settings_additional_features)
        for (id in listOf(R.id.headingRecognition, R.id.headingExperiments, R.id.headingTerminal)) {
            ViewCompat.setAccessibilityHeading(findViewById(id), true)
        }
        options = AdvancedPreferences(this)
        stopObservingMode = ServiceLocator.onDeviceSpeech?.observeMode { refreshMode() }
        findViewById<SwitchCompat>(R.id.switchQuickCorrection).apply {
            isChecked = options.quickCorrectionEnabled
            setOnCheckedChangeListener { _, enabled -> options.quickCorrectionEnabled = enabled }
        }
        findViewById<SwitchCompat>(R.id.switchTextActions).apply {
            isChecked = options.textActionsEnabled
            setOnCheckedChangeListener { _, enabled -> options.textActionsEnabled = enabled }
        }
        findViewById<SwitchCompat>(R.id.switchCompactTerminal).apply {
            isChecked = options.compactTerminal
            setOnCheckedChangeListener { _, enabled -> options.compactTerminal = enabled }
        }
        findViewById<SwitchCompat>(R.id.switchReviewTerminalDictation).apply {
            isChecked = options.reviewTerminalDictation
            setOnCheckedChangeListener { _, enabled -> options.reviewTerminalDictation = enabled }
        }
        // Some builds omit both external entry points. Even the dictation window
        // needs our own service, regardless of the system's default recognizer.
        val service = Intent(RecognitionService.SERVICE_INTERFACE).setPackage(packageName)
        if (packageManager.resolveService(service, 0) == null) return
        findViewById<View>(R.id.externalDictationOptions).isVisible = true
        findViewById<SwitchCompat>(R.id.switchRecognitionOffline).setOnCheckedChangeListener { _, enabled ->
            if (options.allowProviderForOfflineRequests != enabled) {
                options.allowProviderForOfflineRequests = enabled
            }
        }
        findViewById<SwitchCompat>(R.id.switchRecognitionApps).setOnCheckedChangeListener { _, enabled ->
            if (options.recognitionEnabled == enabled) return@setOnCheckedChangeListener
            options.recognitionEnabled = enabled
            refreshRecognitionOptions()
            if (enabled) {
                scope.launch {
                    val store = ServiceLocator.preferenceStore
                    if (!store.isMicDisclosureAccepted()) {
                        if (options.recognitionEnabled && RecognitionAccess.serverMode() && !isFinishing) {
                            startActivity(Intent(this@AdvancedSettingsActivity, MicrophonePermissionActivity::class.java))
                        }
                    } else if (options.recognitionEnabled && RecognitionAccess.serverMode() && !isFinishing) {
                        MicPermission.requestOrOpenSettings(this@AdvancedSettingsActivity, store)
                    }
                }
            }
        }
        findViewById<Button>(R.id.btnRecognitionSettings).setOnClickListener {
            // On some recent builds the public voice-input action only shows assistant settings.
            // These exported language/input screens retain the actual recognizer picker. Each
            // launch is guarded: OEM builds can omit the aliases or provide a different screen.
            val compatibilityScreens = listOf(
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.LanguageSettings")),
                Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.Settings\$LanguageAndInputSettingsActivity"))
            )
            val publicScreen = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
            val screens = if (Build.VERSION.SDK_INT >= 31) compatibilityScreens + publicScreen
                else listOf(publicScreen) + compatibilityScreens
            if (screens.none { screen -> runCatching { startActivity(screen); true }.getOrDefault(false) }) {
                Toast.makeText(this, R.string.recognition_select_hint, Toast.LENGTH_LONG).show()
            }
        }
        findViewById<Button>(R.id.btnRecognitionGuide).setOnClickListener {
            LinkOpener.open(this, "https://github.com/rustemar/voice-keyboard#voice-input-for-other-apps")
        }
    }

    override fun onResume() {
        super.onResume()
        refreshMode()
    }

    private fun refreshMode() {
        val serverMode = RecognitionAccess.serverMode()
        findViewById<View>(R.id.textActionOptions).isVisible = serverMode
        findViewById<View>(R.id.compactTerminalOptions).isVisible = serverMode
        if (findViewById<View>(R.id.externalDictationOptions).isVisible) refreshRecognitionOptions()
    }

    private fun refreshRecognitionOptions() {
        val enabled = options.recognitionEnabled
        val server = RecognitionAccess.serverMode()
        findViewById<TextView>(R.id.recognitionAppsHint).setText(
            if (server) R.string.recognition_apps_hint else R.string.recognition_server_only
        )
        findViewById<View>(R.id.externalDictationDetails).isVisible = enabled && server
        findViewById<SwitchCompat>(R.id.switchRecognitionApps).apply {
            isChecked = enabled
            // A previously granted opt-in can still be revoked while dictating locally.
            isEnabled = server || enabled
        }
        findViewById<SwitchCompat>(R.id.switchRecognitionOffline).apply {
            isEnabled = enabled
            isChecked = options.allowProviderForOfflineRequests
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(SETTINGS_ONLY_STATE, true)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == MicPermission.REQUEST_CODE) {
            scope.launch { MicPermission.recordResult(this@AdvancedSettingsActivity, ServiceLocator.preferenceStore, grantResults) }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
