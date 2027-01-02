package com.tyraen.voicekeyboard.feature.setup

import android.content.Context
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Rect
import android.os.Bundle
import android.os.Build
import android.provider.Settings
import android.speech.RecognitionService
import android.view.View
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.ViewCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import com.tyraen.voicekeyboard.BuildConfig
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

/** Search can point to the prerequisite, but it never enables a service or grants consent. */
@IdRes
internal fun advancedSettingTarget(@StringRes label: Int, offlineVisible: Boolean): Int = when (label) {
    R.string.qc_beta_title -> R.id.switchQuickCorrection
    R.string.terminal_review_dictation -> R.id.switchReviewTerminalDictation
    R.string.text_actions_beta_title -> R.id.switchTextActions
    R.string.terminal_compact_show -> R.id.switchCompactTerminal
    R.string.recognition_apps_allow -> R.id.switchRecognitionApps
    R.string.recognition_offline_allow -> if (offlineVisible) R.id.switchRecognitionOffline else R.id.switchRecognitionApps
    else -> 0
}

class AdvancedSettingsActivity : AppCompatActivity() {
    private val scope = MainScope()
    private lateinit var options: AdvancedPreferences
    private var stopObservingMode: (() -> Unit)? = null
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshOptions() }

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
        if (savedInstanceState == null) revealSearchResult(intent.getIntExtra(SettingsMode.EXTRA_SECTION, 0))
        // In the combined keyboard the letter panel belongs with its typing options.
        findViewById<View>(R.id.switchQuickCorrection).isVisible = !BuildConfig.COMBINED_KEYBOARD
        findViewById<View>(R.id.quickCorrectionHint).isVisible = !BuildConfig.COMBINED_KEYBOARD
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
            if (enabled) {
                scope.launch {
                    val store = ServiceLocator.preferenceStore
                    if (!(MicPermission.disclosureAccepted(this@AdvancedSettingsActivity, store) ?: return@launch)) {
                        if (options.recognitionEnabled && !isFinishing) {
                            startActivity(Intent(this@AdvancedSettingsActivity, MicrophonePermissionActivity::class.java))
                        }
                    } else if (options.recognitionEnabled && !isFinishing) {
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

    private fun revealSearchResult(label: Int) {
        if (label == 0) return
        val scroll = findViewById<ScrollView>(R.id.advancedSettingsScroll)
        scroll.doOnPreDraw {
            val target = advancedSettingTarget(label, findViewById<View>(R.id.switchRecognitionOffline).isShown)
            if (target == 0) return@doOnPreDraw
            val field = findViewById<View>(target)
            if (!field.isShown) return@doOnPreDraw
            val bounds = Rect()
            field.getDrawingRect(bounds)
            scroll.offsetDescendantRectToMyCoords(field, bounds)
            scroll.scrollTo(0, (bounds.top - (48 * resources.displayMetrics.density).toInt()).coerceAtLeast(0))
        }
    }

    override fun onStart() {
        super.onStart()
        stopObservingMode = ServiceLocator.onDeviceSpeech?.observeMode { refreshOptions() }
        options.register(preferenceListener)
        refreshOptions()
    }

    override fun onStop() {
        stopObservingMode?.invoke()
        stopObservingMode = null
        options.unregister(preferenceListener)
        super.onStop()
    }

    private fun refreshOptions() {
        // Another settings window or an import can change these while this screen is open.
        fun bind(id: Int, checked: Boolean, update: (Boolean) -> Unit) {
            findViewById<SwitchCompat>(id).apply {
                setOnCheckedChangeListener(null)
                isChecked = checked
                setOnCheckedChangeListener { _, enabled -> update(enabled) }
            }
        }
        bind(R.id.switchQuickCorrection, options.quickCorrectionEnabled) { options.quickCorrectionEnabled = it }
        bind(R.id.switchTextActions, options.textActionsEnabled) { options.textActionsEnabled = it }
        bind(R.id.switchCompactTerminal, options.compactTerminal) { options.compactTerminal = it }
        bind(R.id.switchReviewTerminalDictation, options.reviewTerminalDictation) { options.reviewTerminalDictation = it }
        val serverMode = RecognitionAccess.serverMode()
        val showExperiments = !BuildConfig.COMBINED_KEYBOARD || serverMode
        findViewById<View>(R.id.headingExperiments).isVisible = showExperiments
        findViewById<View>(R.id.experimentalOptions).isVisible = showExperiments
        findViewById<View>(R.id.textActionOptions).isVisible = serverMode
        findViewById<View>(R.id.compactTerminalOptions).isVisible = serverMode
        if (findViewById<View>(R.id.externalDictationOptions).isVisible) refreshRecognitionOptions()
    }

    private fun refreshRecognitionOptions() {
        val enabled = options.recognitionEnabled
        val server = RecognitionAccess.serverMode()
        findViewById<TextView>(R.id.recognitionAppsHint).setText(when {
            server -> R.string.recognition_apps_hint
            RecognitionAccess.selectedLocalRoute() == null -> R.string.local_missing_model
            else -> R.string.local_edit_private
        })
        findViewById<View>(R.id.externalDictationDetails).isVisible = enabled
        // Skipping the upload confirmation is a server-only option.
        findViewById<View>(R.id.switchRecognitionOffline).isVisible = server
        findViewById<View>(R.id.recognitionOfflineHint).isVisible = server
        findViewById<SwitchCompat>(R.id.switchRecognitionApps).apply {
            isChecked = enabled
            isEnabled = true
            setTextColor(getColor(R.color.key_text))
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
