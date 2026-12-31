package com.tyraen.voicekeyboard.feature.postprocessing

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.text.BidiFormatter
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.feature.setup.setChoices
import com.tyraen.voicekeyboard.feature.setup.setSettingsContent
import com.tyraen.voicekeyboard.app.ServiceLocator
import com.tyraen.voicekeyboard.feature.setup.SettingsMode
import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences
import com.tyraen.voicekeyboard.core.config.ProviderPresets
import com.tyraen.voicekeyboard.core.logging.DiagnosticLog
import com.tyraen.voicekeyboard.core.locale.InterfaceLanguageManager
import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import com.tyraen.voicekeyboard.core.network.ApiEndpoint
import com.tyraen.voicekeyboard.core.ui.ApiKeyField
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.catch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

/** Keep an unsaved connection and its key together in memory only, never in the saved Bundle. */
internal class LocalEditingForm : ViewModel() {
    var original: PostProcessingPreferences? = null
    var draft: PostProcessingPreferences? = null
    var custom = false
}

class PostProcessingActivity : AppCompatActivity() {

    companion object {
        // Admitted changes survive closing this screen. Full Apply and narrow toggle writes
        // share an order, so an older form snapshot cannot overwrite a newer toggle tap.
        private val settingsWriteScope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
        private var pendingSettingsWrite: Deferred<Result<Unit>>? = null

        internal fun stopLocalEditing(): Deferred<Result<Unit>> =
            enqueueSettingsWrite(ServiceLocator.preferenceStore.revokeLocalEditing())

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
                    DiagnosticLog.recordFailure("PostProcessingSettings", "Could not save settings", error)
                    Result.failure(error)
                }
            }.also { pendingSettingsWrite = it }
        }
    }

    private lateinit var scrollView: ScrollView
    private lateinit var switchLocal: CompoundButton
    private lateinit var txtLocal: TextView
    private lateinit var switchEnabled: CompoundButton
    private lateinit var switchContextEnabled: CompoundButton
    private lateinit var checkTerminalVisible: CheckBox
    private lateinit var spinnerProvider: Spinner
    private lateinit var spinnerLlmPreset: Spinner
    private lateinit var editApiKey: EditText
    private lateinit var apiKeyField: ApiKeyField
    private lateinit var editEndpoint: EditText
    private lateinit var txtEndpointWarning: TextView
    private lateinit var editModel: EditText
    private lateinit var editTemperature: EditText
    private lateinit var editPromptFix: EditText
    private lateinit var editPromptShorten: EditText
    private lateinit var editPromptEmoji: EditText
    private lateinit var editPromptSuffix: EditText
    private lateinit var spinnerTranslateLang: Spinner
    private lateinit var editTranslateModel: EditText
    private lateinit var btnApply: Button
    private lateinit var txtStatus: TextView

    private val preferenceStore get() = ServiceLocator.preferenceStore
    private val postProcessingClient get() = ServiceLocator.postProcessingClient

    private val providers = listOf(
        PostProcessingPreferences.PROVIDER_OPENAI,
        PostProcessingPreferences.PROVIDER_CLAUDE
    )
    private val providerLabels by lazy {
        listOf(getString(R.string.pp_provider_openai), getString(R.string.pp_provider_claude))
    }

    private var suppressProviderChange = false
    private var loadingPreferences = true
    /** Position the code itself put the preset spinner at; its echo callback is ignored. */
    private var presetPosSetByCode = -1
    private val scope = MainScope()
    private val draft by lazy { ViewModelProvider(this)[LocalEditingForm::class.java] }
    private val local by lazy { ServiceLocator.onDeviceSpeech?.localEnabled == true }
    private var saved: PostProcessingPreferences? = null
    private var confirm: AlertDialog? = null
    private var stopObservingMode: (() -> Unit)? = null

    override fun onStart() {
        super.onStart()
        val device = ServiceLocator.onDeviceSpeech ?: return
        // The IME can change the speech route while the form is open in another window.
        stopObservingMode = device.observeMode { if (local != device.localEnabled) recreate() }
        if (local != device.localEnabled) recreate()
    }

    override fun onStop() {
        stopObservingMode?.invoke()
        stopObservingMode = null
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (local && !loadingPreferences) {
            draft.original = saved
            draft.custom = spinnerLlmPreset.selectedItemPosition == 0
            draft.draft = saved?.copy(
                provider = providers[spinnerProvider.selectedItemPosition],
                endpoint = editEndpoint.text.toString(),
                apiKey = apiKeyField.valueFor(),
                model = editModel.text.toString(),
                temperature = PostProcessingPreferences.parseTemperature(editTemperature.text.toString()),
                promptFix = editPromptFix.text.toString()
            )
        }
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        confirm?.dismiss()
        super.onDestroy()
        scope.cancel()
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(InterfaceLanguageManager.applyTo(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setSettingsContent(R.layout.activity_postprocessing, R.string.pp_settings_title)

        bindViews()
        setupProviderSpinner()
        setupPresetSpinner()
        setupTranslateLangSpinner()
        setupActions()
        loadPreferences()
    }

    private fun bindViews() {
        scrollView = findViewById(R.id.scrollPp)
        switchLocal = findViewById(R.id.switchPpLocal)
        txtLocal = findViewById(R.id.txtPpLocal)
        switchEnabled = findViewById(R.id.switchPpEnabled)
        switchContextEnabled = findViewById(R.id.switchPpContextEnabled)
        checkTerminalVisible = findViewById(R.id.checkTerminalVisible)
        // These values reload from admitted DataStore writes, not stale view snapshots.
        switchEnabled.isSaveEnabled = false
        switchContextEnabled.isSaveEnabled = false
        checkTerminalVisible.isSaveEnabled = false
        spinnerProvider = findViewById(R.id.spinnerProvider)
        spinnerLlmPreset = findViewById(R.id.spinnerLlmPreset)
        editApiKey = findViewById(R.id.editPpApiKey)
        editEndpoint = findViewById(R.id.editPpEndpoint)
        // Reload the entire connection together. Independent view restoration can combine
        // a draft server with a saved key, including via the empty-address fallback.
        spinnerProvider.isSaveEnabled = false
        spinnerLlmPreset.isSaveEnabled = false
        editEndpoint.isSaveEnabled = false
        apiKeyField = ApiKeyField(editApiKey) {
            val provider = providers.getOrNull(spinnerProvider.selectedItemPosition)
            if (provider == null) "" else PostProcessingPreferences(
                provider = provider, endpoint = editEndpoint.text.toString()
            ).resolvedEndpoint()
        }
        txtEndpointWarning = findViewById(R.id.txtPpEndpointWarning)
        editModel = findViewById(R.id.editPpModel)
        editTemperature = findViewById(R.id.editPpTemperature)
        editPromptFix = findViewById(R.id.editPromptFix)
        editPromptShorten = findViewById(R.id.editPromptShorten)
        editPromptEmoji = findViewById(R.id.editPromptEmoji)
        editPromptSuffix = findViewById(R.id.editPromptSuffix)
        spinnerTranslateLang = findViewById(R.id.spinnerTranslateLang)
        editTranslateModel = findViewById(R.id.editTranslateModel)
        btnApply = findViewById(R.id.btnPpApply)
        txtStatus = findViewById(R.id.txtPpStatus)
        for (field in listOf(editEndpoint, editApiKey, editModel, editTemperature, editTranslateModel,
            editPromptFix, editPromptShorten, editPromptEmoji, editPromptSuffix)) {
            field.privateImeOptions = SettingsMode.SETUP_INPUT
        }
        if (local) {
            findViewById<View>(R.id.ppServerMode).isVisible = false
            findViewById<View>(R.id.ppTranslation).isVisible = false
            findViewById<View>(R.id.ppOtherPrompts).isVisible = false
            findViewById<View>(R.id.txtPpShared).isVisible = true
            // Choose the recipient before entering a key. Changing origins clears the key.
            val service = findViewById<View>(R.id.ppService)
            val form = service.parent as LinearLayout
            form.removeView(service)
            form.addView(service, form.indexOfChild(findViewById<View>(R.id.ppServerMode)))
            for (field in listOf(editModel, editTemperature, editPromptFix)) field.isSaveEnabled = false
            editPromptFix.maxLines = 6
            btnApply.setText(R.string.local_pp_review)
        }
    }

    private fun setupProviderSpinner() {
        spinnerProvider.setChoices(providerLabels)

        spinnerProvider.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressProviderChange) return
                apiKeyField.clearIfChanged()
                val provider = providers[position]
                editEndpoint.hint = PostProcessingPreferences.defaultEndpoint(provider)
                updatePresetSelection()
                updateModelHints()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    /**
     * "Custom" plus the known providers. Picking one sets the dialect, address and a model that
     * exists there, and resets translation/rhyme to that provider's default. Editing the address
     * by hand only moves the spinner to whatever matches, or "Custom".
     */
    private fun setupPresetSpinner() {
        val labels = listOf(getString(R.string.preset_custom)) + ProviderPresets.postProcessing.map { it.name }
        spinnerLlmPreset.setChoices(labels)

        spinnerLlmPreset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position != spinnerLlmPreset.selectedItemPosition) return
                if (position == presetPosSetByCode) {
                    presetPosSetByCode = -1
                    return
                }
                presetPosSetByCode = -1
                if (loadingPreferences) return
                if (local) showCustomFields(position == 0)
                val preset = ProviderPresets.postProcessing.getOrNull(position - 1) ?: return
                preset.provider?.let { spinnerProvider.setSelection(providers.indexOf(it)) }
                editEndpoint.setText(preset.endpoint)
                editModel.setText(preset.model)
                editTranslateModel.setText("")
                updateModelHints()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        editEndpoint.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                apiKeyField.clearIfChanged()
                txtEndpointWarning.isVisible = ApiEndpoint.isUnencrypted(s?.toString() ?: "")
                if (local && !loadingPreferences && spinnerLlmPreset.selectedItemPosition == 0) {
                    PostProcessingPreferences.providerFor(s.toString().trim())?.let {
                        spinnerProvider.setSelection(providers.indexOf(it))
                    }
                }
                updatePresetSelection()
                updateModelHints()
            }
        })
    }

    private fun showCustomFields(show: Boolean) {
        for (id in listOf(R.id.ppEndpointTitle, R.id.ppEndpointHint, R.id.editPpEndpoint,
            R.id.ppFormatTitle, R.id.spinnerProvider, R.id.ppFormatHint)) {
            findViewById<View>(id).isVisible = show
        }
    }

    private fun updatePresetSelection(retainCustom: Boolean = false) {
        if (spinnerLlmPreset.adapter == null) return
        val provider = providers.getOrNull(spinnerProvider.selectedItemPosition) ?: return
        val address = editEndpoint.text.toString().trim()
        val pos = if (local) {
            // Never collapse a custom address mid-edit, or hide overrides on a known host.
            if (!loadingPreferences) return
            val endpoint = address.ifBlank { PostProcessingPreferences.defaultEndpoint(provider) }
            val index = if (retainCustom) -1 else ProviderPresets.postProcessing.indexOfFirst {
                it.endpoint == endpoint && it.provider == provider
            }
            showCustomFields(index < 0)
            index + 1
        } else ProviderPresets.postProcessingIndexOf(address, provider) + 1
        if (spinnerLlmPreset.selectedItemPosition != pos) {
            // Recognizing a service must not act like the user selected its preset: model and
            // translation overrides remain untouched while loading or editing an address.
            presetPosSetByCode = pos
            spinnerLlmPreset.setSelection(pos, false)
        }
    }

    private fun updateModelHints() {
        val selectedProvider = providers.getOrNull(spinnerProvider.selectedItemPosition) ?: return
        val endpoint = editEndpoint.text.toString().trim()
        // Apply follows a recognized address even when the dialect spinner still differs.
        val provider = PostProcessingPreferences.providerFor(endpoint) ?: selectedProvider
        val preferences = PostProcessingPreferences(
            provider = provider,
            endpoint = endpoint,
            model = editModel.text.toString().trim()
        )
        editModel.hint = preferences.defaultModel()
        editTranslateModel.hint = preferences.resolvedTranslateModel()
    }

    private fun setupTranslateLangSpinner() {
        val locales = TranscriptionLocale.entries
        val displayNames = locales.map { "${it.displayName} (${it.code})" }
        spinnerTranslateLang.setChoices(displayNames)
    }

    private fun setupActions() {
        btnApply.setOnClickListener { saveAndValidate() }
        editModel.doAfterTextChanged { updateModelHints() }

        switchLocal.setOnCheckedChangeListener { _, checked ->
            val pp = saved ?: return@setOnCheckedChangeListener
            val active = pp.permitsLocalRequest(pp)
            if (checked == active) return@setOnCheckedChangeListener
            // Keep the switch in its saved state until a choice has actually been committed.
            switchLocal.isChecked = active
            if (checked) {
                if (local) saveAndValidate()
            } else {
                observeSettingsWrite(stopLocalEditing())
            }
        }
        switchEnabled.setOnCheckedChangeListener { _, isChecked ->
            if (loadingPreferences) return@setOnCheckedChangeListener
            if (!isChecked) ServiceLocator.transcriptionQueue.clearPostProcessingContext()
            val store = preferenceStore
            observeSettingsWrite(enqueueSettingsWrite { store.setPostProcessingEnabled(isChecked) })
        }
        switchContextEnabled.setOnCheckedChangeListener { _, isChecked ->
            if (loadingPreferences) return@setOnCheckedChangeListener
            if (!isChecked) ServiceLocator.transcriptionQueue.clearPostProcessingContext()
            val store = preferenceStore
            observeSettingsWrite(enqueueSettingsWrite { store.setPostProcessingContextEnabled(isChecked) })
        }
        checkTerminalVisible.setOnCheckedChangeListener { _, isChecked ->
            if (loadingPreferences) return@setOnCheckedChangeListener
            val store = preferenceStore
            observeSettingsWrite(enqueueSettingsWrite { store.setPostProcessingTerminalVisible(isChecked) })
        }
    }

    private fun observeSettingsWrite(write: Deferred<Result<Unit>>) {
        scope.launch {
            if (write.await().isFailure) showSaveFailure()
        }
    }

    private fun showSaveFailure() {
        showStatus(getString(R.string.status_error, getString(R.string.settings_save_failed)), Color.parseColor("#EF4444"))
    }

    private fun loadPreferences() {
        switchEnabled.isEnabled = false
        switchContextEnabled.isEnabled = false
        checkTerminalVisible.isEnabled = false
        btnApply.isEnabled = false
        scope.launch {
            pendingSettingsWrite?.join()
            preferenceStore.postProcessingSettings.catch { error ->
                if (error !is IOException) throw error
                showSaveFailure()
            }.collect { pp ->
                val previous = saved
                saved = pp
                if (previous != pp) confirm?.dismiss()
                if (previous == null || (local && !previous.sameLocalSettings(pp))) {
                    val retained = draft.draft?.takeIf { local && draft.original == pp }
                    draft.draft = null
                    draft.original = null
                    populate(retained ?: pp, retained != null && draft.custom)
                }
                val active = pp.permitsLocalRequest(pp)
                switchLocal.isVisible = local || active
                switchLocal.isChecked = active
                txtLocal.isVisible = local || active
                txtLocal.text = if (active) getString(R.string.local_pp_on, pp.localRecipient(this@PostProcessingActivity))
                    else getString(R.string.local_pp_off)
                if (local) btnApply.setText(if (active) R.string.dictionary_save else R.string.local_pp_review)
            }
        }
    }

    private fun populate(pp: PostProcessingPreferences, retainCustom: Boolean) {
        loadingPreferences = true
        switchEnabled.isChecked = pp.enabled
        switchContextEnabled.isChecked = pp.contextEnabled
        checkTerminalVisible.isChecked = pp.terminalVisible

        suppressProviderChange = true
        val providerIndex = providers.indexOf(pp.provider).coerceAtLeast(0)
        spinnerProvider.setSelection(providerIndex)
        suppressProviderChange = false

        editEndpoint.setText(pp.endpoint)
        apiKeyField.load(pp.apiKey, pp.resolvedEndpoint())
        editModel.setText(pp.model)
        editTemperature.setText(pp.temperature.toString())

        editEndpoint.hint = PostProcessingPreferences.defaultEndpoint(pp.provider)

        editPromptFix.setText(pp.promptFix.ifBlank { PostProcessingPreferences.DEFAULT_PROMPT_FIX })
        editPromptShorten.setText(pp.promptShorten.ifBlank { PostProcessingPreferences.DEFAULT_PROMPT_SHORTEN })
        editPromptEmoji.setText(pp.resolvedPromptEmoji())
        editPromptSuffix.setText(pp.promptSuffix.ifBlank { PostProcessingPreferences.DEFAULT_PROMPT_SUFFIX })

        spinnerTranslateLang.setSelection(TranscriptionLocale.positionOf(pp.translateLang))
        editTranslateModel.setText(pp.translateModel)
        updatePresetSelection(retainCustom)
        updateModelHints()
        loadingPreferences = false
        switchEnabled.isEnabled = true
        switchContextEnabled.isEnabled = true
        checkTerminalVisible.isEnabled = true
        btnApply.isEnabled = true
    }

    private fun saveAndValidate() {
        if (loadingPreferences || confirm != null || !btnApply.isEnabled) return
        val previous = saved ?: return
        if (local != (ServiceLocator.onDeviceSpeech?.localEnabled == true)) return
        var provider = providers[spinnerProvider.selectedItemPosition]
        val rawEndpoint = editEndpoint.text.toString().trim()

        // The address is the more deliberate input: the spinner defaults to Claude, yet people
        // paste OpenAI-style URLs (OpenRouter, Groq) and then see "invalid key" for what is really
        // a dialect mismatch. When the address clearly belongs to the other provider, follow it
        // and say so in the status line.
        var switchedNote: String? = null
        val detected = PostProcessingPreferences.providerFor(rawEndpoint)
        if (detected != null && detected != provider) {
            provider = detected
            spinnerProvider.setSelection(providers.indexOf(provider))
            switchedNote = getString(R.string.pp_provider_switched, providerLabels[providers.indexOf(provider)])
        }

        // A base URL ("…/api/v1") becomes the full request path; show the user what will be called.
        val endpoint = ApiEndpoint.complete(rawEndpoint, PostProcessingPreferences.defaultPath(provider))
        if (endpoint != rawEndpoint) editEndpoint.setText(endpoint)

        val connection = previous.copy(
            provider = provider,
            apiKey = apiKeyField.valueFor(endpoint.ifBlank { PostProcessingPreferences.defaultEndpoint(provider) }).trim(),
            endpoint = endpoint,
            model = editModel.text.toString().trim(),
            temperature = PostProcessingPreferences.parseTemperature(editTemperature.text.toString()),
            // The fields are prefilled with the defaults; saving that text verbatim would pin the
            // user to this version's wording. Blank means "follow the shipped default".
            promptFix = PostProcessingPreferences.normalizePrompt(editPromptFix.text.toString(), PostProcessingPreferences.DEFAULT_PROMPT_FIX)
        )
        if (local) return reviewLocalEditing(previous, connection)

        val prefs = connection.copy(
            enabled = switchEnabled.isChecked,
            promptShorten = PostProcessingPreferences.normalizePrompt(editPromptShorten.text.toString(), PostProcessingPreferences.DEFAULT_PROMPT_SHORTEN),
            promptEmoji = PostProcessingPreferences.normalizePrompt(editPromptEmoji.text.toString(), PostProcessingPreferences.DEFAULT_PROMPT_EMOJI),
            promptSuffix = PostProcessingPreferences.normalizePrompt(editPromptSuffix.text.toString(), PostProcessingPreferences.DEFAULT_PROMPT_SUFFIX),
            translateLang = TranscriptionLocale.entries[spinnerTranslateLang.selectedItemPosition].code,
            translateModel = editTranslateModel.text.toString().trim(),
            terminalVisible = checkTerminalVisible.isChecked,
            contextEnabled = switchContextEnabled.isChecked
        )

        if (previous.permitsLocalRequest(previous) && !previous.sameLocalSettings(prefs)) {
            confirm = AlertDialog.Builder(this).setMessage(R.string.local_pp_reset)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.dictionary_save) { _, _ -> saveServer(prefs, switchedNote) }
                .setOnDismissListener { confirm = null }.show()
        } else saveServer(prefs, switchedNote)
    }

    private fun reviewLocalEditing(previous: PostProcessingPreferences, prefs: PostProcessingPreferences) {
        val url = prefs.resolvedEndpoint().toHttpUrlOrNull()
        if (url == null || url.username.isNotEmpty() || url.password.isNotEmpty()) {
            editEndpoint.error = getString(R.string.server_invalid_address)
            editEndpoint.requestFocus()
            return
        }
        if (prefs.apiKey.isBlank()) {
            editApiKey.error = getString(R.string.server_key_required)
            editApiKey.requestFocus()
            return
        }
        if (previous.permitsLocalRequest(prefs)) return finish()
        val bidi = BidiFormatter.getInstance(resources.configuration.locales[0])
        val origin = bidi.unicodeWrap(url.redact().removeSuffix("/..."))
        val body = getString(R.string.local_pp_disclosure, origin) +
            if (ApiEndpoint.isUnencrypted(prefs.resolvedEndpoint())) "\n\n" + getString(R.string.endpoint_unencrypted_warning) else ""
        confirm = AlertDialog.Builder(this)
            .setTitle(getString(R.string.local_pp_confirm, prefs.localRecipient(this, compact = true)))
            .setMessage(body)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.local_pp_allow) { _, _ -> enableLocalEditing(previous, prefs) }
            .setOnDismissListener { confirm = null }.show()
    }

    private fun enableLocalEditing(previous: PostProcessingPreferences, prefs: PostProcessingPreferences) {
        val device = ServiceLocator.onDeviceSpeech ?: return
        if (!device.localEnabled || saved != previous) return
        val store = preferenceStore
        val queue = ServiceLocator.transcriptionQueue
        switchLocal.isEnabled = false
        btnApply.isEnabled = false
        // No key probe or transcript is sent by this confirmation. A changed form must be reviewed again.
        val write = enqueueSettingsWrite {
            check(device.localEnabled && store.saveAndEnableLocalEditing(previous, prefs))
            if (previous.provider != prefs.provider || previous.resolvedEndpoint() != prefs.resolvedEndpoint()) {
                queue.clearPostProcessingContext()
            }
        }
        scope.launch {
            if (write.await().isSuccess) finish() else {
                switchLocal.isEnabled = true
                btnApply.isEnabled = true
                showSaveFailure()
            }
        }
    }

    private fun saveServer(prefs: PostProcessingPreferences, switchedNote: String?) {
        val saved = listOfNotNull(switchedNote, getString(R.string.pp_saved)).joinToString("\n")

        btnApply.isEnabled = false
        showStatus(getString(R.string.pp_validating), Color.GRAY)

        val store = preferenceStore
        val queue = ServiceLocator.transcriptionQueue
        val save = enqueueSettingsWrite {
            val previous = store.loadPostProcessing()
            if (previous.provider != prefs.provider || previous.resolvedEndpoint() != prefs.resolvedEndpoint()) {
                queue.clearPostProcessingContext()
            }
            store.savePostProcessing(prefs)
        }
        scope.launch {
            if (save.await().isFailure) {
                showSaveFailure()
                btnApply.isEnabled = true
                return@launch
            }

            if (prefs.apiKey.isBlank()) {
                showStatus(saved, Color.parseColor("#4CAF50"))
                btnApply.isEnabled = true
                return@launch
            }

            val result = postProcessingClient.validateCredentials(prefs)

            result.onSuccess { msg ->
                showStatus("$saved $msg", Color.parseColor("#4CAF50"))
            }.onFailure { error ->
                showStatus("$saved Error: ${error.message}", Color.parseColor("#EF4444"))
            }

            btnApply.isEnabled = true
        }
    }

    private fun showStatus(message: String, color: Int) {
        txtStatus.text = message
        txtStatus.setTextColor(color)
        txtStatus.visibility = View.VISIBLE
        // The status sits below the Apply button, at the very end of a long form; without this
        // a multi-line error is cut off at the screen edge and the user never sees the reason.
        scrollView.post { scrollView.smoothScrollTo(0, scrollView.getChildAt(0).height) }
    }
}
