package com.tyraen.voicekeyboard.feature.setup

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.view.ViewCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.tyraen.voicekeyboard.BuildConfig
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.app.ServiceLocator
import com.tyraen.voicekeyboard.core.config.PreferenceStore
import com.tyraen.voicekeyboard.core.config.AdvancedPreferences
import com.tyraen.voicekeyboard.core.config.AudioUploadFormat
import com.tyraen.voicekeyboard.core.config.EndpointProfiles
import com.tyraen.voicekeyboard.core.config.ProviderPresets
import com.tyraen.voicekeyboard.core.config.SavedActionsPosition
import com.tyraen.voicekeyboard.core.config.SpeechAuthMode
import com.tyraen.voicekeyboard.core.config.SilenceAutoStopSettings
import com.tyraen.voicekeyboard.core.config.ThemeManager
import com.tyraen.voicekeyboard.core.config.UserPreferences
import com.tyraen.voicekeyboard.core.locale.InterfaceLanguageManager
import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import com.tyraen.voicekeyboard.core.network.ApiEndpoint
import com.tyraen.voicekeyboard.core.network.PrivateCa
import com.tyraen.voicekeyboard.core.logging.DiagnosticLog
import com.tyraen.voicekeyboard.core.logging.FaultCapture
import com.tyraen.voicekeyboard.core.ui.ApiKeyField
import com.tyraen.voicekeyboard.core.ui.IconActionButton
import com.tyraen.voicekeyboard.core.ui.LinkOpener
import com.tyraen.voicekeyboard.feature.audio.MicrophoneCaptureSession
import com.tyraen.voicekeyboard.feature.postprocessing.PostProcessingActivity
import com.tyraen.voicekeyboard.feature.transcription.SpeechToTextClient
import com.tyraen.voicekeyboard.feature.transcription.TranscriptionConfig
import com.tyraen.voicekeyboard.feature.transcription.WhisperPromptBuilder
import com.tyraen.voicekeyboard.feature.update.UpdateChannel
import com.tyraen.voicekeyboard.feature.vocabulary.VocabularyActivity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.*
import java.text.NumberFormat

/** Retain the whole draft together across rotation without putting keys into saved instance state. */
internal class RecognitionFormModel : ViewModel() {
    var draft: Bundle? = null
}

class SetupActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_SETUP_LOCAL = "setup_local_mode"

        /** A shortcut may open a setup page, but cannot select a destination or start recording. */
        internal fun modeSetup(context: Context, local: Boolean) =
            Intent(context, SetupActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(EXTRA_SETUP_LOCAL, local)

        private const val PROFILE_DIALOG_STATE = "profile_dialog"
        private const val AUDIO_UPLOAD_FORMAT_STATE = "audioUploadFormat"
        private const val COLOR_OK = "#4CAF50"
        private const val COLOR_ERROR = "#EF4444"
        private const val COLOR_WARN = "#FBBF24"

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
    private lateinit var switchNoApiKey: CompoundButton
    private lateinit var editApiKey: EditText
    private lateinit var apiKeyField: ApiKeyField
    private lateinit var editEndpoint: EditText
    private lateinit var txtEndpointWarning: TextView
    private lateinit var editModel: EditText
    private lateinit var editLanguage: EditText
    private lateinit var editPrompt: EditText
    private lateinit var spinnerSavedActions: Spinner
    private var savedActionsPosition = SavedActionsPosition.AUTO
    private lateinit var switchAutoRecord: CompoundButton
    private lateinit var switchKeepScreenOnWhileRecording: CompoundButton
    private lateinit var switchRecordingSounds: CompoundButton
    private lateinit var switchMicrophoneHaptics: CompoundButton
    private lateinit var btnPreviewRecordingSounds: Button
    private lateinit var switchReturnToPreviousKeyboard: CompoundButton
    private lateinit var switchSilenceAutoStop: CompoundButton
    private lateinit var switchAutoSendAfterSilence: CompoundButton
    private lateinit var seekSilenceAutoStopPause: SeekBar
    private lateinit var txtSilenceAutoStopPause: TextView
    private lateinit var txtSilenceAutoStopMin: TextView
    private lateinit var txtSilenceAutoStopMax: TextView
    private lateinit var switchAddSpace: CompoundButton
    private lateinit var switchSingleWordStripPunct: CompoundButton
    private lateinit var switchUpdateCheck: CompoundButton
    private lateinit var txtApiStatus: TextView
    private lateinit var txtTestResult: TextView
    private lateinit var txtTestStatus: TextView
    private lateinit var txtKeyboardStatus: TextView
    private lateinit var txtActiveKeyboardHint: TextView
    private lateinit var btnEnableKeyboard: Button
    private lateinit var btnSwitchKeyboard: Button
    private lateinit var btnTestRecord: Button
    private lateinit var btnTestClear: IconActionButton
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
    private val serverTestAllowed get() = GuideMode.serverTestAllowed(
        ServiceLocator.expectsLocalEngine, ServiceLocator.onDeviceSpeech?.localEnabled
    )
    private val updateChannel = UpdateChannel.forBuild(BuildConfig.BUILD_TYPE)
    private val releaseChecker get() = ServiceLocator.releaseChecker

    /** Remembered so editing the language list here doesn't reset the keyboard's current pick. */
    private var activeLanguage: String = ""

    private var capture: MicrophoneCaptureSession? = null
    private var testTimeout: Job? = null
    private var testDeadlineMs = 0L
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
    private val recognitionForm by lazy { ViewModelProvider(this)[RecognitionFormModel::class.java] }
    private var restoredProfileDialog: Bundle? = null
    private lateinit var profiles: EndpointProfileControls
    private lateinit var privateCa: PrivateCaControls
    private var lastLoadedPreferences: UserPreferences? = null
    private var updatingProfile = false
    private var validationJob: Job? = null
    private var testPreferences: UserPreferences? = null
    private var reloadAfterTest = false
    private var guide: SetupGuide? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(InterfaceLanguageManager.applyTo(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restoredRecognitionForm = recognitionForm.draft
        recognitionForm.draft = null
        restoredProfileDialog = savedInstanceState?.getBundle(PROFILE_DIALOG_STATE)
        val guided = BuildConfig.BUILD_TYPE == "setupPreview" || BuildConfig.COMBINED_KEYBOARD
        val header = if (guided) setSettingsContent(R.layout.activity_guided_setup) else {
            setContentView(R.layout.activity_setup)
            null
        }
        sections = SettingsSections(this, savedInstanceState)

        bindViews()
        profiles = EndpointProfileControls(this, ::hasConnectionDraft, ::changeProfile)
        privateCa = PrivateCaControls(this, scope) {
            clearValidation()
            refreshConnectionControls()
        }
        setupThemeSpinner()
        setupLanguageSpinner()
        setupSavedActionsSpinner()
        setupPresetSpinner()
        setupActions()
        if (header != null) {
            guide = SetupGuide(this, header, savedInstanceState, sections, ServiceLocator.onDeviceSpeech,
                requestMic = ::requestGuideMic,
                canContinue = ::guideCanContinue,
                readProfiles = { preferenceStore.loadEndpointProfiles() },
                leaveTest = { capture?.let(::cancelTestRecording) },
                chooseServer = ::prepareServer,
                hasDraft = ::hasGuideDraft,
                untouchedServer = ::emptyServerDraft,
                discardDraft = ::restoreSavedFields,
                editingAllowed = ::connectionEditable)
            setupGuidedFields()
            DictationLanguageChips(editLanguage, findViewById(R.id.dictationLanguageHint))
            val instructions = findViewById<TextView>(R.id.txtEnableInstructions)
            instructions.text = instructions.text.toString().replace("Voice Keyboard", getString(R.string.app_name))
            sections.onDiagnosticsClosed = { capture?.let(::cancelTestRecording) }
            listOf(editEndpoint, editApiKey, editModel, editLanguage, editPrompt).forEach { field ->
                field.doAfterTextChanged { refreshEditedConnection() }
            }
            spinnerAudioUploadFormat.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    refreshEditedConnection()
                }
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
        if (savedInstanceState == null) readSetupShortcut(intent)
        loadCurrentPreferences()
        if (guide == null) showMicDisclosureIfNeeded()
        checkPendingCrashReport()
        if (guide == null || (BuildConfig.COMBINED_KEYBOARD && updateChannel.allowsCheck(manual = false))) {
            resolveUpdateConsent()
        }
    }

    private var stopObservingMode: (() -> Unit)? = null

    override fun onStart() {
        super.onStart()
        if (guide != null) {
            stopObservingMode = ServiceLocator.onDeviceSpeech?.observeMode {
                // In split screen the keyboard can switch modes without pausing this activity.
                // Stop a server test before hiding its only Stop and Cancel controls.
                if (!serverTestAllowed) capture?.let(::cancelTestRecording)
                guide?.refreshMode()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshKeyboardStatus()
        if (!serverTestAllowed) capture?.let(::cancelTestRecording)
        guide?.refreshMode()
        refreshGuideMic()
    }

    private fun refreshGuideMic() {
        val ui = guide ?: return
        scope.launch { ui.refreshMic(preferenceStore.isMicDisclosureAccepted()) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        sections.saveState(outState)
        guide?.saveState(outState)
        recognitionForm.draft = if (preferencesLoaded) captureRecognitionForm() else restoredRecognitionForm
        (profiles.saveDialogState() ?: restoredProfileDialog)?.let { outState.putBundle(PROFILE_DIALOG_STATE, it) }
        super.onSaveInstanceState(outState)
    }

    private var setupShortcut: Boolean? = null

    private fun readSetupShortcut(source: Intent?) {
        setupShortcut = source?.takeIf { it.hasExtra(EXTRA_SETUP_LOCAL) }
            ?.getBooleanExtra(EXTRA_SETUP_LOCAL, false)
        source?.removeExtra(EXTRA_SETUP_LOCAL)
    }

    /** singleTop: the cog re-enters this instance, so pick up what the keyboard changed meanwhile. */
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        readSetupShortcut(intent)
        if (preferencesLoaded) restoredRecognitionForm = captureRecognitionForm(onlyEdits = true)
        if (testPreferences != null) reloadAfterTest = true else loadCurrentPreferences()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == MicPermission.REQUEST_CODE) {
            refreshGuideMic()
            scope.launch { MicPermission.recordResult(this@SetupActivity, preferenceStore, grantResults) }
        }
    }

    override fun onStop() {
        stopObservingMode?.invoke()
        stopObservingMode = null
        capture?.let(::cancelTestRecording)
        super.onStop()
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
        spinnerAudioUploadFormat.setChoices(resources.getStringArray(R.array.audio_upload_formats).toList())
        openRouterSpeechOptions = findViewById(R.id.openRouterSpeechOptions)
        txtOpenRouterModel = findViewById(R.id.txtOpenRouterModel)
        switchNoApiKey = findViewById(R.id.switchNoApiKey)
        switchNoApiKey.isSaveEnabled = false
        editApiKey = findViewById(R.id.editApiKey)
        editEndpoint = findViewById(R.id.editEndpoint)
        apiKeyField = ApiKeyField(editApiKey) { speechEndpoint() }
        txtEndpointWarning = findViewById(R.id.txtEndpointWarning)
        editModel = findViewById(R.id.editModel)
        editLanguage = findViewById(R.id.editLanguage)
        editPrompt = findViewById(R.id.editPrompt)
        spinnerSavedActions = findViewById(R.id.spinnerSavedActions)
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
        listOf<View>(spinnerTheme, spinnerLanguage, spinnerSttPreset, spinnerSavedActions, switchAutoRecord,
            switchKeepScreenOnWhileRecording, switchRecordingSounds, switchMicrophoneHaptics,
            switchReturnToPreviousKeyboard, switchSilenceAutoStop, switchAutoSendAfterSilence,
            seekSilenceAutoStopPause,
            switchAddSpace, switchSingleWordStripPunct, switchUpdateCheck
        ).forEach { it.isSaveEnabled = false }
        listOf(editApiKey, editEndpoint, editModel, editLanguage, editPrompt).forEach { it.isSaveEnabled = false }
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
            txtVersion.text = if (BuildConfig.COMBINED_KEYBOARD) {
                getString(R.string.app_name) + " · v$versionName · GPLv3"
            } else "v$versionName"
        } catch (_: Exception) {}

        setupLink(txtGetApiKey, "https://console.groq.com/keys")
        setupLink(txtGetApiKeyMistral, "https://console.mistral.ai/api-keys")
        setupLink(findViewById(R.id.txtGetApiKeyGemini), "https://aistudio.google.com/apikey")
        setupLink(findViewById(R.id.txtGetApiKeyOpenRouter), "https://openrouter.ai/settings/keys")
        setupLink(findViewById(R.id.txtOpenRouterModels), "https://openrouter.ai/collections/speech-to-text-models")
        setupLink(txtGithub, "https://github.com/rustemar/voice-keyboard")
    }

    private val transferSettings = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != RESULT_OK) return@registerForActivityResult
        val replacedConnections = result.data?.getBooleanExtra(SettingsTransferActivity.CONNECTIONS, false) == true
        if (replacedConnections) {
            // Never restore a draft (especially a key) onto a newly imported connection.
            preferencesLoaded = false
            restoredRecognitionForm = null
            recognitionForm.draft = null
            restoredProfileDialog = null
            clearValidation()
        }
        if (result.data?.getBooleanExtra(SettingsTransferActivity.KEYBOARD, false) == true) {
            // The new base context picks up the interface language as well as the theme.
            ThemeManager.apply(this)
            recreate()
        } else if (replacedConnections) {
            loadCurrentPreferences()
        }
    }

    private fun setupActions() {
        switchNoApiKey.setOnCheckedChangeListener { _, _ ->
            if (guide != null) editApiKey.error = null
            refreshAuthControls()
            refreshEditedConnection()
        }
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
            val session = capture
            if (session != null) {
                cancelTestRecording(session)
            } else {
                txtTestResult.text = ""
                txtTestStatus.visibility = View.GONE
            }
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
            if (DiagnosticLog.hasEntries()) {
                shareText("Voice Keyboard logs", DiagnosticLog.readEntries())
            } else {
                Toast.makeText(this, R.string.logs_none, Toast.LENGTH_SHORT).show()
            }
        }

        btnClearLogs.setOnClickListener {
            DiagnosticLog.purge()
            Toast.makeText(this, R.string.logs_cleared, Toast.LENGTH_SHORT).show()
        }

        btnCheckUpdate.setOnClickListener { checkForUpdates(manual = true) }

        // Not gated on isPressed: that is false for TalkBack, Switch Access and a hardware
        // keyboard, which silently dropped the change and left no way to revoke consent.
        switchUpdateCheck.setOnCheckedChangeListener { _, isChecked ->
            if (bindingUpdateSwitch) return@setOnCheckedChangeListener
            scope.launch { preferenceStore.setUpdateCheckEnabled(isChecked) }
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
            findViewById<View>(R.id.pauseOptions).isVisible = isChecked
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
        findViewById<Button>(R.id.btnTransferSettings).setOnClickListener {
            scope.launch {
                pendingSettingsWrite?.join()
                transferSettings.launch(Intent(this@SetupActivity, SettingsTransferActivity::class.java))
            }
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

    private fun setupSavedActionsSpinner() {
        spinnerSavedActions.setChoices(SavedActionsPosition.entries.map {
            getString(when (it) {
                SavedActionsPosition.AUTO -> R.string.settings_saved_actions_auto
                SavedActionsPosition.LEFT -> R.string.settings_saved_actions_left
                SavedActionsPosition.RIGHT -> R.string.settings_saved_actions_right
            })
        })
        spinnerSavedActions.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (bindingKeyboardOptions || !preferencesLoaded) return
                if (position != spinnerSavedActions.selectedItemPosition) return
                val choice = SavedActionsPosition.entries[position]
                if (choice == savedActionsPosition) return
                savedActionsPosition = choice
                val store = preferenceStore
                enqueueSettingsWrite { store.setSavedActionsPosition(choice) }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private val themeValues = listOf(ThemeManager.THEME_AUTO, ThemeManager.THEME_LIGHT, ThemeManager.THEME_DARK)

    private fun setupThemeSpinner() {
        val themeLabels = listOf(
            getString(R.string.theme_auto),
            getString(R.string.theme_light),
            getString(R.string.theme_dark)
        )
        spinnerTheme.setChoices(themeLabels)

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

    internal fun serverLanguage() = activeLanguage

    /** A quick language change does not replace the rest of the user's language list or profile. */
    internal fun chooseServerLanguage() {
        if (!serverTestAllowed || !guideCanContinue()) return
        val saved = lastLoadedPreferences ?: return
        val codes = DictationLanguages.choices(saved.languageCodes, InterfaceLanguageManager.resolveActive(this))
        AlertDialog.Builder(this).setTitle(R.string.cd_dictation_language)
            .setSingleChoiceItems(codes.map(DictationLanguages::name).toTypedArray(), codes.indexOf(activeLanguage)) { dialog, index ->
                dialog.dismiss()
                if (!serverTestAllowed || !guideCanContinue() || lastLoadedPreferences !== saved) return@setSingleChoiceItems
                val code = codes[index]
                val languages = DictationLanguages.edit(saved.languages, code, add = true)
                val store = preferenceStore
                val write = enqueueSettingsWrite { store.selectDictationLanguage(saved.languages, languages, code) }
                    .also(store::trackEndpointWrite)
                scope.launch {
                    if (write.await().isFailure) {
                        Toast.makeText(this@SetupActivity, R.string.settings_save_failed, Toast.LENGTH_LONG).show()
                    }
                }
                loadCurrentPreferences()
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun setupLanguageSpinner() {
        val locales = TranscriptionLocale.entries
        val displayNames = locales.map { "${it.displayName} (${it.code})" }

        spinnerLanguage.setChoices(displayNames)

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
        spinnerSttPreset.setChoices(labels)

        spinnerSttPreset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (!preferencesLoaded || !spinnerSttPreset.isEnabled || position != spinnerSttPreset.selectedItemPosition) return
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
                apiKeyField.clearIfChanged()
                if (guide != null) editApiKey.error = null
                guide?.showEndpoint(s?.toString().orEmpty())
                privateCa.endpointChanged(speechEndpoint())
                txtEndpointWarning.isVisible = ApiEndpoint.isUnencrypted(s?.toString() ?: "")
                if (txtEndpointWarning.isVisible && guide?.isServer != true) {
                    sections.setExpanded(R.id.btnRecognitionDetails, true)
                }
                refreshAuthControls()
                updateSpeechProviderHelp()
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
            override fun afterTextChanged(s: Editable?) { updateSpeechProviderHelp() }
        })
    }

    private fun updateSpeechProviderHelp() {
        val endpoint = ApiEndpoint.complete(editEndpoint.text.toString(), "")
        val openRouter = ApiEndpoint.isOpenRouter(endpoint)
        // Chat-audio accepts prompts and uses a different model catalog.
        openRouterSpeechOptions.isVisible = openRouter && !ApiEndpoint.usesChatCompletions(endpoint)
        txtOpenRouterModel.text = getString(R.string.stt_openrouter_model_summary, editModel.text.toString().trim())
        val host = ApiEndpoint.hostOf(endpoint)
        findViewById<View>(R.id.txtGetApiKeyOpenRouter).isVisible = openRouter
        findViewById<View>(R.id.txtGetApiKey).isVisible = host == "api.groq.com"
        findViewById<View>(R.id.txtGetApiKeyMistral).isVisible = host == "api.mistral.ai"
        findViewById<View>(R.id.txtGetApiKeyGemini).isVisible = ApiEndpoint.isGemini(endpoint)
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

    private fun selectedAuthMode() = if (switchNoApiKey.isChecked) SpeechAuthMode.NONE else SpeechAuthMode.API_KEY

    private fun setupGuidedFields() {
        findViewById<TextView>(R.id.txtEndpointLabel).setText(R.string.server_address_required)
        findViewById<TextView>(R.id.txtModelLabel).setText(R.string.server_model_required)
        findViewById<TextView>(R.id.dictationLanguageLabel).apply {
            setText(R.string.dictation_optional)
            labelFor = R.id.dictationLanguageAdd
        }
        btnApply.isAllCaps = false
        // Decide whether to use a key before showing the password field and its label.
        val form = findViewById<LinearLayout>(R.id.setupConnection)
        form.removeView(switchNoApiKey)
        form.addView(switchNoApiKey, form.indexOfChild(findViewById<View>(R.id.txtApiKeyLabel)))
    }

    private fun refreshAuthControls() {
        val address = editEndpoint.text.toString()
        val supported = ApiEndpoint.supportsKeylessSpeech(address)
        // Show the option while the address is incomplete. Only eligible hosts can enable it.
        val offerKeyless = supported || (guide != null && ApiEndpoint.hostOf(ApiEndpoint.complete(address, "")).isEmpty())
        switchNoApiKey.isVisible = offerKeyless
        if (!supported) switchNoApiKey.isChecked = false
        switchNoApiKey.isEnabled = supported && connectionEditable()
        val usesKey = !switchNoApiKey.isChecked
        editApiKey.isEnabled = connectionEditable() && usesKey
        editApiKey.isVisible = usesKey
        findViewById<TextView>(R.id.txtApiKeyLabel).apply {
            isVisible = usesKey
            if (guide != null) setText(if (offerKeyless) R.string.server_key_conditional else R.string.server_key_required)
        }
        findViewById<View>(R.id.txtProviderHint).isVisible = usesKey &&
            ProviderPresets.indexOf(ProviderPresets.speechToText, address) >= 0
        btnApply.setText(when {
            guide != null -> R.string.server_save_connection
            usesKey -> R.string.settings_apply
            else -> R.string.stt_save_test_connection
        })
    }

    private fun hasConnectionDraft(): Boolean {
        val active = profiles.state?.active ?: return false
        return editApiKey.text.toString() != active.apiKey || editEndpoint.text.toString() != active.endpoint ||
            editModel.text.toString() != active.model || selectedAudioUploadFormat() != active.audioUploadFormat ||
            selectedAuthMode() != active.authMode || privateCa.selected != active.privateCa
    }

    private fun connectionEditable() = preferencesLoaded && !updatingProfile && testPreferences == null

    private fun refreshEditedConnection() {
        val ui = guide ?: return
        if (!connectionEditable()) return
        if (validationJob == null && hasGuideDraft()) txtApiStatus.isVisible = false
        ui.refreshConnectionActions()
    }

    private fun refreshConnectionControls() {
        val editable = connectionEditable()
        profiles.setEnabled(editable)
        privateCa.setEnabled(editable)
        refreshAuthControls()
        editEndpoint.isEnabled = editable
        editModel.isEnabled = editable
        spinnerSttPreset.isEnabled = editable
        spinnerAudioUploadFormat.isEnabled = editable
        findViewById<View>(R.id.btnOpenRouterModel).isEnabled = editable
        btnApply.isEnabled = editable && validationJob == null
        btnTestRecord.isEnabled = serverTestAllowed && (editable || capture != null)
        findViewById<Button>(R.id.btnTransferSettings).isEnabled = editable
        if (preferencesLoaded) profiles.state?.let { guide?.bind(it, shortcut = setupShortcut != null) }
    }

    private fun clearValidation() {
        validationJob?.cancel()
        validationJob = null
        txtApiStatus.isVisible = false
    }

    private fun bindProfiles(saved: EndpointProfiles) {
        val previousId = profiles.state?.activeId
        profiles.bind(saved)
        val active = saved.active
        editEndpoint.setText(active.endpoint)
        privateCa.bind(speechEndpoint(), active.privateCa)
        apiKeyField.load(active.apiKey, speechEndpoint(active.endpoint))
        switchNoApiKey.isChecked = active.authMode == SpeechAuthMode.NONE && ApiEndpoint.supportsKeylessSpeech(active.endpoint)
        editModel.setText(active.model)
        spinnerAudioUploadFormat.setSelection(active.audioUploadFormat.ordinal)
        if (previousId != active.id) {
            clearValidation()
            txtTestStatus.isVisible = false
            txtTestResult.text = ""
        }
    }

    private fun changeProfile(operation: suspend (PreferenceStore) -> EndpointProfiles) {
        if (!connectionEditable()) return
        val previous = checkNotNull(profiles.state)
        val store = preferenceStore
        updatingProfile = true
        refreshConnectionControls()
        var updated: EndpointProfiles? = null
        val write = enqueueSettingsWrite { updated = operation(store) }.also(store::trackEndpointWrite)
        scope.launch {
            val result = write.await()
            updatingProfile = false
            if (preferencesLoaded && result.isSuccess) {
                val saved = checkNotNull(updated)
                if (previous.activeId == saved.activeId) profiles.bind(saved) else bindProfiles(saved)
            } else if (result.isFailure) {
                showApiStatus(getString(R.string.settings_save_failed), Color.parseColor(COLOR_ERROR))
            }
            refreshConnectionControls()
        }
    }

    private fun loadCurrentPreferences() {
        preferencesLoad?.cancel()
        preferencesLoaded = false
        clearValidation()
        refreshConnectionControls()
        editLanguage.isEnabled = false
        editPrompt.isEnabled = false
        setKeyboardOptionsEnabled(false)
        preferencesLoad = scope.launch {
            pendingSettingsWrite?.join()
            val (p, savedProfiles) = preferenceStore.loadForSetup()
            val actionsPosition = preferenceStore.savedActionsPosition.first()
            val updateCheckEnabled = preferenceStore.isUpdateCheckEnabled()
            lastLoadedPreferences = p
            bindProfiles(savedProfiles)
            editLanguage.setText(p.languages)
            activeLanguage = p.effectiveLanguage
            editPrompt.setText(p.prompt)
            restoreRecognitionForm()
            bindingKeyboardOptions = true
            savedActionsPosition = actionsPosition
            spinnerSavedActions.setSelection(actionsPosition.ordinal)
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
            setUpdateSwitch(updateCheckEnabled)
            preferencesLoaded = true
            refreshConnectionControls()
            setKeyboardOptionsEnabled(true)
            editLanguage.isEnabled = true
            editPrompt.isEnabled = true
            profiles.restoreDialog(restoredProfileDialog)
            restoredProfileDialog = null
            setupShortcut?.let { local ->
                setupShortcut = null
                guide?.openModeSetup(local)
            }
            if (guide?.isServer != true &&
                ProviderPresets.indexOf(ProviderPresets.speechToText, editEndpoint.text.toString()) < 0) {
                sections.setExpanded(R.id.btnRecognitionDetails, true)
            }
        }
    }

    /** Retain exactly what is being edited; normalization belongs to explicit Save. */
    private fun captureRecognitionForm(onlyEdits: Boolean = false) = Bundle().apply {
        val active = profiles.state?.active ?: return@apply
        putString("profileId", active.id)
        if (!onlyEdits || hasConnectionDraft()) {
            putString("authMode", selectedAuthMode().name)
            putString("apiKey", apiKeyField.valueFor())
            putString("endpoint", editEndpoint.text.toString())
            putString("caOrigin", privateCa.selected?.origin)
            putString("caSha256", privateCa.selected?.sha256)
            putString("model", editModel.text.toString())
            putString(AUDIO_UPLOAD_FORMAT_STATE, selectedAudioUploadFormat().storageValue)
        }
        if (!onlyEdits || editLanguage.text.toString() != lastLoadedPreferences?.languages) {
            putString("languages", editLanguage.text.toString())
            putString("activeLanguage", activeLanguage)
        }
        if (!onlyEdits || editPrompt.text.toString() != lastLoadedPreferences?.prompt) {
            putString("prompt", editPrompt.text.toString())
        }
    }

    private fun restoreRecognitionForm() {
        val form = restoredRecognitionForm ?: return
        restoredRecognitionForm = null
        form.getString("languages")?.let { editLanguage.setText(it) }
        form.getString("prompt")?.let { editPrompt.setText(it) }
        activeLanguage = form.getString("activeLanguage", activeLanguage)
        if (form.getString("profileId") == profiles.state?.activeId) {
            form.getString("endpoint")?.let { endpoint ->
                editEndpoint.setText(endpoint)
                val origin = form.getString("caOrigin")
                val sha256 = form.getString("caSha256")
                privateCa.bind(speechEndpoint(), if (origin != null && sha256 != null) PrivateCa(origin, sha256) else null)
                apiKeyField.load(form.getString("apiKey").orEmpty(), speechEndpoint(endpoint))
            }
            form.getString("authMode")?.let {
                switchNoApiKey.isChecked = SpeechAuthMode.fromStorage(it) == SpeechAuthMode.NONE &&
                    ApiEndpoint.supportsKeylessSpeech(editEndpoint.text.toString())
            }
            form.getString("model")?.let { editModel.setText(it) }
            form.getString(AUDIO_UPLOAD_FORMAT_STATE)?.let {
                spinnerAudioUploadFormat.setSelection(AudioUploadFormat.fromStorage(it).ordinal)
            }
        }
    }

    private fun isPublicEndpoint(endpoint: String) =
        ApiEndpoint.isKnownProviderHost(ApiEndpoint.hostOf(endpoint)) ||
            ProviderPresets.indexOf(ProviderPresets.speechToText, endpoint) >= 0

    private fun emptyServerDraft(): Boolean {
        val stored = profiles.state?.active ?: return false
        return isPublicEndpoint(stored.endpoint) && editEndpoint.text.isNullOrEmpty() &&
            editModel.text.isNullOrEmpty() && editApiKey.text.isNullOrEmpty() &&
            selectedAudioUploadFormat() == stored.audioUploadFormat &&
            editLanguage.text.toString() == lastLoadedPreferences?.languages &&
            editPrompt.text.toString() == lastLoadedPreferences?.prompt
    }

    private fun prepareServer() {
        val active = profiles.state?.active ?: return
        if (isPublicEndpoint(active.endpoint)) {
            // A provider preset must never become the implicit destination for “my server”.
            clearValidation()
            editEndpoint.setText("")
            editModel.setText("")
            apiKeyField.load("", "")
        }
        sections.setExpanded(R.id.btnRecognitionDetails, false)
    }

    private fun restoreSavedFields() {
        clearValidation()
        profiles.state?.let(::bindProfiles)
        lastLoadedPreferences?.let { saved ->
            editLanguage.setText(saved.languages)
            editPrompt.setText(saved.prompt)
            activeLanguage = saved.effectiveLanguage
        }
    }

    private fun hasGuideDraft(): Boolean {
        val saved = lastLoadedPreferences ?: return true
        return hasConnectionDraft() ||
            TranscriptionLocale.formatCodes(TranscriptionLocale.parseCodes(editLanguage.text.toString())) !=
                TranscriptionLocale.formatCodes(TranscriptionLocale.parseCodes(saved.languages)) ||
            editPrompt.text.toString().trim() != saved.prompt.trim()
    }

    private fun guideCanContinue(): Boolean {
        val active = profiles.state?.active ?: return false
        if (guide?.isServer == true && isPublicEndpoint(active.endpoint)) {
            return false
        }
        return connectionEditable() && validationJob == null && guide?.needsCheck(active.id) != true &&
            active.configuredForFailover && !hasGuideDraft()
    }

    private fun saveAndValidate(confirmRemoval: Boolean = false) {
        if (!connectionEditable() || validationJob != null) return
        if (guide != null) {
            val address = editEndpoint.text.toString().trim()
            val endpoint = speechEndpoint(address)
            val addressError = when {
                address.isBlank() -> getString(R.string.server_address_required)
                ApiEndpoint.hostOf(endpoint).isEmpty() -> getString(R.string.server_invalid_address)
                guide?.isServer == true && isPublicEndpoint(endpoint) ->
                    getString(R.string.server_provider_address, getString(R.string.guide_service))
                else -> null
            }
            if (addressError != null) {
                if (guide?.isServer != true) sections.setExpanded(R.id.btnRecognitionDetails, true)
                editEndpoint.error = addressError
                editEndpoint.requestFocus()
                return
            }
            if (editModel.text.isNullOrBlank()) {
                if (guide?.isServer != true) sections.setExpanded(R.id.btnRecognitionDetails, true)
                editModel.error = getString(R.string.server_model_required)
                editModel.requestFocus()
                return
            }
            val active = profiles.state?.active ?: return
            val form = buildPreferences()
            when (profileSaveAction(form.speechAuthConfigured, active.apiKey.isNotBlank(),
                guide?.isConnectionStep == true)) {
                ProfileSaveAction.REQUIRE_KEY -> {
                    txtApiStatus.isVisible = false
                    editApiKey.error = if (ApiEndpoint.supportsKeylessSpeech(address)) {
                        getString(R.string.server_key_choice, getString(R.string.stt_use_without_key))
                    } else getString(R.string.error_api_key_missing)
                    editApiKey.requestFocus()
                    return
                }
                ProfileSaveAction.REMOVE_KEY -> if (!confirmRemoval) {
                    AlertDialog.Builder(this)
                        .setMessage(R.string.guide_remove_key)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            if (profiles.state?.active == active && buildPreferences() == form) {
                                saveAndValidate(confirmRemoval = true)
                            }
                        }.show()
                    return
                }
                ProfileSaveAction.CHECK -> Unit
            }
        }
        val prefs = buildPreferences()
        if (prefs.endpoint != editEndpoint.text.toString().trim()) editEndpoint.setText(prefs.endpoint)

        if (guide != null) {
            getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(btnApply.windowToken, 0)
            currentFocus?.clearFocus()
        }
        updatingProfile = true
        refreshConnectionControls()
        if (guide != null && !prefs.speechAuthConfigured) {
            txtApiStatus.isVisible = false
        } else {
            showApiStatus(getString(if (prefs.authMode == SpeechAuthMode.NONE)
                R.string.stt_testing_connection else R.string.pp_validating), getColor(R.color.key_text))
        }

        val store = preferenceStore
        val requireCheck = guide != null
        var checkToken: String? = null
        val save = enqueueSettingsWrite {
            checkToken = store.save(prefs, requireCheck)
        }.also(store::trackEndpointWrite)
        scope.launch {
            val savedSuccessfully = save.await().isSuccess
            updatingProfile = false
            if (!savedSuccessfully) {
                showApiStatus(getString(R.string.settings_save_failed), Color.parseColor(COLOR_ERROR))
                refreshConnectionControls()
                return@launch
            }
            if (!preferencesLoaded || profiles.state?.activeId != prefs.endpointProfileId) {
                refreshConnectionControls()
                return@launch
            }
            val current = checkNotNull(profiles.state)
            val savedProfile = current.active.copy(apiKey = prefs.apiKey, endpoint = prefs.endpoint,
                model = prefs.model, audioUploadFormat = prefs.audioUploadFormat, authMode = prefs.authMode,
                privateCa = prefs.privateCa)
            bindProfiles(current.withProfile(savedProfile))
            lastLoadedPreferences = prefs
            activeLanguage = prefs.effectiveLanguage
            if (guide != null && !prefs.speechAuthConfigured) {
                // A user clearing the last API key must be able to save that change offline.
                showApiStatus(getString(R.string.guide_key_removed), getColor(R.color.key_text))
            } else {
                validationJob = scope.launch { validateSavedConnection(prefs, checkToken) }
            }
            refreshConnectionControls()
        }
    }

    private suspend fun validateSavedConnection(prefs: UserPreferences, checkToken: String?) {
        try {
            val result = speechClient.validateCredentials(
                TranscriptionConfig(prefs.apiKey, prefs.endpoint, prefs.model, "", "",
                    authMode = prefs.authMode, privateCa = prefs.privateCa),
                cacheDir
            )

            if (profiles.state?.activeId != prefs.endpointProfileId || hasConnectionDraft()) {
                txtApiStatus.isVisible = false
                return
            }
            if (validationJob !== currentCoroutineContext()[Job]) return
            if (checkToken != null) {
                val current = try {
                    preferenceStore.finishConnectionCheck(prefs.endpointProfileId, checkToken, result.isSuccess)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    showApiStatus(getString(R.string.settings_save_failed), Color.parseColor(COLOR_ERROR))
                    return
                }
                if (!current || profiles.state?.activeId != prefs.endpointProfileId || hasConnectionDraft()) {
                    txtApiStatus.isVisible = false
                    return
                }
            }
            if (guide != null && hasGuideDraft()) {
                txtApiStatus.isVisible = false
                return
            }
            val saved = getString(R.string.settings_saved)
            result.onSuccess { msg ->
                val message = if (guide != null || prefs.authMode == SpeechAuthMode.NONE)
                    getString(R.string.stt_connection_verified) else msg
                showApiStatus("$saved $message", Color.parseColor(COLOR_OK))
            }.onFailure { error ->
                val failure = getString(R.string.status_error, error.message)
                val message = if (guide == null) "$saved $failure" else getString(R.string.guide_check_failed, failure)
                showApiStatus(message, Color.parseColor(COLOR_ERROR))
            }
        } finally {
            if (validationJob === currentCoroutineContext()[Job]) {
                validationJob = null
                refreshConnectionControls()
                guide?.revealConnectionResult()
            }
        }
    }

    private fun requestGuideMic() {
        scope.launch {
            if (preferenceStore.isMicDisclosureAccepted()) {
                MicPermission.requestOrOpenSettings(this@SetupActivity, preferenceStore)
            } else showMicDisclosure()
        }
    }

    private fun startTestRecording() {
        if (!serverTestAllowed || !connectionEditable()) return
        if (guide != null && !guideCanContinue()) {
            showTestStatus(getString(R.string.backup_profile_save_first), Color.parseColor(COLOR_ERROR))
            return
        }
        if (!MicPermission.isGranted(this)) {
            showTestStatus(getString(R.string.error_mic_permission), Color.parseColor(COLOR_ERROR))
            if (guide != null) requestGuideMic()
            else scope.launch { MicPermission.requestOrOpenSettings(this@SetupActivity, preferenceStore) }
            return
        }

        if (guide != null) {
            scope.launch {
                val disclosed = preferenceStore.isMicDisclosureAccepted()
                if (!serverTestAllowed || !btnTestRecord.isShown || !guideCanContinue() || isFinishing || isDestroyed ||
                    !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@launch
                if (disclosed) beginRecordingTest() else showMicDisclosure()
            }
        } else beginRecordingTest()
    }

    private fun beginRecordingTest() {
        if (!serverTestAllowed) return
        val prefs = buildPreferences()
        if (!prefs.speechAuthConfigured) {
            showTestStatus(
                getString(R.string.test_status_set_key, btnApply.text),
                Color.parseColor(COLOR_ERROR)
            )
            return
        }

        val session = MicrophoneCaptureSession(this)
        val started = session.beginForUpload(
            format = prefs.effectiveAudioUploadFormat,
            onAmplitude = {},
            onUnexpectedStop = { cancelTestRecording(session) }
        )
        if (!started) {
            session.release()
            showTestStatus(getString(R.string.error_mic_unavailable), Color.parseColor(COLOR_ERROR))
            return
        }
        capture = session
        testPreferences = prefs
        val limitMs = 60_000L
        testDeadlineMs = SystemClock.elapsedRealtime() + limitMs
        testTimeout = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            delay(limitMs)
            cancelTestRecording(session)
        }
        refreshConnectionControls()

        btnTestClear.setIconResource(R.drawable.ic_close)
        btnTestClear.setActionLabel(getString(android.R.string.cancel))
        btnTestRecord.text = getString(R.string.test_stop)
        btnTestRecord.backgroundTintList = ContextCompat.getColorStateList(this, R.color.mic_transcribing)
        showTestStatus(getString(R.string.test_status_recording), Color.parseColor(COLOR_WARN))
    }

    private fun detachTestRecording() {
        capture = null
        testTimeout?.cancel()
        testTimeout = null
        btnTestClear.setIconResource(R.drawable.ic_delete)
        btnTestClear.setActionLabel(getString(R.string.test_clear))
        btnTestRecord.text = getString(R.string.test_record)
        btnTestRecord.backgroundTintList = ContextCompat.getColorStateList(this, R.color.mic_recording)
    }

    private fun cancelTestRecording(session: MicrophoneCaptureSession) {
        // A late WAV callback or timeout belongs only to the session that registered it.
        if (capture !== session) return
        detachTestRecording()
        session.release()
        showTestStatus(getString(R.string.test_cancelled), Color.parseColor(COLOR_WARN))
        finishTest()
    }

    /** Only the explicit Stop & Transcribe action may hand a recording to the speech client. */
    private fun stopTestAndTranscribe(session: MicrophoneCaptureSession) {
        if (capture !== session) return
        // A queued tap can run before a delayed timeout callback when the main thread was busy.
        if (!serverTestAllowed || SystemClock.elapsedRealtime() >= testDeadlineMs) {
            cancelTestRecording(session)
            return
        }
        detachTestRecording()
        val finalization = session.finalizeAsync()
        session.release()

        btnTestRecord.isEnabled = false
        showTestStatus(getString(R.string.status_transcribing), Color.GRAY)

        val prefs = checkNotNull(testPreferences)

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
                    authMode = prefs.authMode,
                    privateCa = prefs.privateCa,
                    endpoint = prefs.endpoint,
                    model = prefs.model,
                    language = prefs.effectiveLanguage,
                    prompt = WhisperPromptBuilder.build(
                        TranscriptionLocale.promptFor(prefs.effectiveLanguage, prefs.prompt), vocabulary
                    )
                )

                // Finalizing the recording and reading the vocabulary can both suspend.
                if (!serverTestAllowed) return@launch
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
                finishTest()
            }
        }
    }

    private fun finishTest() {
        testPreferences = null
        refreshConnectionControls()
        if (reloadAfterTest && scope.isActive) {
            reloadAfterTest = false
            restoredRecognitionForm = captureRecognitionForm(onlyEdits = true)
            loadCurrentPreferences()
        }
    }

    private fun selectedAudioUploadFormat(): AudioUploadFormat =
        AudioUploadFormat.entries.getOrNull(spinnerAudioUploadFormat.selectedItemPosition)
            ?: AudioUploadFormat.AUTO

    private fun speechEndpoint(raw: String = editEndpoint.text.toString()): String =
        ApiEndpoint.complete(raw, SpeechToTextClient.REQUEST_PATH).ifBlank { getString(R.string.default_endpoint) }

    private fun buildPreferences() = UserPreferences(
        endpointProfileId = checkNotNull(profiles.state).activeId,
        authMode = selectedAuthMode(),
        apiKey = apiKeyField.valueFor().trim(),
        endpoint = speechEndpoint(),
        privateCa = privateCa.selected,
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
        guide?.refreshConnectionActions()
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
                // A user returning from Android keyboard settings can still be in quick setup.
                guide != null && !SettingsMode.seen(this@SetupActivity) &&
                    ServiceLocator.onDeviceSpeech?.let { it.localEnabled && it.localModelTitle == null } == true -> Unit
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
        spinnerSavedActions.isEnabled = enabled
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
                LinkOpener.open(this, MicPermission.privacyUrl)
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

    private var checkingUpdates: Job? = null

    private fun checkForUpdates(manual: Boolean = false) {
        if (guide != null && !BuildConfig.COMBINED_KEYBOARD) return
        if (!updateChannel.allowsCheck(manual) || checkingUpdates?.isActive == true) return
        checkingUpdates = scope.launch {
            releaseChecker.checkForUpdate(this@SetupActivity, manual)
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
            .setCancelable(guide != null)
            .apply { if (guide != null) setNegativeButton(android.R.string.cancel, null) }
            .setPositiveButton(R.string.mic_disclosure_continue) { _, _ ->
                scope.launch {
                    preferenceStore.setMicDisclosureAccepted()
                    refreshGuideMic()
                    MicPermission.requestOrOpenSettings(this@SetupActivity, preferenceStore)
                }
            }
            .setNeutralButton(R.string.mic_disclosure_privacy) { _, _ ->
                LinkOpener.open(this, MicPermission.privacyUrl)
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
