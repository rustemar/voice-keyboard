package com.tyraen.voicekeyboard.local

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.text.BidiFormatter
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.lifecycle.Lifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.tyraen.voicekeyboard.core.config.isKeyboardEnabled
import com.tyraen.voicekeyboard.core.config.isKeyboardSelected
import com.tyraen.voicekeyboard.BuildConfig
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.app.ServiceLocator
import com.tyraen.voicekeyboard.core.locale.InterfaceLanguageManager
import com.tyraen.voicekeyboard.core.locale.LocalLanguageNames
import com.tyraen.voicekeyboard.core.ui.LinkOpener
import com.tyraen.voicekeyboard.core.ui.useReadableActionLabel
import com.tyraen.voicekeyboard.feature.audio.MicrophoneGate
import com.tyraen.voicekeyboard.feature.audio.PcmUploadSource
import com.tyraen.voicekeyboard.feature.setup.EXTRA_QUICK_START
import com.tyraen.voicekeyboard.feature.setup.MicPermission
import com.tyraen.voicekeyboard.feature.postprocessing.localEditingLabel
import kotlinx.coroutines.flow.catch
import com.tyraen.voicekeyboard.feature.setup.MicrophonePermissionActivity
import com.tyraen.voicekeyboard.feature.setup.RESULT_OTHER_OPTIONS
import com.tyraen.voicekeyboard.feature.setup.RESULT_QUICK_DONE
import com.tyraen.voicekeyboard.feature.setup.RESULT_SETUP_LATER
import com.tyraen.voicekeyboard.feature.setup.SettingsHeader
import com.tyraen.voicekeyboard.feature.setup.SettingsMode
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Companion.TINY_AUTO
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Language
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Shortcut
import com.tyraen.voicekeyboard.local.LocalModels.Model
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class LocalSetupActivity : AppCompatActivity() {
    private val app get() = application as LocalPreviewApp
    private val ime get() = getSystemService(InputMethodManager::class.java)
    private val scope = MainScope()
    private lateinit var header: SettingsHeader
    private lateinit var wizard: LinearLayout
    private lateinit var actions: LinearLayout
    private var guide: LocalGuide? = null
    private var pickingLanguage = false
    private val simple by lazy { !SettingsMode.advanced(this) }
    private var quick: QuickStart? = null
    private val testOnly get() = quick != null || intent.getBooleanExtra("simple_test", false)
    private var expanded = false
    private var pendingModels = emptyList<Model>()
    private var pendingDetection = false
    private var committing = false
    private var micDisclosed = false
    private lateinit var catalogue: LinearLayout
    private lateinit var mic: MaterialButton
    private lateinit var switchKeyboard: MaterialButton
    private lateinit var enable: MaterialButton
    private lateinit var scroll: ScrollView
    private lateinit var home: LinearLayout
    private lateinit var summary: LinearLayout
    private lateinit var library: LinearLayout
    private lateinit var setup: LinearLayout
    private lateinit var browse: MaterialButton
    private lateinit var languageTab: RadioButton
    private lateinit var installedTab: RadioButton
    private var lookingAt = ""
    private var installedOnly = false
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            when {
                operation != null -> operation?.cancel()
                guide != null -> goTo(guide?.previous())
                else -> showHome()
            }
        }
    }
    private lateinit var compare: MaterialButton
    private lateinit var checkAll: MaterialButton
    private lateinit var speedHelp: TextView
    private var testing = false
    private val speedProblems = mutableMapOf<Model, Int>()
    private val transferProblems = mutableMapOf<Model, String>()
    private val comparison by lazy { ModelComparison(this, scope) }
    private lateinit var intro: TextView
    private lateinit var trialHint: TextView
    private lateinit var serverHint: TextView
    private lateinit var stats: TextView
    private lateinit var bar: ProgressBar
    private lateinit var downloadStatus: TextView
    private lateinit var editor: EditText
    private var operation: Job? = null
    private var pendingImport: String? = null
    private var importRevision = -1L
    private var restoringImport = false
    internal var onDetectorImport: ((Uri) -> Unit)? = null
    private val statsObserver = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        // The keyboard can change the destination without pausing this activity.
        if (key == "localEnabled") {
            refreshSetup()
            if (guide == null && operation == null) {
                render()
                scroll.scrollTo(0, 0)
            }
        } else {
            showStats()
            if (key == "choiceRevision") summary.post {
                if (!isDestroyed && guide == null && operation == null) render()
            }
        }
    }
    private val picker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val detector = pendingImport == TinyCatalog.detector.id
        val model = LocalModels.all.find { it.id == pendingImport }
        pendingImport = null
        val uri = result.data?.data
        if (result.resultCode == RESULT_OK && uri != null) {
            if (detector && restoringImport) transfer(TinyCatalog.detector, uri, importRevision, restoring = true)
            else if (detector) onDetectorImport?.invoke(uri)
            else if (model != null) transfer(model, uri, importRevision, restoringImport)
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(InterfaceLanguageManager.applyTo(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingImport = savedInstanceState?.getString("import")
        importRevision = savedInstanceState?.getLong("importRevision", -1L) ?: -1L
        restoringImport = savedInstanceState?.getBoolean("restoringImport") == true
        lookingAt = savedInstanceState?.getString("code") ?: app.preferredLanguage()
        installedOnly = savedInstanceState?.getBoolean("installed") ?: false
        expanded = savedInstanceState?.getBoolean("expanded") == true
        if (intent.getBooleanExtra(EXTRA_QUICK_START, false)) {
            quick = QuickStart(savedInstanceState?.getLong("quickRevision") ?: selectionRevision())
        }
        val trying = quick != null && savedInstanceState?.getBoolean("quickEditor") == true
        if (trying) setResult(RESULT_OK)
        if (intent.getBooleanExtra("wizard", false) && !trying) {
            guide = LocalGuide.initial(lookingAt, preferredFor(lookingAt), savedInstanceState?.getString("candidate"),
                savedInstanceState?.getBoolean("access") == true)
            pickingLanguage = savedInstanceState?.getBoolean("pickingLanguage")
                ?: intent.getBooleanExtra("pick_language", false)
        }
        val side = resources.getDimensionPixelSize(R.dimen.settings_side)
        val screen = column().apply { setPadding(side, dp(12), side, dp(16)) }
        scroll = ScrollView(this).apply {
            id = R.id.setupScroll
            isFillViewport = quick != null
            if (quick != null) screen.gravity = Gravity.CENTER_VERTICAL
            addView(screen)
        }
        actions = column().apply { setPadding(side, 0, side, dp(12)) }
        header = SettingsHeader(this)
        val root = column()
        root.addView(header, LinearLayout.LayoutParams(-1, -2))
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(actions, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
        wizard = column().also { screen.addView(it) }
        onBackPressedDispatcher.addCallback(this, back)
        home = column().also { screen.addView(it) }
        intro = home.label("", 14).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        summary = column().also { home.addView(it) }
        setup = column().also { home.addView(it) }
        if (!testOnly) setup.section(R.string.guide_try)
        mic = setup.button(getString(R.string.local_mic), action = ::requestMic)
        enable = setup.button(getString(R.string.local_enable), action = ::enableKeyboard)
        switchKeyboard = setup.button(getString(R.string.local_switch), secondary = true, action = ::selectKeyboard)
        trialHint = setup.label(getString(if (quick != null) R.string.quick_try else R.string.local_try))
        stats = setup.label("", 14, bold = true).apply { visibility = View.GONE }
        editor = EditText(this).apply {
            privateImeOptions = SettingsMode.QUICK_EDITOR
            hint = getString(R.string.local_editor)
            minLines = 3
            maxLines = 8
            gravity = Gravity.TOP or Gravity.START
            isSaveEnabled = false
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = surface()
        }
        setup.addView(editor)
        if (!testOnly) {
            home.button(getString(R.string.local_license), secondary = true) { showLicenses() }
            home.label(BuildConfig.VERSION_NAME, 13).apply {
                gravity = Gravity.CENTER
                setTextColor(getColor(R.color.status_text))
            }
        }

        library = column().also { screen.addView(it) }
        serverHint = library.label(getString(R.string.wizard_remote), 14, true)
        val filters = RadioGroup(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = surface()
        }
        library.addView(filters, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        languageTab = filters.addFilter(false).apply { setText(R.string.local_by_language) }
        installedTab = filters.addFilter(true)
        browse = library.button("", secondary = true) { chooseLanguage() }
        checkAll = library.button("", secondary = true) {
            if (testing) operation?.cancel()
            else startOperation { checkSpeed(currentModels()) }
        }
        compare = library.button(getString(R.string.local_compare)) {
            val target = lookingAt.takeUnless { installedOnly }
            val installed = LanguagePlan.comparisonModels(installedModels(), target)
            when {
                installed.size < 2 -> toast(R.string.local_compare_min)
                !micDisclosed || !MicPermission.isGranted(this) -> requestMic()
                else -> comparison.choose(installed, target)
            }
        }
        catalogue = column().also { library.addView(it) }
        speedHelp = library.label(getString(R.string.local_speed_help), 14)
        library.label(getString(R.string.local_source), 14)
        val restore = guide == null && savedInstanceState?.getBoolean("library") == true
        library.visibility = if (restore) View.VISIBLE else View.GONE
        home.visibility = if (restore || guide != null) View.GONE else View.VISIBLE
        wizard.visibility = if (guide != null) View.VISIBLE else View.GONE
        actions.visibility = wizard.visibility
        if (guide == null && testOnly) showTrialActions()
        back.isEnabled = restore || guide != null
        app.options.registerOnSharedPreferenceChangeListener(statsObserver)
        scope.launch { app.liveProgress.collect { showStats() } }
        scope.launch {
            ServiceLocator.preferenceStore.postProcessingSettings
                .catch { if (it !is java.io.IOException) throw it }
                .collect {
                    textSettingsReady = true
                    textRoute = it.localEditingLabel(this@LocalSetupActivity)
                    wizardRoute?.text = accessHint()
                    refreshSetup()
                }
        }
        scope.launch { LocalModels.cleanInterruptedImports(app) }
        if (guide == null && !testOnly) scope.launch {
            ServiceLocator.parkedRecordingStore.recordings.collect { recordings ->
                val needed = LocalModels.pendingModels(recordings)
                val needsDetection = LocalModels.needsDetector(recordings)
                if (needed != pendingModels || needsDetection != pendingDetection) {
                    pendingModels = needed
                    pendingDetection = needsDetection
                    if (library.visibility == View.VISIBLE && operation == null) render()
                }
            }
        }
        render()
        val pickerState = savedStateRegistry.consumeRestoredStateForKey(DETECTION_PICKER)
        val route = pickerState?.takeIf { app.localEnabled && it.getLong("revision") == app.choiceRevision }
            ?.let { app.selectedRoute() }
        if (route != null) {
            val first = Language(route.model, route.language)
            configureDetection(first, TinyLanguages.alternatives(installedModels(), first), pickerState)
        } else if (pickingLanguage) pickDictationLanguage()
        if (testOnly && quick == null && savedInstanceState == null) {
            editor.post {
                if (!isFinishing && editor.isShown && app.localEnabled && MicPermission.isGranted(this) &&
                    isKeyboardSelected() && editor.requestFocus()) ime.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
            }
        }
    }

    private fun preferredFor(code: String): Model? {
        val selected = LocalModels.selected(this)
        // Whisper Auto keeps the previous language for browsing, not as its own shortcut.
        val preferred = app.remembered(code) ?: selected?.takeIf {
            code == LanguagePlan.activeCode(it, app.preferredLanguage(), app.language(it)) && LocalModels.installed(this, it)
        }
        return if (simple) QuickStartModel.suggest(this, code, preferred, selected)
            else preferred
    }

    /** A language change on an already configured phone needs no new setup or repeated consent. */
    private fun pickDictationLanguage() {
        val active = LocalModels.selected(this)?.takeIf { app.localEnabled && LocalModels.installed(this, it) }
            ?: return finish()
        val current = LanguagePlan.activeCode(active, app.preferredLanguage(), app.language(active))
        val automatic = active.takeIf { it.engine == Engine.WHISPER } ?: app.remembered("auto")
        val codes = if (automatic != null) listOf("auto") + LanguagePlan.codes else LanguagePlan.codes
        val revision = app.choiceRevision
        val route = app.selectedRoute() ?: return finish()
        val alternatives = if (active.engine == Engine.TINY)
            TinyLanguages.alternatives(installedModels(), Language(active.id, current)) else emptyList()
        val auto = route.candidates.isNotEmpty()
        val options = if (alternatives.isEmpty()) codes else listOf(TINY_AUTO) + codes
        languageDialog(options, if (auto) TINY_AUTO else current, onCancel = { finish() }) { code ->
            if (!app.localEnabled || revision != app.choiceRevision || (current == code && !auto)) {
                finish()
                return@languageDialog
            }
            if (code == TINY_AUTO) {
                configureDetection(Language(active.id, current), alternatives)
                return@languageDialog
            }
            val chosen = route.candidates.firstOrNull { it.language == code }?.let(TinyLanguages::model)
            val candidate = if (code == "auto") automatic else app.remembered(code) ?: chosen ?: preferredFor(code)
            if (candidate != null && LocalModels.installed(this, candidate) &&
                (code == "auto" || (micDisclosed && MicPermission.isGranted(this) && isKeyboardEnabled()))) {
                if (app.activate(candidate, code)) setResult(RESULT_OK) else toast(R.string.local_missing)
                finish()
            } else if (code != "auto") {
                goTo(LocalGuide.initial(code, candidate))
            } else {
                toast(R.string.local_missing)
                finish()
            }
        }
    }

    private fun configureDetection(first: Language, alternatives: List<Language>, restored: Bundle? = null) {
        val revision = app.choiceRevision
        fun close() = if (pickingLanguage) finish() else showHome()
        showDetectionPicker(first, alternatives, app.savedCandidates(), revision, restored, ::close) { pairs ->
            if (app.localEnabled && revision == app.choiceRevision) {
                if (pairs.isEmpty()) app.clearDetection()
                else if (!app.useDetection(pairs)) {
                    toast(R.string.local_missing)
                    close()
                    return@showDetectionPicker
                }
                setResult(RESULT_OK)
            }
            close()
        }
    }

    private fun goTo(next: LocalGuide?) {
        if (operation != null || committing) return
        if (next == null) {
            finish()
            return
        }
        pickingLanguage = false
        guide = next
        render()
        scroll.scrollTo(0, 0)
    }

    private fun changeWizardLanguage(current: String) {
        languageDialog(LanguagePlan.codes, current) { code ->
            if (code != current) {
                expanded = false
                goTo(LocalGuide.initial(code, preferredFor(code)))
            }
        }
    }

    private fun wizardScreen(state: LocalGuide, busy: Model?, importing: Boolean) {
        wizard.removeAllViews()
        actions.removeAllViews()
        // A ready keyboard opens the language picker directly. Show setup steps only if needed.
        if (pickingLanguage) {
            header.setTitle(R.string.cd_dictation_language)
            return
        }
        val model = state.candidate
        if (quick != null) {
            header.visibility = if (busy != null || state.access) View.VISIBLE else View.GONE
            if (busy == null) {
                showQuickStart(state, checkNotNull(quick))
                return
            }
        } else showStep(state.step)
        if (busy != null) {
            showProgress(model, importing)
        } else if (state.access) {
            showAccess(state)
        } else {
            showCandidates(state)
        }
    }

    private fun showStep(step: Int) {
        wizard.label(getString(R.string.guide_step, step, 3), 14).apply {
            setPadding(0, dp(6), 0, dp(10))
            setTextColor(getColor(R.color.key_text))
        }
        val steps = LinearLayout(this).also { wizard.addView(it) }
        for (i in 1..3) {
            steps.addView(View(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(3).toFloat()
                    setColor(getColor(if (i <= step) R.color.mic_idle else R.color.divider))
                }
            }, LinearLayout.LayoutParams(0, dp(4), 1f).apply {
                marginEnd = dp(4)
                bottomMargin = dp(14)
            })
        }
    }

    private fun showProgress(model: Model, importing: Boolean) {
        header.setTitle(model.title)
        wizard.label(getString(when {
            testing -> R.string.local_speed_running
            importing -> R.string.local_import
            simple -> R.string.local_download_hint
            else -> R.string.local_source
        }))
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = true
        }
        wizard.addView(bar, LinearLayout.LayoutParams(-1, dp(18)))
        if (!testing) downloadStatus = wizard.label(getString(R.string.local_preparing))
        actions.button(getString(when {
            testing -> R.string.wizard_skip_test
            importing -> android.R.string.cancel
            else -> R.string.local_pause
        })) { operation?.cancel() }
        scroll.scrollTo(0, 0)
    }

    private fun QuickStart.step(state: LocalGuide) = next(
        selectionRevision(), state.access, LocalModels.installed(this@LocalSetupActivity, state.candidate),
        micDisclosed, MicPermission.isGranted(this@LocalSetupActivity), isKeyboardEnabled(), isKeyboardSelected()
    )

    private fun showQuickStart(state: LocalGuide, flow: QuickStart) {
        val step = flow.step(state)
        if (step == QuickStart.Step.CHANGED) {
            // Another settings window or the IME took over. Leave the download available.
            finishLater()
            return
        }
        if (step == QuickStart.Step.OFFER) {
            showOffer(state)
            return
        }
        header.setTitle(R.string.wizard_access)
        val hint = when (step) {
            QuickStart.Step.MIC -> R.string.quick_mic
            QuickStart.Step.ENABLE -> R.string.wizard_keyboard_hint
            QuickStart.Step.SELECT -> R.string.quick_select
            else -> R.string.simple_ready
        }
        wizard.label(getString(hint), 19, true).apply {
            gravity = Gravity.CENTER
            useReadableActionLabel()
        }
        if (step == QuickStart.Step.MIC) {
            showQuickMic(state)
            return
        }
        if (step == QuickStart.Step.ENABLE) {
            wizard.button(getString(R.string.local_enable), action = ::enableKeyboard)
            return
        }
        val select = step == QuickStart.Step.SELECT
        val action = { if (select) selectKeyboard() else finishGuide(state) }
        val label = getString(if (select) R.string.wizard_select else R.string.guide_try)
        val next = wizard.button(label, action = action)
        // The picker can close without onResume. Post until focus and the permission
        // state have caught up, and ignore actions from a screen that was replaced.
        next.post {
            if (!next.isAttachedToWindow || isFinishing || !hasWindowFocus() || committing ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || guide != state) return@post
            if (flow.step(state) != step) render()
            else if (flow.takePrompt(step)) action()
        }
    }

    private fun showQuickMic(state: LocalGuide) {
        if (!micDisclosed) {
            wizard.label(getString(R.string.quick_server_notice)).apply {
                gravity = Gravity.CENTER
                useReadableActionLabel()
            }
        }
        val label = if (MicPermission.isGranted(this)) R.string.mic_disclosure_continue else R.string.local_mic
        wizard.button(getString(label)) {
            if (micDisclosed) requestMic() else acceptQuickNotice(state)
        }
        wizard.link(getString(R.string.local_review_mic)) {
            val details = column().apply {
                setPadding(dp(24), dp(8), dp(24), dp(8))
                link(getString(R.string.mic_disclosure_privacy)) {
                    LinkOpener.open(this@LocalSetupActivity, MicPermission.privacyUrl)
                }
                label(getString(R.string.mic_disclosure_body), 16)
            }
            AlertDialog.Builder(this)
                .setTitle(R.string.mic_disclosure_title)
                .setView(ScrollView(this).apply { addView(details) })
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    // Only the explicit button under the microphone notice acknowledges it.
    // Neither the model download nor an existing Android grant counts as consent.
    private fun acceptQuickNotice(state: LocalGuide) {
        if (committing || guide != state) return
        committing = true
        scope.launch {
            try {
                ServiceLocator.preferenceStore.setMicDisclosureAccepted()
            } catch (_: java.io.IOException) {
                toast(R.string.settings_save_failed)
                return@launch
            } finally {
                committing = false
            }
            micDisclosed = true
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || isFinishing) return@launch
            if (quick?.step(state) == QuickStart.Step.MIC) requestMic() else render()
        }
    }

    private fun showOffer(state: LocalGuide) {
        val model = state.candidate
        val installed = LocalModels.installed(this, model)
        val partial = if (installed) 0L else LocalModels.partialBytes(this, model)
        val title = if (model.engine == Engine.TINY && state.language != "fa")
            model.title.substringBefore(" · ") else model.title
        wizard.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_launcher_foreground)
            background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(getColor(R.color.mic_idle))
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(80), dp(80)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(16)
        })
        wizard.label(getString(R.string.quick_title), 26, true).apply {
            gravity = Gravity.CENTER
            useReadableActionLabel()
            ViewCompat.setAccessibilityHeading(this, true)
        }
        val description = when {
            installed -> title + " · " + getString(R.string.local_available)
            model.engine == Engine.WHISPER -> getString(R.string.wizard_selected, title)
            else -> getString(R.string.quick_recommend, title)
        }
        wizard.label(description, 17).apply {
            gravity = Gravity.CENTER
            useReadableActionLabel()
        }
        if (!installed && model.engine.largeEncoder) {
            wizard.label(getString(R.string.local_large), 14).gravity = Gravity.CENTER
        }
        wizard.link(getString(R.string.local_for_language, languageName(state.language, model))) {
            changeWizardLanguage(state.language)
        }
        showLanguageTip(state)
        if (!installed) wizard.showTransferProblem(model)
        val action = when {
            installed -> getString(R.string.guide_next)
            partial > 0L -> getString(R.string.local_resume, (100 * partial / model.size).toInt())
            else -> getString(R.string.quick_download, megabytes(model))
        }
        wizard.button(action) {
            if (installed) startAccess(state) else transfer(model)
        }.apply {
            minHeight = dp(62)
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(12)
        }
        if (!installed && model in transferProblems) {
            wizard.link(getString(R.string.local_import)) { importFile(model) }
        }
        wizard.link(getString(R.string.quick_options)) {
            setResult(RESULT_OTHER_OPTIONS)
            finish()
        }
    }

    private fun LinearLayout.link(title: String, action: () -> Unit) =
        button(title, action = action).apply {
            backgroundTintList = ColorStateList.valueOf(android.graphics.Color.TRANSPARENT)
            setTextColor(getColor(R.color.settings_accent))
            stateListAnimator = null
            elevation = 0f
        }

    private fun startAccess(state: LocalGuide) {
        quick?.start()
        guide = state.copy(access = true)
        scroll.scrollTo(0, 0)
        if (operation == null) render()
    }

    private fun languageTip(code: String) = LanguageTip.find(code, QuickStartModel.device(this),
        installed = { LocalModels.installed(this, it) }, partialBytes = { LocalModels.partialBytes(this, it) })

    private fun tipText(tip: LanguageTip) =
        getString(tip.message, BidiFormatter.getInstance().unicodeWrap(tip.model.title))

    /** Switching the draft is reversible. Only the normal confirmation starts a download. */
    private fun showLanguageTip(state: LocalGuide) {
        if (state.candidate.engine == Engine.WHISPER) return
        val tip = languageTip(state.language) ?: return
        wizard.label(tipText(tip), 14)
        val other = if (state.candidate != tip.model) tip.model else preferredFor(state.language) ?: return
        if (other == state.candidate || other.engine == Engine.WHISPER) return
        val size = if (LocalModels.installed(this, other)) getString(R.string.local_available)
            else getString(R.string.local_size, megabytes(other))
        val title = BidiFormatter.getInstance().unicodeWrap(other.title)
        wizard.link(getString(R.string.local_use) + " · $title · $size") {
            goTo(state.copy(candidate = other))
        }
    }

    private fun showCandidates(state: LocalGuide) {
        header.setTitle(if (simple) R.string.guide_device else R.string.wizard_model)
        wizard.button(getString(R.string.local_for_language, languageName(state.language, state.candidate)),
            secondary = true) { changeWizardLanguage(state.language) }
        val model = state.candidate
        val installed = LocalModels.installed(this, model)
        if (simple && !expanded) {
            val card = wizard.card(false)
            if (installed) card.label(getString(R.string.local_available), 14)
            else if (model.engine != Engine.WHISPER) card.label(getString(R.string.local_suggest), 14)
            card.label(if (installed) model.title else model.title + " · " +
                getString(R.string.local_size, megabytes(model)), 19, true)
            if (model.engine == Engine.GIGA) card.label(description(model))
            if (model.engine.largeEncoder)
                card.label(getString(R.string.local_large), 14)
            showLanguageTip(state)
        } else showModelChoices(state)
        if (!installed) {
            wizard.showTransferProblem(model)
            wizard.label(getString(if (simple) R.string.local_download_hint else R.string.local_source), 14)
            if (!simple || model in transferProblems) {
                wizard.button(getString(R.string.local_import), secondary = true) { importFile(model) }
            }
            val count = LanguagePlan.choices(state.language).size - 1
            if (count > 0 && simple && !expanded && model in transferProblems) {
                wizard.button(getString(R.string.wizard_more, count), secondary = true) {
                    expanded = true
                    render()
                    scroll.scrollTo(0, 0)
                }
            }
        }
        wizard.button(getString(R.string.guide_later), secondary = true) { finishLater() }
        if (!simple) actions.label(getString(R.string.wizard_selected, model.title), 14, true)
        val partial = if (!installed) LocalModels.partialBytes(this, model) else 0L
        val title = when {
            installed -> getString(R.string.guide_next)
            partial > 0L -> getString(R.string.local_resume, (100 * partial / model.size).toInt())
            else -> getString(R.string.wizard_download, megabytes(model))
        }
        actions.button(title) {
            if (LocalModels.installed(this, model)) startAccess(state)
            else confirmDownload(model)
        }
    }

    private fun showModelChoices(state: LocalGuide) {
        val choices = LanguagePlan.choices(state.language)
        val model = state.candidate
        val tip = languageTip(state.language)
        if (tip != null) wizard.label(tipText(tip), 14)
        val main = (choices.takeWhile { it.engine != Engine.WHISPER }.take(2) +
            listOfNotNull(tip?.model, model)).distinct()
        val visible = if (expanded) choices else main
        for (entry in visible) {
            val chosen = entry == model
            val installed = LocalModels.installed(this, entry)
            val card = wizard.card(chosen)
            val info = if (installed) getString(R.string.local_available)
                else getString(R.string.local_size, megabytes(entry))
            val title = entry.title + " · " + info
            val radio = RadioButton(this).apply {
                text = title
                textSize = 16f
                setTypeface(null, Typeface.BOLD)
                setTextColor(getColor(R.color.text_primary))
                isChecked = chosen
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            card.addView(radio, LinearLayout.LayoutParams(-1, -2))
            val lines = mutableListOf<String>()
            if (entry == choices.first()) lines.add(getString(R.string.local_suggest))
            lines.add(description(entry))
            if (entry.engine.largeEncoder) {
                lines.add(getString(R.string.local_large))
            }
            if (installed && !simple) SpeechBenchmark.saved(this, entry)?.let {
                lines.add(getString(R.string.wizard_speed, it.speed))
            }
            card.label(lines.joinToString("\n"), 14).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            card.contentDescription = (listOf(title) + lines).joinToString(". ")
            card.isSelected = chosen
            card.isFocusable = true
            // The whole card is a single choice. The decorative radio button is hidden from TalkBack.
            ViewCompat.setAccessibilityDelegate(card, object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = RadioButton::class.java.name
                    info.isCheckable = true
                    info.isChecked = chosen
                }
            })
            card.setOnClickListener {
                if (!chosen) {
                    guide = state.copy(candidate = entry)
                    render()
                }
            }
        }
        if (visible.size < choices.size) {
            wizard.button(getString(R.string.wizard_more, choices.size - visible.size), secondary = true) {
                expanded = true
                render()
            }
        }
    }

    private fun requestMic() {
        // An Android grant from a previous installation does not imply acceptance of the disclosure.
        startActivity(Intent(this, MicrophonePermissionActivity::class.java))
    }

    private fun micAction() = getString(if (MicPermission.isGranted(this))
        R.string.local_review_mic else R.string.local_mic)

    private fun enableKeyboard() {
        try {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        } catch (_: RuntimeException) {
            toast(R.string.local_problem)
        }
    }

    private fun selectKeyboard() {
        try {
            ime.showInputMethodPicker()
        } catch (_: RuntimeException) {
            toast(R.string.quick_select)
        }
    }

    private fun finishLater() {
        if (operation != null || committing) return
        // Return to all settings without applying the draft or changing the dictation mode.
        setResult(RESULT_SETUP_LATER)
        finish()
    }

    private fun showAccess(state: LocalGuide) {
        val model = state.candidate
        val granted = MicPermission.isGranted(this)
        val enabled = isKeyboardEnabled()
        val installed = LocalModels.installed(this, model)
        val ready = state.canFinish(installed, granted, enabled, micDisclosed)
        header.setTitle(if (ready && app.localEnabled) R.string.simple_ready else R.string.wizard_access)
        val card = wizard.card(true)
        card.label(model.title, 19, true)
        card.label(if (model.engine == Engine.TINY || simple)
            getString(R.string.local_current_language, languageName(state.language, model)) else description(model))
        if (!simple) SpeechBenchmark.saved(this, model)?.let {
            card.label(getString(R.string.wizard_speed, it.speed), 14)
        }
        wizardRoute = wizard.label(accessHint(), 14)
        if (granted && micDisclosed) wizard.label("✓  " + getString(R.string.local_mic_ok), 16, true)
        else wizard.button(micAction(), action = ::requestMic)
        if (enabled) {
            wizard.label("✓  " + getString(R.string.local_enabled), 16, true)
            if (isKeyboardSelected()) wizard.label("✓  " + getString(R.string.wizard_keyboard_selected))
            else wizard.button(getString(R.string.wizard_select), secondary = true, action = ::selectKeyboard)
        } else {
            wizard.label(getString(R.string.wizard_keyboard_hint), 14)
            wizard.button(getString(R.string.local_enable), action = ::enableKeyboard)
        }
        if (!installed) wizard.button(getString(R.string.local_missing_model)) { goTo(state.previous()) }
        if (!simple) wizard.label(getString(R.string.wizard_finish_hint), 14)
        if (!ready) wizard.button(getString(R.string.guide_later), secondary = true) { finishLater() }
        val finishLabel = if (simple) R.string.simple_switch_phone else R.string.guide_finish
        actions.button(getString(finishLabel)) { finishGuide(state) }.apply {
            isEnabled = ready && !committing
        }
    }

    private fun finishGuide(state: LocalGuide) {
        if (committing || operation != null || state != guide) return
        if (!state.canFinish(LocalModels.installed(this, state.candidate),
                MicPermission.isGranted(this), isKeyboardEnabled(), micDisclosed)) {
            render()
            return
        }
        committing = true
        scope.launch {
            try {
                micDisclosed = ServiceLocator.preferenceStore.isMicDisclosureAccepted()
                if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || isFinishing) return@launch
                if (!micDisclosed || !MicPermission.isGranted(this@LocalSetupActivity) || !isKeyboardEnabled()) return@launch
                // Never overwrite an intervening route/language change or open a different IME.
                if (quick?.let { it.step(state) != QuickStart.Step.READY } == true) return@launch
                if (!app.activate(state.candidate, state.language)) {
                    toast(R.string.local_missing)
                    return@launch
                }
                setResult(RESULT_OK)
                if (quick != null) {
                    SettingsMode.markSeen(this@LocalSetupActivity)
                    guide = null
                    wizard.visibility = View.GONE
                    showTrialActions()
                    showHome()
                    editor.post {
                        if (!isFinishing && editor.isShown && isKeyboardSelected() && app.localEnabled &&
                            editor.requestFocus()) ime.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
                    }
                    return@launch
                }
                app.localEnabled = true
                toast(R.string.guide_complete)
                finish()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                toast(R.string.local_io)
            } finally {
                committing = false
                if (!isFinishing && !isDestroyed) render()
            }
        }
    }

    private fun LinearLayout.option(title: Int, checked: Boolean, changed: (Boolean) -> Unit) {
        addView(MaterialSwitch(context).apply {
            setText(title)
            textSize = 16f
            setTextColor(getColor(R.color.text_primary))
            minHeight = dp(48)
            isChecked = checked
            setOnCheckedChangeListener { _, enabled -> changed(enabled) }
        }, LinearLayout.LayoutParams(-1, -2))
    }

    /** Keep Done outside the scroll view so the user can skip the trial with the IME open. */
    private fun showTrialActions() {
        actions.removeAllViews()
        actions.visibility = View.VISIBLE
        actions.button(getString(R.string.cd_action_done)) {
            if (isFinishing || guide != null || committing) return@button
            if (MicrophoneGate.shared.isBusy || ServiceLocator.transcriptionQueue.hasPendingLocalDictation) {
                toast(R.string.quick_busy)
                return@button
            }
            if (quick != null) setResult(RESULT_QUICK_DONE)
            finish()
        }
        // A landscape IME can leave less height than the fixed header and footer combined.
        val root = actions.parent as LinearLayout
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            // Changing the direction during layout would request a second pass in the same frame.
            root.post { layoutTrial(root) }
        }
        root.post { layoutTrial(root) }
    }

    private fun layoutTrial(root: LinearLayout) {
        if (!root.isAttachedToWindow || isFinishing) return
        val compact = root.height < dp(220)
        val width = if (compact) minOf(dp(164), root.width / 3) else LinearLayout.LayoutParams.MATCH_PARENT
        if (actions.layoutParams.width == width) return
        root.orientation = if (compact) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        header.visibility = if (compact) View.GONE else View.VISIBLE
        scroll.layoutParams = if (compact) LinearLayout.LayoutParams(0, -1, 1f)
            else LinearLayout.LayoutParams(-1, 0, 1f)
        actions.gravity = Gravity.CENTER_VERTICAL
        val side = resources.getDimensionPixelSize(R.dimen.settings_side)
        actions.setPadding(if (compact) 0 else side, 0, side, if (compact) 0 else dp(12))
        actions.layoutParams = LinearLayout.LayoutParams(width, if (compact) -1 else -2)
        if (compact && editor.hasFocus()) editor.post {
            editor.bringPointIntoView(editor.selectionStart.coerceAtLeast(0))
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // The system IME picker can disappear without resuming the activity.
        if (hasFocus && guide?.access == true && operation == null && !committing && !isFinishing) render()
        if (hasFocus && testOnly && !isFinishing) refreshSetup()
    }

    override fun onResume() {
        super.onResume()
        refreshSetup()
        if (operation == null) render()
        if (!micDisclosed) scope.launch {
            try {
                if (ServiceLocator.preferenceStore.isMicDisclosureAccepted() && !isFinishing) {
                    micDisclosed = true
                    refreshSetup()
                    if (guide?.access == true && operation == null) render()
                }
            } catch (e: java.io.IOException) {
                toast(R.string.local_io)
            }
        }
    }

    private var textRoute: String? = null
    private var textSettingsReady = false
    private var wizardRoute: TextView? = null
    private fun accessHint() = listOfNotNull(getString(R.string.wizard_local), textRoute).joinToString("\n")

    private fun refreshSetup() {
        val local = app.localEnabled
        intro.text = when {
            !local -> getString(if (testOnly) R.string.guide_remote else R.string.wizard_remote)
            app.selectedRoute() == null -> getString(R.string.local_missing_model)
            !textSettingsReady -> ""
            else -> textRoute ?: getString(R.string.mode_local_hint)
        }
        serverHint.visibility = if (local) View.GONE else View.VISIBLE
        val granted = micDisclosed && MicPermission.isGranted(this)
        val enabled = isKeyboardEnabled()
        if (quick != null && guide == null) {
            val ready = local && granted && enabled && isKeyboardSelected() && app.selectedRoute() != null
            header.setTitle(if (ready) R.string.guide_complete else R.string.guide_try)
            trialHint.visibility = if (ready) View.VISIBLE else View.GONE
        }
        mic.text = micAction()
        mic.visibility = if (enabled && !granted) View.VISIBLE else View.GONE
        if (testOnly) switchKeyboard.setText(R.string.wizard_select)
        switchKeyboard.visibility = if (enabled && (!testOnly || !isKeyboardSelected())) View.VISIBLE else View.GONE
        enable.visibility = if (enabled) View.GONE else View.VISIBLE
        showStats()
    }

    private fun installedModels() = LocalModels.all.filter { LocalModels.installed(this, it) }

    private fun currentModels() = LanguagePlan.current(installedModels())

    private fun languageName(code: String, model: Model? = null) = if (code == "auto") getString(R.string.local_auto)
        else LocalLanguageNames.display(this, code, model?.engine == Engine.TINY)

    private fun languageDialog(
        codes: List<String>, current: String, title: Int = R.string.cd_dictation_language,
        showAvailability: Boolean = false, model: Model? = null, shortcuts: Map<String, Shortcut> = emptyMap(),
        onCancel: (() -> Unit)? = null, pick: (String) -> Unit
    ) {
        val installed = installedModels()
        val available = if (showAvailability) installed.flatMap(LanguagePlan::languages).toSet() else emptySet()
        val system = app.systemLanguage()
        val suggested = listOfNotNull(current, LocalLanguageNames.otherScript(current), TINY_AUTO) +
            app.selectedRoute()?.candidates.orEmpty().map { it.language } + listOfNotNull(system,
            system?.let(LocalLanguageNames::otherScript)) + app.shortcuts().map { it.code } +
            listOf(app.preferredLanguage(), "en") + installed.filter { it.engine == Engine.TINY }.flatMap(LanguagePlan::languages)
        // Only TinyASR actually selects a script. Other engines accept a base language or detect it.
        showLanguagePicker(title, codes, current, suggested.filterNot { it == "auto" && it != current }, onCancel, explicitScript = { code ->
            when {
                code == TINY_AUTO || code == "auto" -> false
                code in shortcuts -> shortcuts.getValue(code).explicitScript
                model != null -> model.engine == Engine.TINY
                '-' in code -> true
                simple -> preferredFor(code)?.engine == Engine.TINY
                else -> false
            }
        }, detail = { code ->
            when {
                code == TINY_AUTO -> app.selectedRoute()?.candidates?.takeIf { it.isNotEmpty() }?.let {
                    TinyLanguages.summary(it) + " · " + getString(R.string.tiny_edit)
                } ?: if ("auto" in codes) "TinyASR" else null
                code == "auto" -> "Whisper"
                code in shortcuts && !shortcuts.getValue(code).explicitScript -> shortcuts.getValue(code).title
                code in available -> getString(R.string.local_available)
                else -> null
            }
        }, pick = pick)
    }

    private fun showHome() {
        if (operation != null) return
        back.isEnabled = false
        home.visibility = View.VISIBLE
        library.visibility = View.GONE
        lookingAt = app.preferredLanguage()
        installedOnly = false
        refreshSetup()
        render()
        scroll.scrollTo(0, 0)
    }

    private fun openLibrary(code: String, installed: Boolean = false) {
        if (editor.hasFocus()) {
            ime.hideSoftInputFromWindow(editor.windowToken, 0)
            editor.clearFocus()
        }
        lookingAt = code
        installedOnly = installed
        home.visibility = View.GONE
        library.visibility = View.VISIBLE
        back.isEnabled = true
        render()
        scroll.scrollTo(0, 0)
    }

    private fun chooseLanguage() {
        val title = if (library.isShown) R.string.settings_language else R.string.local_add_language
        languageDialog(LanguagePlan.codes, lookingAt, title, showAvailability = true) { openLibrary(it) }
    }

    private fun selectFor(model: Model, code: String, switchToPhone: Boolean = false) {
        if (!switchToPhone && !app.localEnabled) return showHome()
        if (!app.activate(model, code)) {
            toast(R.string.local_missing)
            return
        }
        if (switchToPhone) app.localEnabled = true
        showHome()
    }

    private fun selectInstalled(model: Model, switchToPhone: Boolean = false) {
        if (switchToPhone && app.selectedRoute()?.model == model.id) {
            app.localEnabled = true
            showHome()
            return
        }
        val codes = LanguagePlan.selectableLanguages(model)
        if (codes.size > 1) {
            languageDialog(codes, app.language(model), model = model) { selectFor(model, it, switchToPhone) }
        } else {
            val supported = LanguagePlan.languages(model)
            selectFor(model, lookingAt.takeIf { it in supported } ?: supported.first(), switchToPhone)
        }
    }

    private fun renderHome(model: Model?) {
        summary.removeAllViews()
        val local = app.localEnabled
        val active = model?.takeIf { LocalModels.installed(this, it) }
        val showTest = active != null && local
        if (quick == null) header.setTitle(if (testOnly) R.string.guide_try else R.string.guide_models)
        if (!showTest && editor.hasFocus()) {
            // Keep the text for a return to local mode, but close the editor before more dictation.
            ime.hideSoftInputFromWindow(editor.windowToken, 0)
            editor.clearFocus()
        }
        setup.visibility = if (showTest) View.VISIBLE else View.GONE
        if (testOnly) return
        val code = app.preferredLanguage()
        val installed = installedModels()
        val useTinyPicker = local && active?.engine == Engine.TINY
        val card = summary.card(showTest)
        val choice = active ?: LocalGuide.suggested(code, app.remembered(code), null, installed::contains)
        card.label(getString(when {
            choice !in installed -> R.string.local_first
            !showTest -> R.string.local_available
            else -> R.string.local_active
        }), 14)
        card.label(choice.title, 20, bold = true)
        if (active == null) {
            card.label(description(choice), 14)
            if (choice in installed) {
                card.button(getString(if (local) R.string.local_use else R.string.simple_switch_phone)) {
                    selectFor(choice, code, switchToPhone = !local)
                }
            } else {
                val partial = LocalModels.partialBytes(this, choice)
                val label = if (partial > 0) getString(R.string.local_resume, (100 * partial / choice.size).toInt())
                    else getString(if (local) R.string.local_start else R.string.wizard_download, megabytes(choice))
                card.button(label) {
                    openLibrary(code)
                    confirmDownload(choice)
                }
            }
        } else {
            val candidates = app.selectedRoute()?.candidates.orEmpty()
            val current = if (candidates.isEmpty()) languageName(app.language(active), active)
                else getString(R.string.tiny_auto) + " · " + TinyLanguages.summary(candidates)
            card.label(if (app.language(active) == "auto" && active.engine != Engine.WHISPER) description(active)
                else getString(R.string.local_current_language, current), 15)
            if (!local) {
                card.button(getString(R.string.simple_switch_phone)) { selectInstalled(active, switchToPhone = true) }
            } else if (useTinyPicker) {
                val first = Language(active.id, app.language(active))
                val alternatives = TinyLanguages.alternatives(installed, first)
                val shortcuts = app.shortcuts()
                val codes = TinyLanguages.pickerCodes(active, alternatives, shortcuts)
                if (codes.size > 1) card.button(getString(R.string.local_quick), secondary = true) {
                    val revision = app.choiceRevision
                    languageDialog(codes, if (candidates.isEmpty()) first.language else TINY_AUTO,
                        model = active, shortcuts = shortcuts.associateBy { it.code }) { next ->
                        if (!app.localEnabled || revision != app.choiceRevision) return@languageDialog
                        if (next == TINY_AUTO) {
                            configureDetection(first, alternatives)
                        } else {
                            val pair = candidates.firstOrNull { it.language == next }
                            val pack = app.remembered(next)
                                ?: pair?.let(TinyLanguages::model)
                                ?: active.takeIf { next in TinyCatalog.languages(it) }
                                ?: alternatives.firstOrNull { it.language == next }?.let(TinyLanguages::model)
                            if (pack != null) selectFor(pack, next) else toast(R.string.local_missing)
                        }
                    }
                }
            } else if (LanguagePlan.selectableLanguages(active).size > 1) {
                card.button(getString(R.string.local_manual), secondary = true) { selectInstalled(active) }
            }
            if (useTinyPicker) {
                card.option(R.string.live_draft, app.liveDraft) {
                    if (app.supportsLiveDraft) app.liveDraft = it else render()
                }
                card.label(getString(R.string.live_draft_help), 14)
            } else if (local && active.engine.supportsEarly) {
                card.option(R.string.local_giga_early, app.transcribeWhileRecording) { app.transcribeWhileRecording = it }
                card.label(getString(R.string.local_giga_early_help), 14)
            }
        }

        // Adding a language opens the compatible models, not the current model's language picker.
        summary.button(getString(R.string.wizard_manage), secondary = !showTest) { openLibrary(code) }
            .apply { (layoutParams as LinearLayout.LayoutParams).topMargin = dp(10) }
        if (local && !useTinyPicker && installed.isNotEmpty()) {
            val current = active?.let { LanguagePlan.activeCode(it, code, app.language(it)) }
            val remembered = app.shortcuts().filterNot { it.active || it.code == TINY_AUTO }.associateBy { it.code }
            if (remembered.isNotEmpty()) {
                summary.button(getString(R.string.local_quick), secondary = true) {
                    showLanguagePicker(R.string.local_quick, remembered.keys.toList(), current.orEmpty(),
                        explicitScript = { remembered[it]?.explicitScript == true },
                        detail = { remembered[it]?.title }) { next ->
                        remembered[next]?.let { app.useShortcut(it) }
                        showHome()
                    }
                }
            }
        }
        summary.button(getString(R.string.local_add_language), secondary = true) { chooseLanguage() }
        summary.label(getString(R.string.local_add_language_hint), 14).apply {
            setTextColor(getColor(R.color.status_text))
        }
        if (app.shortcuts().size > 1) {
            summary.label(getString(R.string.typing_voice_language_help), 14)
        }
    }

    private fun megabytes(model: Model) = (model.size / 1e6).roundToInt()

    private fun description(model: Model): String {
        val codes = LanguagePlan.languages(model)
        return when (model.engine) {
            Engine.GIGA -> getString(R.string.local_bilingual)
            Engine.MULTI, Engine.PARAKEET, Engine.NANO -> getString(R.string.local_multilingual, codes.size,
                codes.joinToString(", ") { it.uppercase() })
            Engine.TINY -> getString(if (codes.size == 1) R.string.local_tiny_one else R.string.local_tiny,
                codes.joinToString(", ") { languageName(it, model) })
            Engine.WHISPER -> getString(when (model.id) {
                "base" -> R.string.local_whisper_base
                "small" -> R.string.local_whisper_small
                else -> R.string.local_heavy
            })
        }
    }

    private fun LinearLayout.card(chosen: Boolean) = column().also {
        it.background = surface(chosen)
        it.setPadding(dp(14), dp(10), dp(14), dp(8))
        addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
    }

    private fun showStats() {
        if (testOnly) return
        val progress = app.liveProgress.value
        // Do not feed spoken progress back into a recording. The final timings remain readable.
        stats.importantForAccessibility = if (progress == null) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            else View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val text = when {
            !app.localEnabled -> ""
            progress == null -> lastResult()
            progress == 0 -> getString(R.string.local_giga_starting)
            else -> getString(R.string.local_giga_progress, progress.toDouble() / PcmUploadSource.SAMPLE_RATE)
        }
        if (stats.text.toString() != text) stats.text = text
        stats.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun lastResult(): String {
        val prefs = app.options
        val result = prefs.getString("result", null)
        if (result != "done" && result != "empty") return ""
        val model = prefs.getString("lastModel", "")
        val duration = prefs.getLong("recording", 0) / 1000.0
        val latency = prefs.getLong("stopLatency", -1)
        if (latency < 0 || LocalModels.all.none { it.engine.supportsEarly && it.title == model }) {
            return if (result == "empty") getString(R.string.local_empty)
            else getString(R.string.local_time, model, duration, prefs.getLong("inference", 0) / 1000.0)
        }
        val ready = prefs.getInt("readySamples", 0)
        return buildString {
            appendLine(getString(R.string.local_giga_recording, model, duration))
            if (ready > 0) {
                appendLine(getString(R.string.local_giga_ready, ready.toDouble() / PcmUploadSource.SAMPLE_RATE))
            } else if (!prefs.getBoolean("earlyEnabled", false)) {
                appendLine(getString(R.string.local_giga_after))
            }
            append(getString(R.string.local_giga_wait, latency / 1000.0))
            if (result == "empty") append('\n').append(getString(R.string.local_empty))
        }
    }

    private fun render(active: Model? = null, importing: Boolean = false) {
        guide?.let {
            wizardScreen(it, active, importing)
            return
        }
        catalogue.removeAllViews()
        val selected = LocalModels.selected(this)
        if (library.visibility != View.VISIBLE) {
            renderHome(selected)
            return
        }
        header.setTitle(R.string.wizard_manage)
        val local = app.localEnabled
        val downloaded = installedModels()
        val choices = LanguagePlan.choices(lookingAt)
        val saved = LocalModels.all.filter { it in downloaded || LocalModels.partialBytes(this, it) > 0 }
        val detector = TinyCatalog.detector
        val installedDetector = LocalModels.installed(this, detector)
        val partialDetector = LocalModels.partialBytes(this, detector)
        val hasDetector = installedDetector || partialDetector > 0
        val recent = LanguagePlan.current(downloaded)
        // Show missing dependencies in either tab, outside the counts and recommendations.
        val missing = pendingModels.filterNot { it in downloaded }
        val ordinary = if (installedOnly) saved.sortedBy { it != selected } else choices
        // The recording can disappear while Android's document picker is open.
        val entries = LanguagePlan.current((ordinary + missing + listOfNotNull(active)).distinct() - detector)
        speedHelp.visibility = if (entries.any(SpeechBenchmark::supports)) View.VISIBLE else View.GONE
        languageTab.isEnabled = active == null
        installedTab.isEnabled = active == null
        val downloads = if (saved.size == downloaded.size && partialDetector == 0L)
            R.string.local_downloaded else R.string.local_downloads
        installedTab.text = getString(downloads, saved.size + if (hasDetector) 1 else 0)
        (if (installedOnly) installedTab else languageTab).isChecked = true
        browse.isEnabled = active == null
        browse.visibility = if (installedOnly) View.GONE else View.VISIBLE
        browse.text = getString(R.string.local_for_language, languageName(lookingAt))
        compare.isEnabled = active == null
        val comparable = if (installedOnly) recent else choices.filter { it in downloaded }
        compare.visibility = if (comparable.size > 1) View.VISIBLE else View.GONE
        val testable = recent.count(SpeechBenchmark::supports)
        checkAll.visibility = if (installedOnly && testable > 1) View.VISIBLE else View.GONE
        checkAll.isEnabled = active == null || testing
        checkAll.text = if (testing) getString(R.string.local_speed_stop, active?.title)
            else getString(R.string.wizard_modern_speed, testable)
        if (active == detector || (pendingDetection && !installedDetector)) {
            val card = catalogue.card(false)
            card.label(detector.name + " · " + getString(R.string.local_size, megabytes(detector)), bold = true)
            card.label(getString(R.string.local_missing), 14)
            if (active == detector) {
                bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
                card.addView(bar, LinearLayout.LayoutParams(-1, dp(18)))
                downloadStatus = card.label(getString(R.string.local_preparing), 14)
                card.button(getString(android.R.string.cancel)) { operation?.cancel() }
            } else {
                card.showTransferProblem(detector)
                card.button(getString(R.string.local_download)) {
                    transfer(detector, restoring = true)
                }.isEnabled = active == null
                card.button(getString(R.string.local_import), secondary = true) {
                    pick(detector, restoring = true)
                }.isEnabled = active == null
            }
        } else if (installedOnly && hasDetector) {
            val card = catalogue.card(false)
            card.label(detector.name + " · " + getString(R.string.tiny_detect), bold = true)
            card.label(if (installedDetector) getString(R.string.local_size, megabytes(detector))
                else getString(R.string.local_percent, (100 * partialDetector / detector.size).toInt(), megabytes(detector)))
            card.button(getString(R.string.local_remove), secondary = true) {
                AlertDialog.Builder(this).setMessage(getString(R.string.local_confirm, detector.name))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.local_remove) { _, _ ->
                        startOperation {
                            try {
                                LocalModels.delete(app, detector)
                                app.clearMissingDetection()
                            } catch (_: java.io.IOException) {
                                toast(R.string.local_io)
                            }
                        }
                    }.show()
            }.isEnabled = active == null
        }
        if (entries.isEmpty() && !(installedOnly && hasDetector)) {
            catalogue.label(getString(R.string.local_no_models))
            catalogue.button(getString(R.string.local_add_language)) { chooseLanguage() }
        }
        if (!installedOnly) languageTip(lookingAt)?.let { catalogue.label(tipText(it), 14) }
        if (!installedOnly && lookingAt == "en") {
            catalogue.label(getString(R.string.local_english_tip), 14)
        }
        if (!installedOnly && choices.none { it.engine != Engine.WHISPER && "en" in LanguagePlan.languages(it) }) {
            catalogue.button(getString(R.string.local_add_english), secondary = true) {
                openLibrary("en")
            }.isEnabled = active == null
        }
        val firstWhisper = entries.firstOrNull { it.engine == Engine.WHISPER }
        for (model in entries) {
            if (model == firstWhisper) catalogue.section(R.string.local_whisper_section)
            val installed = model in downloaded
            val chosen = local && installed && selected == model &&
                (installedOnly || LanguagePlan.activeCode(model, app.preferredLanguage(), app.language(model)) == lookingAt)
            val partial = LocalModels.partialBytes(this, model)
            val card = catalogue.card(chosen)
            if (!installedOnly && model == choices.first()) card.label(getString(R.string.local_suggest), 13, true)
            val size = getString(R.string.local_size, megabytes(model))
            ViewCompat.setAccessibilityHeading(card.label("${model.title}  ·  $size", 17, bold = true), true)
            if (model in missing) card.label(getString(R.string.local_missing), 14, bold = true)
            card.label(description(model), 14)
            if (model.engine.largeEncoder) {
                card.label(getString(R.string.local_large), 13)
            }
            if (installed && model != active && !local) {
                card.modelButton(model, getString(R.string.simple_switch_phone)) {
                    if (installedOnly) selectInstalled(model, switchToPhone = true)
                    else selectFor(model, lookingAt, switchToPhone = true)
                }.isEnabled = active == null
            }
            if (installed && model != active && SpeechBenchmark.supports(model)) {
                val result = SpeechBenchmark.saved(this, model)
                if (result != null) card.showSpeed(model, result)
                speedProblems[model]?.let { card.label(getString(it), 14) }
                card.modelButton(model, getString(if (result == null) R.string.local_speed else R.string.local_speed_again),
                    secondary = true) {
                    startOperation { checkSpeed(listOf(model)) }
                }.isEnabled = active == null
            }
            if (model == active) {
                if (testing) card.label(getString(R.string.local_speed_running)).apply {
                    accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
                }
                bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 100
                    isIndeterminate = true
                }
                card.addView(bar, LinearLayout.LayoutParams(-1, dp(18)))
                if (!testing) {
                    downloadStatus = card.label(getString(R.string.local_preparing), 14)
                }
                card.modelButton(model, getString(if (importing || testing) android.R.string.cancel else R.string.local_pause)) {
                    operation?.cancel()
                }
                continue
            }
            if (!installed) card.showTransferProblem(model)
            val row = if (installed && !local) card else LinearLayout(this).also { card.addView(it) }
            if (installed && local) {
                row.modelButton(model, getString(if (chosen) R.string.local_ready else R.string.local_use)) {
                    if (installedOnly) selectInstalled(model) else selectFor(model, lookingAt)
                }.isEnabled = active == null && !chosen
            } else if (!installed) {
                val label = if (partial == 0L) getString(if (!local || model in missing) R.string.local_download else R.string.local_install)
                    else getString(R.string.local_resume, (100 * partial / model.size).toInt())
                row.modelButton(model, label) { confirmDownload(model) }.isEnabled = active == null
                row.modelButton(model, getString(R.string.local_import), secondary = true) {
                    importFile(model)
                }.isEnabled = active == null
            }
            if (installed || partial > 0) {
                val parent = if (installed) row else card
                parent.modelButton(model, getString(R.string.local_remove), secondary = true) {
                    AlertDialog.Builder(this).setMessage(getString(R.string.local_confirm, model.title))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.local_remove) { _, _ -> removeModel(model) }.show()
                }.isEnabled = active == null
            }
        }
    }

    private fun confirmDownload(model: Model) {
        if (!model.engine.largeEncoder && model.id != "large-v3-turbo") {
            transfer(model)
            return
        }
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.local_confirm_large, model.title, megabytes(model)))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.local_download) { _, _ -> transfer(model) }.show()
    }

    private fun importFile(model: Model) {
        if (model.isBundle) {
            AlertDialog.Builder(this).setMessage(getString(R.string.local_zip,
                model.files.joinToString("\n") { it.filename }))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.local_import) { _, _ -> pick(model) }.show()
        } else pick(model)
    }

    internal fun pick(model: Model, restoring: Boolean = isRecovery(model)) {
        pendingImport = model.id
        importRevision = selectionRevision()
        restoringImport = restoring
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        }
        try {
            toast(R.string.local_pick, model.filename)
            picker.launch(intent)
        } catch (_: RuntimeException) {
            pendingImport = null
            toast(R.string.local_io)
        }
    }

    private fun LinearLayout.showSpeed(model: Model, result: SpeechBenchmark.Result) {
        val rating = when (result.rating) {
            SpeechBenchmark.Rating.EXCELLENT -> R.string.local_speed_excellent
            SpeechBenchmark.Rating.FAST -> R.string.local_speed_fast
            SpeechBenchmark.Rating.FAIR -> R.string.local_speed_fair
            SpeechBenchmark.Rating.SLOW -> R.string.local_speed_slow
        }
        label(getString(R.string.local_speed_score, result.speed, getString(rating)), bold = true)
        label(getString(R.string.local_speed_times, languageName(LanguagePlan.benchmarkCode(model)), result.durationMs / 1000.0,
            result.coldMs / 1000.0, result.repeatMs / 1000.0), 14)
    }

    private fun startOperation(block: suspend () -> Unit) {
        if (operation != null) return
        operation = scope.launch(start = CoroutineStart.LAZY) {
            try {
                block()
            } finally {
                testing = false
                operation = null
                if (!isDestroyed) render()
            }
        }
        operation?.start()
    }

    private suspend fun checkSpeed(models: List<Model>) {
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        val testable = models.filter(SpeechBenchmark::supports)
        if (testable.isEmpty()) return
        testing = true
        for (model in testable) {
            if (MicrophoneGate.shared.isBusy) {
                toast(R.string.local_speed_busy)
                return
            }
            speedProblems.remove(model)
            render(model)
            bar.keepScreenOn = true
            try {
                val score = SpeechBenchmark.run(app, model)
                if (score == null) speedProblems[model] = R.string.local_speed_timeout
                else SpeechBenchmark.save(app, model, score)
            } catch (e: CancellationException) {
                throw e
            } catch (_: LinkageError) {
                speedProblems[model] = R.string.local_speed_failed
            } catch (_: Exception) {
                speedProblems[model] = R.string.local_speed_failed
            }
        }
    }

    private fun removeModel(model: Model) = startOperation {
        try {
            val revision = app.choiceRevision
            val saved = app.savedCandidates()
            val detecting = app.selectedRoute()?.candidates?.isNotEmpty() == true
            LocalRecognition.delete(app, model)
            if (revision == app.choiceRevision && saved.any { it.model == model.id }) {
                app.removeDetectionPack(saved.filterNot { it.model == model.id }, detecting)
            }
            clearDownloadLanguage(model)
            speedProblems.remove(model)
            transferProblems.remove(model)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            toast(R.string.local_io)
        }
    }

    private fun isRecovery(model: Model) = guide == null && model in pendingModels

    private fun LinearLayout.showTransferProblem(model: Model) {
        val message = transferProblems[model] ?: return
        label(message, bold = true).setTextColor(getColor(R.color.warning_text))
    }

    private fun transferFailed(model: Model, message: Int, vararg args: Any) {
        // A toast can disappear before the user has time to read a filename or retry instructions.
        transferProblems[model] = getString(message, *args)
        toast(message, *args)
    }

    // A server-side user requested only a download. A later mode change must not reinterpret it.
    private fun selectionRevision() = if (app.localEnabled) app.choiceRevision else -1L

    private fun clearDownloadLanguage(model: Model) {
        app.options.edit().remove("downloadLanguage.${model.id}").remove("downloadRevision.${model.id}").apply()
    }

    /** A language chosen in the catalog belongs to that download, even across process death. */
    private fun downloadLanguage(model: Model, revision: Long, downloading: Boolean): String? {
        val key = "downloadLanguage.${model.id}"
        val version = "downloadRevision.${model.id}"
        if (installedOnly) {
            if (LocalModels.partialBytes(this, model) == 0L) return null
            return LanguagePlan.resumedLanguage(model, app.options.getString(key, null),
                app.options.getLong(version, -1L), revision)
        }
        val code = guide?.language ?: lookingAt
        if (code !in LanguagePlan.languages(model)) return null
        if (downloading) app.options.edit().putString(key, code).putLong(version, revision).apply()
        return code
    }

    private fun transfer(
        model: Model, uri: Uri? = null, revision: Long = selectionRevision(), restoring: Boolean = isRecovery(model)
    ) = startOperation {
        if (model === TinyCatalog.detector) app.clearMissingDetection()
        val target = if (restoring) null else downloadLanguage(model, revision, uri == null)
        transferProblems.remove(model)
        render(model, uri != null)
        val progress = bar
        val status = downloadStatus
        progress.keepScreenOn = true
        val report: (Int) -> Unit = { percent ->
            progress.post {
                progress.isIndeterminate = false
                progress.progress = percent
                status.text = if (percent == 100) getString(R.string.local_verifying)
                    else getString(R.string.local_percent, percent, megabytes(model))
            }
        }
        try {
            if (uri == null) LocalModels.download(app, model, report)
            else LocalModels.importModel(app, model, uri, report)
        } catch (e: CancellationException) {
            throw e
        } catch (_: LocalModels.NoSpace) {
            transferFailed(model, R.string.local_no_space)
            return@startOperation
        } catch (_: LocalModels.InvalidModel) {
            transferFailed(model, R.string.local_invalid, model.filename)
            return@startOperation
        } catch (_: Exception) {
            transferFailed(model, if (uri == null) R.string.local_network else R.string.local_io)
            return@startOperation
        }
        clearDownloadLanguage(model)
        if (restoring) {
            // A retry uses its saved route. Leave the user's current model and language alone.
            installedOnly = true
            return@startOperation
        }
        val state = guide
        if (state != null) {
            // A benchmark is optional. Cancelling it must not discard a verified model.
            if (state.candidate == model && LocalModels.installed(this@LocalSetupActivity, model)) {
                startAccess(state)
                if (!simple) checkSpeed(listOf(model))
            }
            return@startOperation
        }
        // The user can change languages from the IME during a download or the system file picker.
        // Keep the verified file but respect that newer choice.
        if (revision != selectionRevision()) return@startOperation
        if (!app.localEnabled) {
            checkSpeed(listOf(model))
            return@startOperation
        }
        if (target != null && app.activate(model, target)) {
            lookingAt = target
            checkSpeed(listOf(model))
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        quick?.let {
            outState.putLong("quickRevision", it.revision)
            outState.putBoolean("quickEditor", guide == null)
        }
        outState.putString("code", guide?.language ?: lookingAt)
        outState.putBoolean("pickingLanguage", pickingLanguage)
        outState.putBoolean("expanded", expanded)
        outState.putString("candidate", guide?.candidate?.id)
        outState.putBoolean("access", guide?.access == true)
        outState.putBoolean("library", library.visibility == View.VISIBLE)
        outState.putBoolean("installed", installedOnly)
        outState.putString("import", pendingImport)
        outState.putLong("importRevision", importRevision)
        outState.putBoolean("restoringImport", restoringImport)
        super.onSaveInstanceState(outState)
    }

    internal fun captureError() = toast(R.string.local_capture_error)

    override fun onPause() {
        comparison.cancel()
        super.onPause()
    }

    override fun onStop() {
        if (testing) operation?.cancel()
        super.onStop()
    }

    override fun onDestroy() {
        app.options.unregisterOnSharedPreferenceChangeListener(statsObserver)
        scope.cancel()
        super.onDestroy()
    }

    private fun toast(id: Int, vararg args: Any) =
        Toast.makeText(this, getString(id, *args), Toast.LENGTH_LONG).show()

    internal fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun surface(chosen: Boolean = false) = GradientDrawable().apply {
        cornerRadius = dp(16).toFloat()
        setColor(getColor(R.color.key_bg))
        if (chosen) setStroke(dp(2), getColor(R.color.mic_idle))
    }

    private fun LinearLayout.section(id: Int) = label(getString(id), 20, bold = true).also {
        ViewCompat.setAccessibilityHeading(it, true)
        it.setPadding(0, dp(20), 0, dp(4))
    }

    private fun RadioGroup.addFilter(installed: Boolean) = RadioButton(context).also {
        it.id = View.generateViewId()
        it.buttonDrawable = null
        it.minHeight = dp(48)
        it.gravity = Gravity.CENTER
        it.textSize = 14f
        it.background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_checked), surface().apply { setColor(getColor(R.color.mic_idle)) })
            addState(intArrayOf(), android.graphics.drawable.ColorDrawable(0))
        }
        it.setPadding(dp(6), dp(8), dp(6), dp(8))
        it.setTextColor(ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(getColor(R.color.white), getColor(R.color.text_primary))
        ))
        it.setOnClickListener {
            if (installedOnly != installed) openLibrary(lookingAt, installed)
        }
        addView(it, RadioGroup.LayoutParams(0, -2, 1f))
    }

    private fun LinearLayout.label(value: String, size: Int = 15, bold: Boolean = false) =
        TextView(context).also {
            it.text = value
            it.textSize = size.toFloat()
            it.setTextColor(getColor(R.color.text_primary))
            if (bold) it.setTypeface(null, Typeface.BOLD)
            it.setPadding(0, dp(4), 0, dp(6))
            addView(it)
        }

    private fun LinearLayout.modelButton(model: Model, title: String, secondary: Boolean = false, action: () -> Unit) =
        button(title, secondary, action).apply { contentDescription = "$title · ${model.title}" }

    internal fun LinearLayout.button(title: String, secondary: Boolean = false, action: () -> Unit) =
        MaterialButton(context).also {
            it.text = title
            it.isAllCaps = false
            it.minWidth = 0
            it.letterSpacing = 0f
            it.cornerRadius = dp(18)
            it.setPadding(dp(12), dp(8), dp(12), dp(8))
            if (orientation == LinearLayout.VERTICAL) {
                it.textSize = 16f
                it.minHeight = dp(if (this === actions) 58 else 50)
            }
            it.setTextColor(ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(getColor(if (secondary) R.color.text_primary else R.color.white), getColor(R.color.status_text))))
            if (secondary) {
                it.backgroundTintList = ColorStateList.valueOf(getColor(R.color.test_result_bg))
                it.strokeColor = ColorStateList.valueOf(getColor(R.color.control_key_stroke))
                it.strokeWidth = dp(1)
            }
            it.setOnClickListener { action() }
            val params = if (orientation == LinearLayout.HORIZONTAL)
                LinearLayout.LayoutParams(0, -2, 1f).apply { if (childCount > 0) marginStart = dp(8) }
            else LinearLayout.LayoutParams(-1, -2)
            addView(it, params)
        }
}
