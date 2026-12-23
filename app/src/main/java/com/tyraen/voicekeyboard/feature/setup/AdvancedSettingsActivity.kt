package com.tyraen.voicekeyboard.feature.setup

import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.os.Build
import android.provider.Settings
import android.widget.Button
import android.widget.Switch
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.app.ServiceLocator
import com.tyraen.voicekeyboard.core.config.AdvancedPreferences
import com.tyraen.voicekeyboard.core.locale.InterfaceLanguageManager
import com.tyraen.voicekeyboard.core.ui.LinkOpener
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val SETTINGS_ONLY_STATE = "advanced.settings_only"

class AdvancedSettingsActivity : AppCompatActivity() {
    private val scope = MainScope()
    private lateinit var options: AdvancedPreferences

    override fun attachBaseContext(newBase: Context) =
        super.attachBaseContext(InterfaceLanguageManager.applyTo(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        // 1.17.1 could save the removed app picker in FragmentManager's state. All options
        // on this screen are persisted immediately, so rebuild it from preferences on upgrade.
        if (savedInstanceState != null && !savedInstanceState.containsKey(SETTINGS_ONLY_STATE)) {
            savedInstanceState.clear()
        }
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_advanced_settings)
        options = AdvancedPreferences(this)
        findViewById<Switch>(R.id.switchQuickCorrection).apply {
            isChecked = options.quickCorrectionEnabled
            setOnCheckedChangeListener { _, enabled -> options.quickCorrectionEnabled = enabled }
        }
        findViewById<Switch>(R.id.switchTextActions).apply {
            isChecked = options.textActionsEnabled
            setOnCheckedChangeListener { _, enabled -> options.textActionsEnabled = enabled }
        }
        findViewById<Switch>(R.id.switchCompactTerminal).apply {
            isChecked = options.compactTerminal
            setOnCheckedChangeListener { _, enabled -> options.compactTerminal = enabled }
        }
        findViewById<SwitchCompat>(R.id.switchReviewTerminalDictation).apply {
            isChecked = options.reviewTerminalDictation
            setOnCheckedChangeListener { _, enabled -> options.reviewTerminalDictation = enabled }
        }
        findViewById<SwitchCompat>(R.id.switchRecognitionOffline).setOnCheckedChangeListener { _, enabled ->
            if (options.allowProviderForOfflineRequests != enabled) {
                options.allowProviderForOfflineRequests = enabled
            }
        }
        findViewById<SwitchCompat>(R.id.switchRecognitionApps).setOnCheckedChangeListener { _, enabled ->
            if (options.recognitionEnabled == enabled) return@setOnCheckedChangeListener
            options.recognitionEnabled = enabled
            refreshRecognitionOptions()
            if (enabled && !MicPermission.isGranted(this)) {
                scope.launch {
                    MicPermission.requestOrOpenSettings(this@AdvancedSettingsActivity, ServiceLocator.preferenceStore)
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
        refreshRecognitionOptions()
    }

    private fun refreshRecognitionOptions() {
        val enabled = options.recognitionEnabled
        findViewById<SwitchCompat>(R.id.switchRecognitionApps).isChecked = enabled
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
