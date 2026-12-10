package com.tyraen.voicekeyboard.feature.setup

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.view.ViewCompat
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.app.ServiceLocator
import com.tyraen.voicekeyboard.core.config.PreferenceStore
import com.tyraen.voicekeyboard.core.config.AdvancedPreferences
import com.tyraen.voicekeyboard.core.config.AudioUploadFormat
import com.tyraen.voicekeyboard.core.config.ProviderPresets
import com.tyraen.voicekeyboard.core.config.SilenceAutoStopSettings
import com.tyraen.voicekeyboard.core.config.ThemeManager
import com.tyraen.voicekeyboard.core.config.UserPreferences
import com.tyraen.voicekeyboard.core.locale.InterfaceLanguageManager
import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import com.tyraen.voicekeyboard.core.network.ApiEndpoint
import com.tyraen.voicekeyboard.core.logging.DiagnosticLog
import com.tyraen.voicekeyboard.core.logging.FaultCapture
import com.tyraen.voicekeyboard.core.ui.LinkOpener
import com.tyraen.voicekeyboard.feature.audio.MicrophoneCaptureSession
import com.tyraen.voicekeyboard.feature.postprocessing.PostProcessingActivity
import com.tyraen.voicekeyboard.feature.transcription.SpeechToTextClient
import com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig
import com.tyraen.voicekeyboard.feature.transcription.WhisperPromptBuilder
import com.tyraen.voicekeyboard.feature.vocabulary.VocabularyActivity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.*
import java.text.NumberFormat

class SetupActivity : AppCompatActivity() {

    companion object {
        private const val RECOGNITION_FORM_STATE = "recognition_form"
        private const val AUDIO_UPLOAD_FORMAT_STATE = "audioUploadFormat"
        private const val COLOR_OK = "#4CAF50"
        private const val COLOR_ERROR = "#EF4444"
        private const val COLOR_WARN = "#FBBF24"
        private const val PRIVACY_URL = "https://github.com/rustemar/voice-keyboard/blob/main/PRIVACY.md"

        // A tap already admitted here must survive closing or recreating this activity. Keep all
        // keyboard-option writes, including Apply, ordered so an older form cannot undo a new tap.
        private val settingsWriteScope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
        private var pendingSettingsWrite: Deferred<Result<Unit>>? = null

        private fun enqueueSettingsWrite(write: suspend () -> Unit): Deferred<Result<Unit>> {
            val previous = pendingSettingsWrite
            return settingsWriteScope.async {
                previous?.join()
                try {
                    write()
                    Result.success(Unit)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    DiagnosticLog.recordFailure("Settings", "Could not save settings", error)
                    Result.failure(error)
                }
            }.also { pendingSettingsWrite = it }
        }
    }

    private lateinit var spinnerTheme: Spinner
    private lateinit var spinnerLanguage: Spinner
    private lateinit var spinnerSttPreset: Spinner
    private lateinit var spinnerAudioUploadFormat: Spinner
    private lateinit var openRouterSpeechOptions: View
    private lateinit var txtOpenRouterModel: TextView
    private lateinit var editApiKey: EditText
    private lateinit var editEndpoint: EditText
    private lateinit var txtEndpointWarning: TextView
    private lateinit var editModel: EditText
    private lateinit var editLanguage: EditText
    private lateinit var editPrompt: EditText
    private lateinit var switchSavedActionsLeft: Switch
    private lateinit var switchAutoRecord: Switch
    private lateinit var switchKeepScreenOnWhileRecording: CompoundButton
    private lateinit var switchRecordingSounds: Switch
    private lateinit var switchMicrophoneHaptics: Switch
    private lateinit var btnPreviewRecordingSounds: Button
    private lateinit var switchReturnToPreviousKeyboard: Switch
    private lateinit var switchSilenceAutoStop: Switch
    private lateinit var switchAutoSendAfterSilence: Switch
    private lateinit var seekSilenceAutoStopPause: SeekBar
    private lateinit var txtSilenceAutoStopPause: TextView
    private lateinit var txtSilenceAutoStopMin: TextView
    private lateinit var txtSilenceAutoStopMax: TextView
    private lateinit var switchAddSpace: Switch
    private lateinit var switchSingleWordStripPunct: Switch
    private lateinit var switchUpdateCheck: Switch
    private lateinit var txtApiStatus: TextView
    private lateinit var txtTestResult: TextView
    private lateinit var txtTestStatus: TextView
    private lateinit var txtKeyboardStatus: TextView
    private lateinit var txtActiveKeyboardHint: TextView
    private lateinit var btnEnableKeyboard: Button
    private lateinit var btnSwitchKeyboard: Button
    private lateinit var btnTestRecord: Button
    private lateinit var btnTestClear: Button
    private lateinit var btnApply: Button
    private lateinit var btnSaveLogs: Button
    private lateinit var btnShareLogs: Button
    private lateinit var btnClearLogs: Button
    private lateinit var btnCheckUpdate: Button
    private lateinit var btnPostProcessing: Button
    private lateinit var btnVocabulary: Button
    private lateinit var txtVersion: TextView

    private val preferenceStore: PreferenceStore get() = ServiceLocator.preferenceStore
    private val speechClient get() = ServiceLocator.speechToTextClient
    private val releaseChecker get() = ServiceLocator.releaseChecker

    /** Remembered so editing the language list here doesn't reset the keyboard's current pick. */
    private var activeLanguage: String = ""

    private var capture: MicrophoneCaptureSession? = null
    private val scope = MainScope()

    /** Position the code itself put the preset spinner at; its echo callback is ignored. */
    private var presetPosSetByCode = -1

    /** True while the code sets the update switch, so its listener ignores that echo. */
    private var bindingUpdateSwitch = false
    private var bindingKeyboardOptions = false
    private lateinit var sections: SettingsSections
    private var preferencesLoaded = false
    private var preferencesLoad: Job? = null
    private var restoredRecognitionForm: Bundle? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(InterfaceLanguageManager.applyTo(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restoredRecognitionForm = savedInstanceState?.getBundle(RECOGNITION_FORM_STATE)
        setContentView(R.layout.activity_setup)
        sections = SettingsSections(this, savedInstanceState)

        bindViews()
        setupThemeSpinner()
        setupLanguageSpinner()
        setupPresetSpinner()
        setupActions()
        loadCurrentPreferences()
        showMicDisclosureIfNeeded()
        checkPendingCrashReport()
        resolveUpdateConsent()
    }

    override fun onResume() {
        super.onResume()
        refreshKeyboardStatus()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        sections.saveState(outState)
        val form = if (preferencesLoaded) captureRecognitionForm() else restoredRecognitionForm
        if (form != null) outState.putBundle(RECOGNITION_FORM_STATE, form)
        super.onSaveInstanceState(outState)
    }

    /** singleTop: the cog re-enters this instance, so pick up what the keyboard changed meanwhile. */
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        restoredRecognitionForm = null
        loadCurrentPreferences()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == MicPermission.REQUEST_CODE) {
            scope.launch { MicPermission.recordResult(this@SetupActivity, preferenceStore, grantResults) }
        }
    }

    override fun onDestroy() {
        releaseChecker.cancelDownload(owner = this)
        super.onDestroy()
        scope.cancel()
        capture?.release()
    }

    private fun bindViews() {
        spinnerTheme = findViewById(R.id.spinnerTheme)
        spinnerLanguage = findViewById(R.id.spinnerLanguage)
        spinnerSttPreset = findViewById(R.id.spinnerSttPreset)
        spinnerAudioUploadFormat = findViewById(R.id.spinnerAudioUploadFormat)
        spinnerAudioUploadFormat.isSaveEnabled = false
        openRouterSpeechOptions = findViewById(R.id.openRouterSpeechOptions)
        txtOpenRouterModel = findViewById(R.id.txtOpenRouterModel)
        editApiKey = findViewById(R.id.editApiKey)
        editEndpoint = findViewById(R.id.editEndpoint)
        txtEndpointWarning = findViewById(R.id.txtEndpointWarning)
        editModel = findViewById(R.id.editModel)
        editLanguage = findViewById(R.id.editLanguage)
        editPrompt = findViewById(R.id.editPrompt)
        switchSavedActionsLeft = findViewById(R.id.switchSavedActionsLeft)
        switchAutoRecord = findViewById(R.id.switchAutoRecord)
        switchKeepScreenOnWhileRecording = findViewById(R.id.switchKeepScreenOnWhileRecording)
        switchRecordingSounds = findViewById(R.id.switchRecordingSounds)
        switchMicrophoneHaptics = findViewById(R.id.switchMicrophoneHaptics)
        btnPreviewRecordingSounds = findViewById(R.id.btnPreviewRecordingSounds)
        switchReturnToPreviousKeyboard = findViewById(R.id.switchReturnToPreviousKeyboard)
        switchSilenceAutoStop = findViewById(R.id.switchSilenceAutoStop)
        switchAutoSendAfterSilence = findViewById(R.id.switchAutoSendAfterSilence)
        seekSilenceAutoStopPause = findViewById(R.id.seekSilenceAutoStopPause)
        txtSilenceAutoStopPause = findViewById(R.id.txtSilenceAutoStopPause)
        txtSilenceAutoStopMin = findViewById(R.id.txtSilenceAutoStopMin)
        txtSilenceAutoStopMax = findViewById(R.id.txtSilenceAutoStopMax)
        seekSilenceAutoStopPause.max = SilenceAutoStopSettings.MAX_PROGRESS
        txtSilenceAutoStopMin.text = formatSilencePause(SilenceAutoStopSettings.MIN_PAUSE_MS)
        txtSilenceAutoStopMax.text = formatSilencePause(SilenceAutoStopSettings.MAX_PAUSE_MS)
        switchAddSpace = findViewById(R.id.switchAddSpace)
        switchSingleWordStripPunct = findViewById(R.id.switchSingleWordStripPunct)
        switchUpdateCheck = findViewById(R.id.switchUpdateCheck)
        // These controls reload from their own preferences. A stale framework view snapshot must
        // not trigger their listeners after a newer narrow write has already been loaded.
        listOf<View>(spinnerTheme, spinnerLanguage, spinnerSttPreset, switchSavedActionsLeft, switchAutoRecord,
            switchKeepScreenOnWhileRecording, switchRecordingSounds, switchMicrophoneHaptics,
            switchReturnToPreviousKeyboard, switchSilenceAutoStop, switchAutoSendAfterSilence,
            seekSilenceAutoStopPause,
            switchAddSpace, switchSingleWordStripPunct, switchUpdateCheck
        ).forEach { it.isSaveEnabled = false }
        txtApiStatus = findViewById(R.id.txtApiStatus)
        txtTestResult = findViewById(R.id.txtTestResult)
        txtTestStatus = findViewById(R.id.txtTestStatus)
        txtKeyboardStatus = findViewById(R.id.txtKeyboardStatus)
        txtActiveKeyboardHint = findViewById(R.id.txtActiveKeyboardHint)
        btnEnableKeyboard = findViewById(R.id.btnEnableKeyboard)
        btnSwitchKeyboard = findViewById(R.id.btnSwitchKeyboard)
        btnTestRecord = findViewById(R.id.btnTestRecord)
        btnTestClear = findViewById(R.id.btnTestClear)
        btnApply = findViewById(R.id.btnApply)
        btnSaveLogs = findViewById(R.id.btnSaveLogs)
        btnShareLogs = findViewById(R.id.btnShareLogs)
        btnClearLogs = findViewById(R.id.btnClearLogs)
        btnCheckUpdate = findViewById(R.id.btnCheckUpdate)
        btnPostProcessing = findViewById(R.id.btnPostProcessing)
        btnVocabulary = findViewById(R.id.btnVocabulary)
        txtVersion = findViewById(R.id.txtVersion)

        val txtGetApiKey: TextView = findViewById(R.id.txtGetApiKey)
        val txtGetApiKeyMistral: TextView = findViewById(R.id.txtGetApiKeyMistral)
        val txtGithub: TextView = findViewById(R.id.txtGithub)

        try {
            val versionName = packageManager.getPackageInfo(packageName, 0).versionName
            txtVersion.text = "v$versionName"
        } catch (_: Exception) {}

        setupLink(txtGetApiKey, "https://console.groq.com/keys")
        setupLink(txtGetApiKeyMistral, "https://console.mistral.ai/api-keys")
        setupLink(findViewById(R.id.txtGetApiKeyOpenRouter), "https://openrouter.ai/settings/keys")
        setupLink(findViewById(R.id.txtOpenRouterModels), "https://openrouter.ai/collections/speech-to-text-models")
        setupLink(txtGithub, "https://github.com/rustemar/voice-keyboard")
    }

    private fun setupActions() {
        btnApply.setOnClickListener { saveAndValidate() }
        findViewById<Button>(R.id.btnOpenRouterModel).setOnClickListener { chooseOpenRouterModel() }

        btnEnableKeyboard.setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(this, R.string.settings_enable_instructions, Toast.LENGTH_LONG).show()
            }
        }
        btnSwitchKeyboard.setOnClickListener {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
        }

        btnTestRecord.setOnClickListener {
            val session = capture
            if (session != null) stopTestAndTranscribe(session) else startTestRecording()
        }

        btnTestClear.setOnClickListener {
            txtTestResult.text = ""
            txtTestStatus.visibility = View.GONE
        }

        btnSaveLogs.setOnClickListener {
            val file = DiagnosticLog.exportToFile(this)
            if (file != null) {
                Toast.makeText(this, getString(R.string.logs_saved_to, file.absolutePath), Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, R.string.logs_none, Toast.LENGTH_SHORT).show()
            }
        }

        btnShareLogs.setOnClickListener {
            if (DiagnosticLog.hasEntries(this)) {
                shareText("Voice Keyboard logs", DiagnosticLog.readEntries(this))
            } else {
                Toast.makeText(this, R.string.logs_none, Toast.LENGTH_SHORT).show()
            }
        }

        btnClearLogs.setOnClickListener {
            DiagnosticLog.purge(this)
            Toast.makeText(this, R.string.logs_cleared, Toast.LENGTH_SHORT).show()
        }

        btnCheckUpdate.setOnClickListener { checkForUpdates(showUpToDate = true) }

        // Not gated on isPressed: that is false for TalkBack, Switch Access and a hardware
        // keyboard, which silently dropped the change and left no way to revoke consent.
        switchUpdateCheck.setOnCheckedChangeListener { _, isChecked ->
            if (bindingUpdateSwitch) return@setOnCheckedChangeListener
            scope.launch { preferenceStore.setUpdateCheckEnabled(isChecked) }
        }

        switchSavedActionsLeft.setOnCheckedChangeListener { _, isChecked ->
            if (bindingKeyboardOptions || !preferencesLoaded) return@setOnCheckedChangeListener
            val store = preferenceStore
            enqueueSettingsWrite { store.setSavedActionsLeft(isChecked) }
        }
        switchAutoRecord.setOnCheckedChangeListener { _, isChecked ->
            if (bindingKeyboardOptions || !preferencesLoaded) return@setOnCheckedChangeListener
            val store = preferenceStore
            enqueueSettingsWrite { store.setAutoRecord(isChecked) }
        }
        switchKeepScreenOnWhileRecording.setOnCheckedChangeListener { _, isChecked ->
            if (bindingKeyboardOptions || !preferencesLoaded) return@setOnCheckedChangeListener
            val store = preferenceStore
            enqueueSettingsWrite { store.setKeepScreenOnWhileRecording(isChecked) }
        }
        switchRecordingSounds.setOnCheckedChangeListener { _, isChecked ->
            if (bindingKeyboardOptions || !preferencesLoaded) return@setOnCheckedChangeListener
            val store = preferenceStore
            enqueueSettingsWrite { store.setRecordingSoundsEnabled(isChecked) }
        }
        switchMicrophoneHaptics.setOnCheckedChangeListener { _, isChecked ->
            if (bindingKeyboardOptions || !preferencesLoaded) return@setOnCheckedChangeListener
            val store = preferenceStore
            enqueueSettingsWrite { store.setMicrophoneHapticsEnabled(isChecked) }
        }
        val recordingSounds = ServiceLocator.recordingSounds
        btnPreviewRecordingSounds.setOnClickListener { recordingSounds.preview() }
        switchAddSpace.setOnCheckedChangeListener { _, isChecked ->
            if (bindingKeyboardOptions || !preferencesLoaded) return@setOnCheckedChangeListener
            val store = preferenceStore
            enqueueSettingsWrite { store.setAddTrailingSpace(isChecked) }
        }
        switchSingleWordStripPunct.setOnCheckedChangeListener { _, isChecked ->
            if (bindingKeyboardOptions || !preferencesLoaded) return@setOnCheckedChangeListener
            val store = preferenceStore
            enqueueSettingsWrite { store.setSingleWordStripPunctuation(isChecked) }
        }

        // Keyboard options save independently of the provider form and its network validation.
        switchReturnToPreviousKeyboard.setOnCheckedChangeListener { _, isChecked ->
            if (bindingKeyboardOptions || !preferencesLoaded) return@setOnCheckedChangeListener
            val store = preferenceStore
            enqueueSettingsWrite { store.setReturnToPreviousKeyboard(isChecked) }
        }

        switchSilenceAutoStop.setOnCheckedChangeListener { _, isChecked ->
            if (bindingKeyboardOptions || !preferencesLoaded) return@setOnCheckedChangeListener
            val store = preferenceStore
            enqueueSettingsWrite { store.setSilenceAutoStopEnabled(isChecked) }
        }
        switchAutoSendAfterSilence.setOnCheckedChangeListener { _, isChecked ->
            if (bindingKeyboardOptions || !preferencesLoaded) return@setOnCheckedChangeListener
            val store = preferenceStore
            enqueueSettingsWrite { store.setAutoSendAfterSilenceEnabled(isChecked) }
        }
        seekSilenceAutoStopPause.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                val pauseMs = SilenceAutoStopSettings.pauseMsForProgress(progress)
                updateSilencePauseLabel(pauseMs)
                if (!fromUser || bindingKeyboardOptions || !preferencesLoaded) return
                // Covers dragging, hardware arrow keys and accessibility actions equally.
                val store = preferenceStore
                enqueueSettingsWrite { store.setSilenceAutoStopPauseMs(pauseMs) }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
        })

        btnPostProcessing.setOnClickListener {
            startActivity(Intent(this, PostProcessingActivity::class.java))
        }

        btnVocabulary.setOnClickListener {
            startActivity(Intent(this, VocabularyActivity::class.java))
        }
        findViewById<Button>(R.id.btnAdvancedSettings).setOnClickListener {
            startActivity(Intent(this, AdvancedSettingsActivity::class.java))
        }
    }

    /**
     * The panel this keyboard shows has no letter keys, so while it is the active input method
     * the fields on this very screen cannot be typed into. Say so, and offer the way out.
     */
    private fun refreshKeyboardStatus() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        val enabled = try {
            imm.enabledInputMethodList.any { it.packageName == packageName }
        } catch (_: Exception) {
            false
        }
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: ""
        val active = current.startsWith("$packageName/")

        txtKeyboardStatus.setText(if (enabled) R.string.keyboard_status_enabled else R.string.keyboard_status_disabled)
        txtKeyboardStatus.setTextColor(Color.parseColor(if (enabled) COLOR_OK else COLOR_WARN))
        findViewById<View>(R.id.txtEnableInstructions).isVisible = !enabled
        findViewById<Button>(R.id.btnEnableKeyboard).apply {
            setText(if (enabled) R.string.settings_manage_keyboards else R.string.keyboard_open_settings)
            if (enabled) {
                backgroundTintList = ContextCompat.getColorStateList(this@SetupActivity, R.color.key_bg)
                setTextColor(ContextCompat.getColor(this@SetupActivity, R.color.text_primary))
            }
        }
        txtActiveKeyboardHint.setText(R.string.settings_active_keyboard_hint)
        txtActiveKeyboardHint.isVisible = active && !AdvancedPreferences(this).quickCorrectionEnabled
    }

    private val themeValues = listOf(ThemeManager.THEME_AUTO, ThemeManager.THEME_LIGHT, ThemeManager.THEME_DARK)

    private fun setupThemeSpinner() {
        val themeLabels = listOf(
            getString(R.string.theme_auto),
            getString(R.string.theme_light),
            getString(R.string.theme_dark)
        )
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, themeLabels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerTheme.adapter = adapter

        val currentTheme = ThemeManager.current(this)
        spinnerTheme.setSelection(themeValues.indexOf(currentTheme).coerceAtLeast(0))

        spinnerTheme.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val selected = themeValues[position]
                if (selected == ThemeManager.current(this@SetupActivity)) return
                ThemeManager.persist(this@SetupActivity, selected)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun setupLanguageSpinner() {
        val locales = TranscriptionLocale.entries
        val displayNames = locales.map { "${it.displayName} (${it.code})" }

        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, displayNames)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerLanguage.adapter = adapter

        val savedCode = InterfaceLanguageManager.resolveActive(this)
        spinnerLanguage.setSelection(TranscriptionLocale.positionOf(savedCode))

        spinnerLanguage.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val locale = locales[position]
                val currentCode = InterfaceLanguageManager.resolveActive(this@SetupActivity)

                if (locale.code == currentCode) return

                InterfaceLanguageManager.persist(this@SetupActivity, locale.code)
                // Only the interface language changes. onSaveInstanceState retains pending API
                // form edits across recreation without silently applying them to the provider.
                recreate()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    /**
     * "Custom" plus the known speech-to-text providers. Picking one fills the address and model;
     * editing the address by hand moves the spinner back to whatever matches, or to "Custom".
     */
    private fun setupPresetSpinner() {
        val labels = listOf(getString(R.string.preset_custom)) + ProviderPresets.speechToText.map { it.name }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, labels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerSttPreset.adapter = adapter

        spinnerSttPreset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position == presetPosSetByCode) {
                    presetPosSetByCode = -1
                    return
                }
                presetPosSetByCode = -1
                val preset = ProviderPresets.speechToText.getOrNull(position - 1)
                if (preset == null) {
                    if (preferencesLoaded) sections.setExpanded(R.id.btnRecognitionDetails, true)
                    return
                }
                editEndpoint.setText(preset.endpoint)
                editModel.setText(preset.model)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        editEndpoint.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                txtEndpointWarning.isVisible = ApiEndpoint.isUnencrypted(s?.toString() ?: "")
                if (txtEndpointWarning.isVisible) sections.setExpanded(R.id.btnRecognitionDetails, true)
                updateOpenRouterHelp()
                val pos = ProviderPresets.indexOf(ProviderPresets.speechToText, s?.toString() ?: "") + 1
                if (spinnerSttPreset.selectedItemPosition != pos) {
                    presetPosSetByCode = pos
                    spinnerSttPreset.setSelection(pos, false)
                }
            }
        })
        editModel.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) { updateOpenRouterHelp() }
        })
    }

    private fun updateOpenRouterHelp() {
        val endpoint = ApiEndpoint.complete(editEndpoint.text.toString(), "")
        val openRouter = ApiEndpoint.isOpenRouter(endpoint)
        // Chat-audio accepts prompts and uses a different model catalog.
        openRouterSpeechOptions.isVisible = openRouter && !ApiEndpoint.usesChatCompletions(endpoint)
        txtOpenRouterModel.text = getString(R.string.stt_openrouter_model_summary, editModel.text.toString().trim())
        val host = ApiEndpoint.hostOf(endpoint)
        findViewById<View>(R.id.txtGetApiKeyOpenRouter).isVisible = openRouter
        findViewById<View>(R.id.txtGetApiKey).isVisible = host == "api.groq.com"
        findViewById<View>(R.id.txtGetApiKeyMistral).isVisible = host == "api.mistral.ai"
        findViewById<View>(R.id.txtProviderHint).isVisible = true
    }

    private fun chooseOpenRouterModel() {
        val models = ProviderPresets.openRouterSpeechModels
        val labels = models.map { "${it.name}\n${it.id}" } + getString(R.string.stt_openrouter_custom_model)
        val selected = models.indexOfFirst { it.id == editModel.text.toString().trim() }
            .let { if (it < 0) models.size else it }
        AlertDialog.Builder(this)
            .setTitle(R.string.stt_openrouter_choose_model)
            .setSingleChoiceItems(labels.toTypedArray(), selected) { dialog, position ->
                dialog.dismiss()
                val model = models.getOrNull(position)
                if (model != null) {
                    editModel.setText(model.id)
                } else {
                    sections.setExpanded(R.id.btnRecognitionDetails, true)
                    editModel.requestFocus()
                    editModel.post {
                        editModel.requestRectangleOnScreen(Rect(0, 0, editModel.width, editModel.height))
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun loadCurrentPreferences() {
        preferencesLoad?.cancel()
        preferencesLoaded = false
        spinnerAudioUploadFormat.isEnabled = false
        setKeyboardOptionsEnabled(false)
        preferencesLoad = scope.launch {
            pendingSettingsWrite?.join()
            val p = preferenceStore.load()
            val savedActionsLeft = preferenceStore.savedActionsLeft.first()
            editApiKey.setText(p.apiKey)
            editEndpoint.setText(p.endpoint)
            editModel.setText(p.model)
            editLanguage.setText(p.languages)
            activeLanguage = p.effectiveLanguage
            editPrompt.setText(p.prompt)
            spinnerAudioUploadFormat.setSelection(p.audioUploadFormat.ordinal)
            restoreRecognitionForm()
            bindingKeyboardOptions = true
            switchSavedActionsLeft.isChecked = savedActionsLeft
            switchAutoRecord.isChecked = p.autoRecord
            switchKeepScreenOnWhileRecording.isChecked = p.keepScreenOnWhileRecording
            switchRecordingSounds.isChecked = p.recordingSoundsEnabled
            switchMicrophoneHaptics.isChecked = p.microphoneHapticsEnabled
            switchReturnToPreviousKeyboard.isChecked = p.returnToPreviousKeyboard
            switchSilenceAutoStop.isChecked = p.silenceAutoStopEnabled
            switchAutoSendAfterSilence.isChecked = p.autoSendAfterSilenceEnabled
            seekSilenceAutoStopPause.progress = SilenceAutoStopSettings.progressForPauseMs(p.silenceAutoStopPauseMs)
            updateSilencePauseLabel(p.silenceAutoStopPauseMs)
            switchAddSpace.isChecked = p.addTrailingSpace
            switchSingleWordStripPunct.isChecked = p.singleWordStripPunctuation
            bindingKeyboardOptions = false
            setUpdateSwitch(preferenceStore.isUpdateCheckEnabled())
            preferencesLoaded = true
            spinnerAudioUploadFormat.isEnabled = true
            setKeyboardOptionsEnabled(true)
            if (ProviderPresets.indexOf(ProviderPresets.speechToText, editEndpoint.text.toString()) < 0) {
                sections.setExpanded(R.id.btnRecognitionDetails, true)
            }
        }
    }

    private fun recognitionFormFields() = listOf(
        "apiKey" to editApiKey, "endpoint" to editEndpoint, "model" to editModel,
        "languages" to editLanguage, "prompt" to editPrompt
    )

    /** Retain exactly what is being edited; normalization belongs to explicit Save. */
    private fun captureRecognitionForm() = Bundle().apply {
        recognitionFormFields().forEach { (key, field) -> putString(key, field.text.toString()) }
        putString("activeLanguage", activeLanguage)
        putString(AUDIO_UPLOAD_FORMAT_STATE, selectedAudioUploadFormat().storageValue)
    }

    private fun restoreRecognitionForm() {
        val form = restoredRecognitionForm ?: return
        restoredRecognitionForm = null
        recognitionFormFields().forEach { (key, field) ->
            form.getString(key)?.let { field.setText(it) }
        }
        activeLanguage = form.getString("activeLanguage", activeLanguage)
        form.getString(AUDIO_UPLOAD_FORMAT_STATE)?.let {
            spinnerAudioUploadFormat.setSelection(AudioUploadFormat.fromStorage(it).ordinal)
        }
    }

    private fun saveAndValidate() {
        if (!preferencesLoaded) return
        val prefs = buildPreferences()
        if (prefs.endpoint != editEndpoint.text.toString().trim()) editEndpoint.setText(prefs.endpoint)

        btnApply.isEnabled = false
        showApiStatus(getString(R.string.pp_validating), Color.GRAY)

        val store = preferenceStore
        val save = enqueueSettingsWrite { store.save(prefs) }
        scope.launch {
            if (save.await().isFailure) {
                showApiStatus(getString(R.string.settings_save_failed), Color.parseColor(COLOR_ERROR))
                btnApply.isEnabled = true
                return@launch
            }

            val result = speechClient.validateCredentials(
                apiKey = prefs.apiKey,
                endpoint = prefs.endpoint,
                model = prefs.model,
                cacheDir = cacheDir
            )

            val saved = getString(R.string.settings_saved)
            result.onSuccess { msg ->
                showApiStatus("$saved $msg", Color.parseColor(COLOR_OK))
            }.onFailure { error ->
                showApiStatus("$saved ${getString(R.string.status_error, error.message)}", Color.parseColor(COLOR_ERROR))
            }

            btnApply.isEnabled = true
        }
    }

    private fun startTestRecording() {
        if (!preferencesLoaded) return
        if (!MicPermission.isGranted(this)) {
            showTestStatus(getString(R.string.error_mic_permission), Color.parseColor(COLOR_ERROR))
            scope.launch { MicPermission.requestOrOpenSettings(this@SetupActivity, preferenceStore) }
            return
        }

        if (editApiKey.text.toString().trim().isBlank()) {
            showTestStatus(
                getString(R.string.test_status_set_key, getString(R.string.settings_apply)),
                Color.parseColor(COLOR_ERROR)
            )
            return
        }

        val session = MicrophoneCaptureSession(this)
        val started = session.beginForUpload(
            format = selectedAudioUploadFormat(),
            onAmplitude = {},
            onUnexpectedStop = {
                if (capture === session) stopTestAndTranscribe(session)
            }
        )
        if (!started) {
            session.release()
            showTestStatus(getString(R.string.error_mic_unavailable), Color.parseColor(COLOR_ERROR))
            return
        }
        capture = session

        btnTestRecord.text = getString(R.string.test_stop)
        btnTestRecord.backgroundTintList = ContextCompat.getColorStateList(this, R.color.mic_transcribing)
        showTestStatus(getString(R.string.test_status_recording), Color.parseColor(COLOR_WARN))
    }

    private fun stopTestAndTranscribe(session: MicrophoneCaptureSession) {
        capture = null
        val finalization = session.finalizeAsync()
        session.release()
        btnTestRecord.text = getString(R.string.test_record)
        btnTestRecord.backgroundTintList = ContextCompat.getColorStateList(this, R.color.mic_recording)

        btnTestRecord.isEnabled = false
        showTestStatus(getString(R.string.status_transcribing), Color.GRAY)

        val prefs = buildPreferences()

        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val file = finalization.result.await()
                if (file == null || !file.exists()) {
                    showTestStatus(getString(R.string.test_status_failed), Color.parseColor(COLOR_ERROR))
                    return@launch
                }

                val vocabulary = preferenceStore.loadVocabulary()
                val config = TranscriptionConfig(
                    apiKey = prefs.apiKey,
                    endpoint = prefs.endpoint,
                    model = prefs.model,
                    language = prefs.effectiveLanguage,
                    prompt = WhisperPromptBuilder.build(
                        TranscriptionLocale.promptFor(prefs.effectiveLanguage, prefs.prompt), vocabulary
                    )
                )

                speechClient.transcribe(file, config).onSuccess { text ->
                    txtTestResult.text = text
                    if (text.isNotBlank()) {
                        showTestStatus(getString(R.string.test_status_success), Color.parseColor(COLOR_OK))
                    } else {
                        showTestStatus(getString(R.string.test_status_no_speech), Color.parseColor(COLOR_WARN))
                    }
                }.onFailure { error ->
                    showTestStatus(getString(R.string.status_error, error.message), Color.parseColor(COLOR_ERROR))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                showTestStatus(getString(R.string.status_error, error.message), Color.parseColor(COLOR_ERROR))
            } finally {
                finalization.cancel()
                btnTestRecord.isEnabled = true
            }
        }
    }

    private fun selectedAudioUploadFormat(): AudioUploadFormat =
        AudioUploadFormat.entries.getOrNull(spinnerAudioUploadFormat.selectedItemPosition)
            ?: AudioUploadFormat.AUTO

    private fun buildPreferences() = UserPreferences(
        apiKey = editApiKey.text.toString().trim(),
        // A pasted base URL ("api.mistral.ai/v1") or a scheme-less one is completed here, and an
        // empty field falls back to the default instead of saving an address that cannot work.
        endpoint = ApiEndpoint.complete(editEndpoint.text.toString(), SpeechToTextClient.REQUEST_PATH)
            .ifBlank { getString(R.string.default_endpoint) },
        model = editModel.text.toString().trim(),
        languages = TranscriptionLocale.formatCodes(
            TranscriptionLocale.parseCodes(editLanguage.text.toString())
        ),
        activeLanguage = activeLanguage,
        autoRecord = switchAutoRecord.isChecked,
        keepScreenOnWhileRecording = switchKeepScreenOnWhileRecording.isChecked,
        addTrailingSpace = switchAddSpace.isChecked,
        prompt = editPrompt.text.toString().trim(),
        singleWordStripPunctuation = switchSingleWordStripPunct.isChecked,
        returnToPreviousKeyboard = switchReturnToPreviousKeyboard.isChecked,
        silenceAutoStopEnabled = switchSilenceAutoStop.isChecked,
        silenceAutoStopPauseMs = SilenceAutoStopSettings.pauseMsForProgress(seekSilenceAutoStopPause.progress),
        autoSendAfterSilenceEnabled = switchAutoSendAfterSilence.isChecked,
        recordingSoundsEnabled = switchRecordingSounds.isChecked,
        microphoneHapticsEnabled = switchMicrophoneHaptics.isChecked,
        audioUploadFormat = selectedAudioUploadFormat()
    )

    private fun formatSilencePause(pauseMs: Int): String {
        val number = NumberFormat.getNumberInstance(resources.configuration.locales[0]).apply {
            minimumFractionDigits = 1
            maximumFractionDigits = 1
        }.format(pauseMs / 1000.0)
        return getString(R.string.silence_auto_stop_seconds, number)
    }

    private fun updateSilencePauseLabel(pauseMs: Int) {
        val value = formatSilencePause(pauseMs)
        txtSilenceAutoStopPause.text = value
        ViewCompat.setStateDescription(seekSilenceAutoStopPause, value)
    }

    private fun showApiStatus(message: String, color: Int) {
        txtApiStatus.text = message
        txtApiStatus.setTextColor(color)
        txtApiStatus.visibility = View.VISIBLE
    }

    private fun showTestStatus(message: String, color: Int) {
        txtTestStatus.text = message
        txtTestStatus.setTextColor(color)
        txtTestStatus.visibility = View.VISIBLE
    }

    private fun shareText(subject: String, text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        try {
            startActivity(Intent.createChooser(intent, subject))
        } catch (_: Exception) {}
    }

    private fun checkPendingCrashReport() {
        if (!FaultCapture.hasPendingReport(this)) return

        val report = FaultCapture.retrieveReport(this) ?: return

        AlertDialog.Builder(this)
            .setTitle(R.string.crash_title)
            .setMessage(R.string.crash_message)
            .setPositiveButton(R.string.crash_share) { _, _ ->
                shareText("Voice Keyboard crash report", report)
                FaultCapture.dismissReport(this)
            }
            .setNeutralButton(R.string.crash_save) { _, _ ->
                val file = FaultCapture.exportReport(this, report)
                if (file != null) {
                    Toast.makeText(this, getString(R.string.logs_saved_to, file.absolutePath), Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this, R.string.crash_save_failed, Toast.LENGTH_SHORT).show()
                }
                FaultCapture.dismissReport(this)
            }
            .setNegativeButton(R.string.crash_dismiss) { _, _ ->
                FaultCapture.dismissReport(this)
            }
            .setCancelable(false)
            .show()
    }

    /**
     * The app may not poll GitHub on its own until the user says so. On the first launch this
     * asks once, with the two buttons carrying equal weight and the text spelling out that
     * updates taken this way skip whatever review the install source performs. Declining is
     * remembered; the "Check for updates" button stays available either way, and every offer
     * repeats the disclosure before anything is downloaded.
     */
    private fun resolveUpdateConsent() {
        scope.launch {
            when {
                preferenceStore.isUpdateCheckEnabled() -> checkForUpdates()
                // The microphone disclosure owns the first launch. Stacking this dialog on top of
                // it buries the one the user actually has to read; ask on a later launch instead.
                !preferenceStore.isMicDisclosureAccepted() -> Unit
                !preferenceStore.isUpdateConsentShown() -> showUpdateConsentDialog()
            }
        }
    }

    /** Write the switch without the listener mistaking it for a user action. */
    private fun setUpdateSwitch(value: Boolean) {
        bindingUpdateSwitch = true
        switchUpdateCheck.isChecked = value
        bindingUpdateSwitch = false
    }

    private fun setKeyboardOptionsEnabled(enabled: Boolean) {
        switchSavedActionsLeft.isEnabled = enabled
        switchAutoRecord.isEnabled = enabled
        switchKeepScreenOnWhileRecording.isEnabled = enabled
        switchRecordingSounds.isEnabled = enabled
        switchMicrophoneHaptics.isEnabled = enabled
        switchAddSpace.isEnabled = enabled
        switchSingleWordStripPunct.isEnabled = enabled
        switchReturnToPreviousKeyboard.isEnabled = enabled
        switchSilenceAutoStop.isEnabled = enabled
        switchAutoSendAfterSilence.isEnabled = enabled
        seekSilenceAutoStopPause.isEnabled = enabled
    }

    private fun showUpdateConsentDialog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.update_consent_title)
            .setMessage(R.string.update_consent_body)
            // Same neutral button as the microphone disclosure: the decision is only informed if
            // the policy is reachable from the dialog that asks for it.
            .setNeutralButton(R.string.mic_disclosure_privacy) { _, _ ->
                LinkOpener.open(this, PRIVACY_URL)
                showUpdateConsentDialog()
            }
            .setPositiveButton(R.string.update_consent_enable) { _, _ ->
                scope.launch {
                    preferenceStore.setUpdateCheckEnabled(true)
                    setUpdateSwitch(true)
                    checkForUpdates()
                }
            }
            .setNegativeButton(R.string.update_consent_decline) { _, _ ->
                scope.launch { preferenceStore.setUpdateConsentShown() }
            }
            .setOnCancelListener {
                // Dismissing is a "no": nothing is enabled, and we do not nag again.
                scope.launch { preferenceStore.setUpdateConsentShown() }
            }
            .show()
    }

    private fun checkForUpdates(showUpToDate: Boolean = false) {
        scope.launch {
            releaseChecker.checkForUpdate(this@SetupActivity, showUpToDate)
        }
    }

    /**
     * First launch only: explain what the microphone is for, then ask once. Later launches never
     * re-prompt on their own; the test button and the keyboard's mic ask when the user acts.
     */
    private fun showMicDisclosureIfNeeded() {
        scope.launch {
            if (!preferenceStore.isMicDisclosureAccepted()) showMicDisclosure()
        }
    }

    private fun showMicDisclosure() {
        AlertDialog.Builder(this)
            .setTitle(R.string.mic_disclosure_title)
            .setMessage(R.string.mic_disclosure_body)
            .setCancelable(false)
            .setPositiveButton(R.string.mic_disclosure_continue) { _, _ ->
                scope.launch {
                    preferenceStore.setMicDisclosureAccepted()
                    MicPermission.requestOrOpenSettings(this@SetupActivity, preferenceStore)
                }
            }
            .setNeutralButton(R.string.mic_disclosure_privacy) { _, _ ->
                LinkOpener.open(this, PRIVACY_URL)
                showMicDisclosure()
            }
            .show()
    }

    private fun setupLink(view: TextView, url: String) {
        view.setOnClickListener { LinkOpener.open(this, url) }
        view.setOnLongClickListener {
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("URL", url))
            Toast.makeText(this, getString(R.string.link_copied), Toast.LENGTH_SHORT).show()
            true
        }
    }
}
