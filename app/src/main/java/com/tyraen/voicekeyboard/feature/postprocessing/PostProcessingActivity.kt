package com.tyraen.voicekeyboard.feature.postprocessing

import android.content.Context
import android.os.Bundle
import android.view.View
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.annotation.ColorRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.text.BidiFormatter
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.feature.setup.setChoices
import com.tyraen.voicekeyboard.feature.setup.setSettingsContent
import com.tyraen.voicekeyboard.app.ServiceLocator
import com.tyraen.voicekeyboard.feature.setup.SettingsMode
import com.tyraen.voicekeyboard.feature.setup.SettingsSections
import com.tyraen.voicekeyboard.core.config.PostProcessingPreferences
import com.tyraen.voicekeyboard.core.config.ProviderPresets
import com.tyraen.voicekeyboard.core.config.SettingsWrites
import com.tyraen.voicekeyboard.core.locale.InterfaceLanguageManager
import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import com.tyraen.voicekeyboard.core.network.ApiEndpoint
import com.tyraen.voicekeyboard.core.ui.ApiKeyField
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.catch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

/** Keep an unsaved connection and its key together in memory only, never in the saved Bundle. */
internal class EditingDraft : ViewModel() {
    var form: PostProcessingForm? = null
}

class PostProcessingActivity : AppCompatActivity() {

    companion object {
        internal fun stopLocalEditing(): Deferred<Result<Unit>> =
            enqueueSettingsWrite(ServiceLocator.preferenceStore.revokeLocalEditing())

        private fun enqueueSettingsWrite(write: suspend () -> Unit) =
            SettingsWrites.shared.enqueue("PostProcessingSettings", write)
    }

    private lateinit var scrollView: ScrollView
    private lateinit var switchLocal: CompoundButton
    private lateinit var txtLocal: TextView
    private lateinit var switchEnabled: CompoundButton
    private lateinit var switchContextEnabled: CompoundButton
    private lateinit var checkTerminalVisible: CompoundButton
    private lateinit var sections: SettingsSections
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
    private val draft by lazy { ViewModelProvider(this)[EditingDraft::class.java] }
    private val local by lazy { ServiceLocator.onDeviceSpeech?.localEnabled == true }
    private var saved: PostProcessingPreferences? = null
    private var submitted: PostProcessingPreferences? = null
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
        sections.saveState(outState)
        if (!loadingPreferences) draft.form = saved?.let { readForm(it) }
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
        sections = SettingsSections(this, savedInstanceState, buildList {
            if (!local) add(R.id.btnPpTranslation to R.id.ppTranslation)
            add(R.id.btnPpPrompts to R.id.ppPrompts)
        })
        setupProviderSpinner()
        setupPresetSpinner()
        setupTranslateLangSpinner()
        setupActions()
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = requestLeave()
        })
        val requested = if (savedInstanceState == null) intent.getIntExtra(SettingsMode.EXTRA_SECTION, 0) else null
        loadPreferences(requested)
    }

    private fun bindViews() {
        scrollView = findViewById(R.id.scrollPp)
        switchLocal = findViewById(R.id.switchPpLocal)
        txtLocal = findViewById(R.id.txtPpLocal)
        switchEnabled = findViewById(R.id.switchPpEnabled)
        switchContextEnabled = findViewById(R.id.switchPpContextEnabled)
        checkTerminalVisible = findViewById(R.id.checkTerminalVisible)
        spinnerProvider = findViewById(R.id.spinnerProvider)
        spinnerLlmPreset = findViewById(R.id.spinnerLlmPreset)
        editApiKey = findViewById(R.id.editPpApiKey)
        editEndpoint = findViewById(R.id.editPpEndpoint)
        // Reload the entire connection together. Independent view restoration can combine
        // a draft server with a saved key, including via the empty-address fallback.
        spinnerProvider.isSaveEnabled = false
        spinnerLlmPreset.isSaveEnabled = false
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
        spinnerTranslateLang.isSaveEnabled = false
        editTranslateModel = findViewById(R.id.editTranslateModel)
        btnApply = findViewById(R.id.btnPpApply)
        txtStatus = findViewById(R.id.txtPpStatus)
        for (field in listOf(editEndpoint, editApiKey, editModel, editTemperature, editTranslateModel,
            editPromptFix, editPromptShorten, editPromptEmoji, editPromptSuffix)) {
            field.privateImeOptions = SettingsMode.SETUP_INPUT
            field.isSaveEnabled = false
            field.doAfterTextChanged {
                if (!loadingPreferences) txtStatus.isVisible = false
            }
        }
        if (local) {
            findViewById<View>(R.id.ppServerHeading).isVisible = false
            findViewById<View>(R.id.ppServerMode).isVisible = false
            findViewById<View>(R.id.btnPpTranslation).isVisible = false
            findViewById<View>(R.id.ppOtherPrompts).isVisible = false
            findViewById<Button>(R.id.btnPpPrompts).setText(R.string.pp_prompt_fix_label)
            findViewById<View>(R.id.ppFixLabel).isVisible = false
            findViewById<View>(R.id.ppPromptsHint).isVisible = false
            findViewById<View>(R.id.btnPpPrompts).labelFor = R.id.editPromptFix
            btnApply.setText(R.string.local_pp_review)
        }
    }

    private fun setupProviderSpinner() {
        spinnerProvider.setChoices(providerLabels)

        spinnerProvider.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressProviderChange || position != spinnerProvider.selectedItemPosition) return
                apiKeyField.clearIfChanged()
                val provider = providers[position]
                editEndpoint.hint = PostProcessingPreferences.defaultEndpoint(provider)
                updateModelHints()
                invalidateStaleResult()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    /**
     * "Custom" plus the known providers. Picking one sets the dialect, address and a model that
     * exists there, and resets translation/rhyme to that provider's default.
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
                showProviderDetails(position)
                val preset = ProviderPresets.postProcessing.getOrNull(position - 1) ?: return
                preset.provider?.let { spinnerProvider.setSelection(providers.indexOf(it)) }
                editEndpoint.setText(preset.endpoint)
                editModel.setText(preset.model)
                editTranslateModel.setText("")
                updateModelHints()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        editEndpoint.doAfterTextChanged { text ->
            apiKeyField.clearIfChanged()
            val address = text.toString().trim()
            txtEndpointWarning.isVisible = ApiEndpoint.isUnencrypted(address)
            if (!loadingPreferences && spinnerLlmPreset.selectedItemPosition == 0) {
                PostProcessingPreferences.providerFor(address)?.let {
                    spinnerProvider.setSelection(providers.indexOf(it))
                }
            }
            updateModelHints()
        }
    }

    private fun updatePresetSelection(pp: PostProcessingPreferences, retainCustom: Boolean) {
        // Never collapse a custom address mid-edit, or hide overrides on a known host.
        val index = if (retainCustom) -1 else pp.exactPresetIndex()
        val pos = index + 1
        showProviderDetails(pos)
        if (spinnerLlmPreset.selectedItemPosition != pos) {
            // Recognizing a service must not act like the user selected its preset: model and
            // translation overrides remain untouched while loading or editing an address.
            presetPosSetByCode = pos
            spinnerLlmPreset.setSelection(pos, false)
        }
    }

    private fun showProviderDetails(position: Int) {
        val preset = ProviderPresets.postProcessing.getOrNull(position - 1)
        findViewById<View>(R.id.ppCustomFields).isVisible = preset == null
        // The gateway model-ID example only applies to a custom address or OpenRouter.
        findViewById<View>(R.id.txtPpModelHint).isVisible = preset == null || ApiEndpoint.isOpenRouter(preset.endpoint)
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
        spinnerTranslateLang.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) =
                invalidateStaleResult()
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
    }

    private fun invalidateStaleResult() {
        val sent = submitted ?: return
        if (!loadingPreferences && txtStatus.isVisible && readForm(sent).hasChanges()) {
            txtStatus.isVisible = false
        }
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
            if (write.await().isSuccess) return@launch
            Toast.makeText(this@PostProcessingActivity, R.string.settings_save_failed, Toast.LENGTH_LONG).show()
            // Older failures must not undo newer taps or discard unrelated draft fields.
            val current = try {
                SettingsWrites.shared.readLatest { preferenceStore.loadPostProcessing() }
            } catch (_: IOException) {
                saved ?: return@launch
            }
            loadingPreferences = true
            showServerToggles(current)
            loadingPreferences = false
        }
    }

    private fun showSaveFailure() {
        if (btnApply.top > scrollView.scrollY + scrollView.height) {
            Toast.makeText(this, R.string.settings_save_failed, Toast.LENGTH_LONG).show()
        }
        showStatus(getString(R.string.settings_save_failed), R.color.settings_error)
    }

    private fun loadPreferences(requested: Int?) {
        // Keep the first frame from flashing default fields and then moving them under a finger.
        scrollView.visibility = View.INVISIBLE
        switchEnabled.isEnabled = false
        switchContextEnabled.isEnabled = false
        checkTerminalVisible.isEnabled = false
        btnApply.isEnabled = false
        scope.launch {
            SettingsWrites.shared.awaitPending()
            preferenceStore.postProcessingSettings.catch { error ->
                if (error !is IOException) throw error
                Toast.makeText(this@PostProcessingActivity, R.string.settings_load_failed, Toast.LENGTH_LONG).show()
                finish()
            }.collect { pp ->
                val previous = saved
                saved = pp
                if (previous != pp) confirm?.dismiss()
                if (previous == null || (local && !previous.sameLocalSettings(pp))) {
                    val retained = draft.form?.takeIf { previous == null && it.canRestore(pp, local) }
                    draft.form = null
                    populate(pp, retained)
                }
                val active = pp.permitsLocalRequest(pp)
                findViewById<View>(R.id.ppLocalMode).isVisible = local || active
                findViewById<View>(R.id.txtPpShared).isVisible = local || active
                switchLocal.isEnabled = local || active
                switchLocal.isChecked = active
                txtLocal.text = if (active) getString(R.string.local_pp_on, pp.localRecipient(this@PostProcessingActivity))
                    else getString(R.string.local_pp_off)
                if (local) btnApply.setText(if (active) R.string.dictionary_save else R.string.local_pp_review)
                if (previous == null) {
                    scrollView.isVisible = true
                    // Make existing overrides visible before the user changes a shared destination.
                    // On recreation keep the user's expansion and scroll state instead.
                    if (requested != null) {
                        if (!local && pp.translateModel.isNotBlank()) sections.setExpanded(R.id.btnPpTranslation, true)
                        if (local && pp.promptFix.isNotBlank()) sections.setExpanded(R.id.btnPpPrompts, true)
                    }
                    when (requested) {
                        R.string.local_pp_send -> if (local || active) {
                            scrollView.doOnPreDraw { scrollView.scrollTo(0, findViewById<View>(R.id.ppLocalMode).top) }
                        }
                        R.string.pp_terminal_visible, R.string.pp_context_enable -> if (!local) {
                            val target = if (requested == R.string.pp_terminal_visible) checkTerminalVisible else switchContextEnabled
                            scrollView.doOnPreDraw {
                                scrollView.scrollTo(0, findViewById<View>(R.id.ppServerMode).top + target.top)
                            }
                        }
                        R.string.pp_prompts_title -> openSection(R.id.btnPpPrompts)
                        R.string.pp_translate_title -> if (!local) openSection(R.id.btnPpTranslation)
                    }
                }
            }
        }
    }

    private fun openSection(button: Int) {
        sections.setExpanded(button, true)
        scrollView.doOnPreDraw { scrollView.scrollTo(0, findViewById<View>(button).top) }
    }

    private fun showServerToggles(pp: PostProcessingPreferences) {
        switchEnabled.isChecked = pp.enabled
        switchContextEnabled.isChecked = pp.contextEnabled
        checkTerminalVisible.isChecked = pp.terminalVisible
    }

    private fun populate(current: PostProcessingPreferences, retained: PostProcessingForm?) {
        loadingPreferences = true
        showServerToggles(current)
        val pp = retained?.fields ?: current

        suppressProviderChange = true
        val providerIndex = providers.indexOf(pp.provider).coerceAtLeast(0)
        spinnerProvider.setSelection(providerIndex)
        suppressProviderChange = false

        editEndpoint.setText(pp.endpoint)
        apiKeyField.load(pp.apiKey, pp.resolvedEndpoint())
        editModel.setText(pp.model)
        editTemperature.setText(retained?.temperatureText ?: pp.temperature.toString())

        editEndpoint.hint = PostProcessingPreferences.defaultEndpoint(pp.provider)

        // An intentionally cleared field is still a draft, even when a shipped default exists.
        editPromptFix.setText(retained?.fields?.promptFix ?: pp.resolvedPromptFix())
        editPromptShorten.setText(retained?.fields?.promptShorten ?: pp.resolvedPromptShorten())
        editPromptEmoji.setText(retained?.fields?.promptEmoji ?: pp.resolvedPromptEmoji())
        editPromptSuffix.setText(retained?.fields?.promptSuffix ?: pp.resolvedPromptSuffix())

        spinnerTranslateLang.setSelection(TranscriptionLocale.positionOf(pp.translateLang))
        editTranslateModel.setText(pp.translateModel)
        updatePresetSelection(pp, retained?.custom == true)
        updateModelHints()
        loadingPreferences = false
        switchEnabled.isEnabled = true
        switchContextEnabled.isEnabled = true
        checkTerminalVisible.isEnabled = true
        btnApply.isEnabled = true
    }

    private fun readForm(
        previous: PostProcessingPreferences,
        provider: String = providers[spinnerProvider.selectedItemPosition],
        endpoint: String = editEndpoint.text.toString()
    ): PostProcessingForm {
        val destination = previous.copy(provider = provider, endpoint = endpoint)
        val fields = destination.copy(
            apiKey = apiKeyField.valueFor(destination.resolvedEndpoint()),
            model = editModel.text.toString(),
            promptFix = editPromptFix.text.toString(),
            promptShorten = editPromptShorten.text.toString(),
            promptEmoji = editPromptEmoji.text.toString(),
            promptSuffix = editPromptSuffix.text.toString(),
            translateLang = TranscriptionLocale.entries[spinnerTranslateLang.selectedItemPosition].code,
            translateModel = editTranslateModel.text.toString()
        )
        return PostProcessingForm(previous, local, spinnerLlmPreset.selectedItemPosition == 0,
            fields, editTemperature.text.toString())
    }

    private fun requestLeave() {
        // Spinner changes do not fire a text watcher. Compare with the submitted form while
        // validation is running, even before Android dispatches the selection callback.
        val previous = if (btnApply.isEnabled) saved else submitted
        if (previous == null || !readForm(previous).hasChanges()) return finish()
        confirm = AlertDialog.Builder(this)
            .setMessage(R.string.pp_discard_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.endpoint_profile_discard) { _, _ -> finish() }
            .setOnDismissListener { confirm = null }.show()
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

        val prefs = readForm(previous, provider, endpoint).preferences()
        val url = prefs.resolvedEndpoint().toHttpUrlOrNull()
        if (url == null || url.username.isNotEmpty() || url.password.isNotEmpty()) {
            editEndpoint.error = getString(R.string.server_invalid_address)
            editEndpoint.requestFocus()
            return
        }
        if (local) return reviewLocalEditing(previous, prefs, url)
        if (previous.permitsLocalRequest(previous) && !previous.sameLocalSettings(prefs)) {
            confirm = AlertDialog.Builder(this).setMessage(R.string.local_pp_reset)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.dictionary_save) { _, _ -> saveServer(prefs, switchedNote) }
                .setOnDismissListener { confirm = null }.show()
        } else saveServer(prefs, switchedNote)
    }

    private fun reviewLocalEditing(
        previous: PostProcessingPreferences, prefs: PostProcessingPreferences, url: HttpUrl
    ) {
        if (prefs.apiKey.isBlank()) {
            editApiKey.error = getString(R.string.server_key_required)
            editApiKey.requestFocus()
            return
        }
        if (previous == prefs && previous.permitsLocalRequest(prefs)) return finish()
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

        submitted = prefs
        btnApply.isEnabled = false
        editTemperature.setText(prefs.temperature.toString())
        showStatus(getString(R.string.pp_validating), R.color.settings_secondary)

        val store = preferenceStore
        val queue = ServiceLocator.transcriptionQueue
        val save = enqueueSettingsWrite {
            val previous = store.loadPostProcessing()
            if (previous.provider != prefs.provider || previous.resolvedEndpoint() != prefs.resolvedEndpoint()) {
                queue.clearPostProcessingContext()
            }
            // The switches have their own ordered writes. Apply must not replay old toggle values.
            store.savePostProcessing(prefs.copy(
                enabled = previous.enabled,
                terminalVisible = previous.terminalVisible,
                contextEnabled = previous.contextEnabled
            ))
        }
        scope.launch {
            if (save.await().isFailure) {
                showSaveFailure()
                btnApply.isEnabled = true
                return@launch
            }

            if (prefs.apiKey.isBlank()) {
                invalidateStaleResult()
                if (txtStatus.isVisible) showStatus(saved, R.color.settings_success)
                btnApply.isEnabled = true
                return@launch
            }

            val result = postProcessingClient.validateCredentials(prefs)

            btnApply.isEnabled = true
            // A response for the last submitted form must not validate newer edits.
            invalidateStaleResult()
            if (!txtStatus.isVisible) return@launch
            result.onSuccess { msg ->
                showStatus("$saved $msg", R.color.settings_success)
            }.onFailure { error ->
                showStatus("$saved " + getString(R.string.status_error, error.message), R.color.settings_error)
            }
        }
    }

    private fun showStatus(message: String, @ColorRes color: Int) {
        txtStatus.text = message
        txtStatus.setTextColor(getColor(color))
        txtStatus.visibility = View.VISIBLE
        // The status sits below the Apply button, at the very end of a long form; without this
        // a multi-line error is cut off at the screen edge and the user never sees the reason.
        if (btnApply.top <= scrollView.scrollY + scrollView.height) {
            scrollView.post { scrollView.smoothScrollTo(0, scrollView.getChildAt(0).height) }
        }
    }
}
