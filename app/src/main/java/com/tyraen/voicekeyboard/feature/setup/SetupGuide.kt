package com.tyraen.voicekeyboard.feature.setup

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.Button
import android.widget.ImageButton
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.catch
import com.google.android.material.materialswitch.MaterialSwitch
import com.tyraen.voicekeyboard.core.config.isKeyboardEnabled
import com.tyraen.voicekeyboard.BuildConfig
import com.tyraen.voicekeyboard.app.ServiceLocator
import com.tyraen.voicekeyboard.feature.postprocessing.localRecipient
import com.tyraen.voicekeyboard.feature.postprocessing.PostProcessingActivity
import com.tyraen.voicekeyboard.core.config.DictationMode
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.locale.LocalLanguageNames
import com.tyraen.voicekeyboard.core.config.ConnectionChecks
import com.tyraen.voicekeyboard.core.config.EndpointProfile
import com.tyraen.voicekeyboard.core.config.ProviderPresets
import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import com.tyraen.voicekeyboard.core.network.ApiEndpoint
import com.tyraen.voicekeyboard.core.ui.useReadableActionLabel
import com.tyraen.voicekeyboard.core.config.EndpointProfiles
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.feature.update.UpdateChannel
import com.tyraen.voicekeyboard.feature.vocabulary.VocabularyActivity
import java.io.IOException

/** Bundled notices remain available when this device cannot run offline speech. */
internal interface KeyboardNotices {
    val licenseLabel: Int
    fun showNotices(activity: Activity)
}

internal const val RESULT_SETUP_LATER = Activity.RESULT_FIRST_USER
internal const val RESULT_OTHER_OPTIONS = Activity.RESULT_FIRST_USER + 1
internal const val RESULT_QUICK_DONE = Activity.RESULT_FIRST_USER + 2
internal const val EXTRA_QUICK_START = "quick_start"

/** Clearing a saved key is an explicit profile edit, never a successful connection test. */
internal enum class ProfileSaveAction { CHECK, REQUIRE_KEY, REMOVE_KEY }

internal fun profileSaveAction(configured: Boolean, hasSavedKey: Boolean, wizard: Boolean) = when {
    configured -> ProfileSaveAction.CHECK
    hasSavedKey && !wizard -> ProfileSaveAction.REMOVE_KEY
    else -> ProfileSaveAction.REQUIRE_KEY
}

/** Navigation state never contains keys, credentials, or copies of editable form fields. */
internal enum class GuidePage(val step: Int = 0) {
    HOME, QUICK, START(1), SERVICE(2), SERVER(2), ENABLE(3),
    PROFILES, KEYBOARD, RECORDING, TEXT, MORE, ABOUT, TEST;

    fun back() = when (this) {
        SERVICE, SERVER -> START
        else -> HOME
    }

    companion object {
        fun initial(saved: String?, seen: Boolean, existing: Boolean, quickStart: Boolean = false): GuidePage =
            entries.firstOrNull { it.name == saved } ?: when {
                seen || existing -> HOME
                quickStart -> QUICK
                else -> START
            }
    }
}

/** Saved server credentials can exist while all new recordings are processed locally. */
internal data class GuideMode(val localEnabled: Boolean?, val serverReady: Boolean) {
    val onDevice get() = localEnabled == true
    val hasDeviceEngine get() = localEnabled != null
    val useSavedServer get() = serverReady && !onDevice
    val showServerTools get() = !onDevice

    companion object {
        // A missing engine is only expected on a server-only device.
        fun serverTestAllowed(expectsLocalEngine: Boolean, localEnabled: Boolean?) =
            localEnabled == false || (!expectsLocalEngine && localEnabled == null)
    }
}

/** The wizard reuses the connection, consent and keyboard controls and their existing writes. */
internal class SetupGuide(
    private val host: SetupActivity,
    private val header: SettingsHeader,
    state: Bundle?,
    private val sections: SettingsSections,
    private val device: OnDeviceSpeech?,
    private val requestMic: () -> Unit,
    private val canContinue: () -> Boolean,
    private val readProfiles: suspend () -> EndpointProfiles,
    private val leaveTest: () -> Unit,
    private val chooseServer: () -> Unit,
    private val hasDraft: () -> Boolean,
    private val untouchedServer: () -> Boolean,
    private val discardDraft: () -> Unit,
    private val editingAllowed: () -> Boolean
) {
    private val advanced get() = SettingsMode.advanced(host)
    private val serverTest = host.findViewById<View>(R.id.setupServerTest)
    private val diagnostics = host.findViewById<LinearLayout>(R.id.diagnosticsOptions)
    private var readiness: TextView? = null
    private var keyboardEnabled = false
    private var micGranted = false
    private val saved = state?.getString("setup_page")
    private val support by lazy { LocalSpeechSupport.current(host) }
    private val scroll = host.findViewById<ScrollView>(R.id.setupScroll)
    private val heading = host.findViewById<LinearLayout>(R.id.setupHeading)
    private val updateButton = host.findViewById<Button>(R.id.btnCheckUpdate)
    private val updateOptions = host.findViewById<LinearLayout>(R.id.aboutOptions)
    private val footer = host.findViewById<LinearLayout>(R.id.setupFooter)
    private val finishArea = host.findViewById<LinearLayout>(R.id.setupFinishArea)
    private var homeScrollY = state?.getInt("home_scroll_y") ?: 0
    private var page: GuidePage? = null
    private var pendingPage: GuidePage? = null
    private var lastLocalMode: Boolean? = null
    private val localSettings = host.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        // Only an explicit Done after quick setup closes the launcher as well as the trial.
        if (it.resultCode == RESULT_QUICK_DONE) {
            host.finish()
            return@registerForActivityResult
        }
        // The local wizard alone commits the choice. Back leaves the chooser in place.
        val next = when (it.resultCode) {
            Activity.RESULT_OK, RESULT_SETUP_LATER -> GuidePage.HOME
            RESULT_OTHER_OPTIONS -> GuidePage.START
            else -> null
        }
        if (next != null) {
            if (page == null) pendingPage = next else navigate(next)
        } else if ((page?.name ?: saved) == GuidePage.QUICK.name) {
            host.finish()
        } else if (page == GuidePage.HOME) {
            show(GuidePage.HOME, restoring = true)
        }
    }
    private var previousStep = state?.getString("setup_previous")?.let { name ->
        GuidePage.entries.firstOrNull { it.name == name && (it.step in 1..2 || it == GuidePage.PROFILES) }
    } ?: GuidePage.START
    private var connection: EndpointProfiles? = null
    private var mic: TextView? = null
    private var endpointHint: TextView? = null

    private val checks = ConnectionChecks(host)
    fun needsCheck(id: String) = checks.needsCheck(id)

    fun showEndpoint(address: String) {
        endpointHint?.text = ApiEndpoint.hostOf(address)
    }
    private var nextAction: TextView? = null

    /** A profile can be stored without being usable. Offer the next step only for the checked form. */
    fun refreshConnectionActions() {
        if (!editing) return
        if (page == GuidePage.PROFILES) visible(R.id.backupProfileRow, true)
        val ready = nextAction != null && canContinue()
        nextAction?.isVisible = ready
        host.findViewById<Button>(R.id.btnApply).apply {
            backgroundTintList = ContextCompat.getColorStateList(host, if (ready) R.color.key_bg else R.color.mic_idle)
            setTextColor(color(if (ready) R.color.text_primary else R.color.white))
        }
    }

    /** The next step is below Save, often just outside the current viewport. */
    fun revealConnectionResult() {
        if (!editing) return
        val origin = page
        scroll.doOnPreDraw {
            val status = host.findViewById<View>(R.id.txtApiStatus)
            if (page == origin && status.isShown && !hasDraft()) {
                val target = nextAction?.takeIf { it.isShown } ?: status
                target.requestRectangleOnScreen(Rect(0, 0, target.width, target.height + dp(12)), true)
            }
        }
    }

    private fun offerNext(@androidx.annotation.StringRes labelId: Int) {
        nextAction = footer.item(label(labelId), primary = true) {
            if (canContinue()) navigate(GuidePage.ENABLE) else refreshConnectionActions()
        }.apply {
            gravity = Gravity.CENTER
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(12)
        }
    }

    private var finish: TextView? = null
    private var later: TextView? = null
    private var disclosed = false
    val isConnectionStep: Boolean get() = page?.step == 2
    val isServer: Boolean get() = page == GuidePage.SERVER
    private val editing: Boolean get() = page == GuidePage.PROFILES || page?.step == 2
    private val back = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            val current = page ?: return
            navigate(if (current == GuidePage.ENABLE) previousStep else current.back())
        }
    }

    private var recipient: String? = null
    private var serverEditing: String? = null
    private var textSettingsReady = false

    init {
        host.onBackPressedDispatcher.addCallback(host, back)
        host.lifecycleScope.launch {
            ServiceLocator.preferenceStore.postProcessingSettings
                .catch { if (it !is IOException) throw it }
                .collect { prefs ->
                    val next = prefs.takeIf { it.permitsLocalRequest(it) }?.localRecipient(host)
                    // Server editing uses the keyboard mode buttons, independently of local consent.
                    val remote = prefs.takeIf { it.permitsRequest(it) }?.localRecipient(host)
                    if (!textSettingsReady || recipient != next || serverEditing != remote) {
                        recipient = next
                        serverEditing = remote
                        textSettingsReady = true
                        if (page == GuidePage.HOME) refreshMode()
                        val current = page
                        if (current == GuidePage.START || current == GuidePage.ENABLE) show(current, restoring = true)
                        if (device?.localEnabled == true) updateEditingHint()
                    }
                }
        }
        scroll.isVisible = false
        listOf(R.id.setupTitle, R.id.inputDivider, R.id.recognitionTitle, R.id.keyboardDivider,
            R.id.btnKeyboardOptions, R.id.btnAboutOptions, R.id.aboutOptions).forEach { visible(it, false) }
    }

    fun bind(value: EndpointProfiles, shortcut: Boolean) {
        val changed = connection != value
        connection = value
        if (page == null) {
            val first = GuidePage.initial(saved, SettingsMode.seen(host),
                existing = value.profiles.size > 1 || value.active.configuredForFailover || device?.localModelTitle != null,
                quickStart = !shortcut && !advanced && device?.localEnabled == true)
            val pending = pendingPage
            if (pending != null) {
                pendingPage = null
                go(pending, test = false)
            } else {
                show(first, restoring = saved != null)
                // Preferences can arrive while the app is in the background. After recreation
                // a restored child delivers its result before this activity resumes.
                if (first == GuidePage.QUICK) launchQuickStartWhenResumed()
            }
        } else if (page == GuidePage.TEST && changed) {
            // A re-entry may have loaded a different recipient than the open test describes.
            navigate(GuidePage.HOME)
        } else if (page == GuidePage.HOME) {
            show(GuidePage.HOME, restoring = true)
        }
        refreshConnectionActions()
    }

    private fun launchQuickStartWhenResumed() {
        host.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onResume(owner: LifecycleOwner) {
                owner.lifecycle.removeObserver(this)
                if (page != GuidePage.QUICK || host.isFinishing) return
                if (device?.localEnabled == true && device.localModelTitle == null && !advanced) {
                    openLocal(wizard = true, quick = true)
                } else navigate(GuidePage.HOME)
            }
        })
    }

    fun saveState(state: Bundle) {
        state.putInt("home_scroll_y", if (page == GuidePage.HOME) scroll.scrollY else homeScrollY)
        state.putString("setup_page", pendingPage?.name ?: page?.name ?: saved)
        state.putString("setup_previous", previousStep.name)
    }

    fun refreshMic(accepted: Boolean = disclosed) {
        disclosed = accepted
        val granted = accepted && MicPermission.isGranted(host)
        mic?.setText(if (granted) R.string.guide_granted else R.string.guide_mic)
        mic?.isEnabled = !granted
        val enabled = host.isKeyboardEnabled()
        keyboardEnabled = enabled
        micGranted = granted
        refreshReadiness()
        val ready = enabled && granted
        finish?.isEnabled = ready
        finish?.alpha = if (ready) 1f else .45f
        later?.isVisible = !ready
    }

    private fun navigate(next: GuidePage, test: Boolean = false) {
        if (editing) {
            if (!editingAllowed()) return
            if (isServer && untouchedServer()) {
                discardDraft()
            } else if (hasDraft()) {
                AlertDialog.Builder(host)
                    .setMessage(R.string.endpoint_profile_discard_confirm)
                    .setPositiveButton(R.string.endpoint_profile_discard) { _, _ ->
                        discardDraft()
                        go(next, test)
                    }
                    .setNegativeButton(android.R.string.cancel, null).show()
                return
            }
        }
        go(next, test)
    }

    private fun go(next: GuidePage, test: Boolean, target: Int = 0) {
        if (page == GuidePage.HOME) homeScrollY = scroll.scrollY
        if (next == GuidePage.ENABLE) previousStep = page ?: GuidePage.START
        if (next == GuidePage.HOME) SettingsMode.markSeen(host)
        if (page == GuidePage.MORE || page == GuidePage.TEST) leaveTest()
        host.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(scroll.windowToken, 0)
        host.currentFocus?.clearFocus()
        show(next, test = test)
        scroll.doOnPreDraw {
            if (page != next) return@doOnPreDraw
            val field = if (target == 0) null else host.findViewById<View>(target)?.let {
                // A disabled typing preference can only be changed through its parent switch.
                if (next == GuidePage.KEYBOARD && !it.isEnabled && target in setOf(
                        R.id.switchGestureTyping, R.id.switchCapitalizeSentences, R.id.switchLettersFirst, R.id.switchTapMic
                    )) host.findViewById<View>(R.id.switchQuickCorrection) else it
            }
            if (field == null || !field.isShown) scroll.scrollTo(0, if (next == GuidePage.HOME) homeScrollY else 0)
            else {
                // Include the label above the control, without focusing an editor or opening the IME.
                val bounds = Rect()
                field.getDrawingRect(bounds)
                scroll.offsetDescendantRectToMyCoords(field, bounds)
                scroll.scrollTo(0, (bounds.top - dp(48)).coerceAtLeast(0))
            }
        }
    }

    private fun show(next: GuidePage, test: Boolean = false, restoring: Boolean = false) {
        page = next
        // The private model activity owns the entire first run. Never flash the manual chooser behind it.
        scroll.isVisible = next != GuidePage.QUICK
        if (next == GuidePage.QUICK) return
        back.isEnabled = next != GuidePage.HOME
        header.isVisible = next != GuidePage.HOME
        val content = scroll.getChildAt(0)
        val side = host.resources.getDimensionPixelSize(R.dimen.settings_side)
        content.setPaddingRelative(side, dp(if (header.isVisible) 8 else 16), side, dp(24))
        nextAction = null
        readiness = null
        heading.removeAllViews()
        // The simple test uses the same recorder, permission checks and cancellation as diagnostics.
        if (serverTest.parent == null) diagnostics.addView(serverTest, 0)
        footer.removeAllViews()
        finishArea.removeAllViews()
        finishArea.isVisible = next == GuidePage.ENABLE
        mic = null
        endpointHint = null
        finish = null
        later = null
        val identity = host.findViewById<View>(R.id.serverIdentity)
        val destination = host.findViewById<LinearLayout>(if (isServer) R.id.serverSlot else R.id.recognitionDetails)
        if (identity.parent != destination) {
            (identity.parent as LinearLayout).removeView(identity)
            destination.addView(identity, 0)
            host.findViewById<Button>(R.id.btnRecognitionDetails).setText(
                if (isServer) R.string.server_optional_details else R.string.settings_section_manual
            )
            // Refresh the accessibility description with the current title.
            sections.setExpanded(R.id.btnRecognitionDetails, host.findViewById<View>(R.id.recognitionDetails).isVisible)
        }
        val endpointField = host.findViewById<TextView>(R.id.editEndpoint)
        if (editing && !isServer) {
            val current = endpointField.text.toString()
            if (ProviderPresets.indexOf(
                    ProviderPresets.speechToText, current) < 0) {
                sections.setExpanded(R.id.btnRecognitionDetails, true)
            }
        }
        visible(R.id.presetLabel, !isServer)
        visible(R.id.spinnerSttPreset, !isServer)
        visible(R.id.setupInput, next == GuidePage.ENABLE || next == GuidePage.KEYBOARD)
        visible(R.id.setupConnection, editing)
        visible(R.id.backupProfileRow, next == GuidePage.PROFILES ||
            connection?.active?.configuredForFailover == true || (connection?.profiles?.size ?: 0) > 1)
        visible(R.id.keyboardOptions, next in setOf(GuidePage.KEYBOARD, GuidePage.RECORDING, GuidePage.TEXT))
        visible(R.id.setupAppearance, next == GuidePage.KEYBOARD)
        visible(R.id.setupSpeech, next == GuidePage.RECORDING)
        visible(R.id.setupTyping, next == GuidePage.TEXT)
        visible(R.id.setupText, next == GuidePage.TEXT)
        visible(R.id.setupOther, next == GuidePage.MORE)
        if (!restoring && next == GuidePage.MORE) sections.setExpanded(R.id.btnDiagnostics, test)
        if (editing && host.findViewById<View>(R.id.txtActiveKeyboardHint).isVisible) {
            heading.item(label(R.string.settings_active_keyboard_hint), icon = R.drawable.ic_keyboard_switch) {
                host.findViewById<Button>(R.id.btnSwitchKeyboard).performClick()
            }
        }
        if (next.step != 0) {
            heading.caption(host.getString(R.string.guide_step, next.step, 3))
            val steps = LinearLayout(host)
            repeat(3) { index ->
                steps.addView(View(host).apply {
                    background = shape(if (index < next.step) R.color.mic_idle else R.color.divider, 3)
                }, LinearLayout.LayoutParams(0, dp(4), 1f).apply { marginEnd = dp(4) })
            }
            heading.addView(steps, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        }
        val profiles = checkNotNull(connection)
        val mode = GuideMode(device?.localEnabled,
            profiles.active.configuredForFailover && !needsCheck(profiles.activeId))
        renderMode(mode)
        when (next) {
            GuidePage.QUICK -> Unit
            GuidePage.HOME -> home(profiles, mode)
            GuidePage.START -> welcome(mode)
            GuidePage.SERVICE, GuidePage.SERVER -> {
                header.setTitle(if (next == GuidePage.SERVICE) R.string.guide_service else R.string.guide_server)
                if (next == GuidePage.SERVICE) {
                    val destinationHint = TextView(host).apply {
                        textSize = 14f
                        setTextColor(color(R.color.text_primary))
                        setPadding(0, 0, 0, dp(12))
                    }
                    heading.addView(destinationHint)
                    endpointHint = destinationHint
                    showEndpoint(endpointField.text.toString())
                } else {
                    heading.caption(host.getString(R.string.server_key_guidance, label(R.string.stt_use_without_key)))
                }
                offerNext(R.string.guide_next)
                footer.item(label(R.string.guide_later), plain = true) { navigate(GuidePage.HOME) }
            }
            GuidePage.ENABLE, GuidePage.KEYBOARD -> {
                header.setTitle(if (next == GuidePage.ENABLE) R.string.guide_input else R.string.settings_section_keyboard)
                mic = heading.item(label(R.string.guide_mic), icon = R.drawable.ic_mic) { requestMic() }
                if (next == GuidePage.KEYBOARD && BuildConfig.COMBINED_KEYBOARD) {
                    LocalTypingOptions.bind(host, host.findViewById(R.id.setupLocalTyping))
                }
                if (next == GuidePage.ENABLE) {
                    val backup = profiles.checkedBackup(::needsCheck)
                    if (mode.serverReady) {
                        val origin = profiles.active.displayOrigin()
                        val recipient = backup?.let {
                            host.getString(R.string.guide_backup, origin, it.displayOrigin())
                        } ?: origin
                        heading.caption(withEditingHint(host.getString(R.string.guide_destination, recipient)))
                    }
                    footer.caption(label(R.string.guide_done_hint))
                    later = footer.item(label(R.string.guide_later), plain = true) { navigate(GuidePage.HOME) }
                    finish = finishArea.item(label(R.string.guide_finish), primary = true) {
                        // Another settings window may have changed either recipient during setup.
                        val clicked = finish ?: return@item
                        host.lifecycleScope.launch {
                            val current = readServerProfiles() ?: return@launch
                            if (clicked !== finish || !clicked.isEnabled || !clicked.isAttachedToWindow ||
                                !host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
                            if (current != profiles || current.checkedBackup(::needsCheck) != backup || !canContinue()) {
                                Toast.makeText(host, R.string.guide_save, Toast.LENGTH_LONG).show()
                                navigate(GuidePage.PROFILES)
                            } else {
                                device?.localEnabled = false
                                navigate(GuidePage.HOME)
                                Toast.makeText(host, R.string.guide_complete, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }.apply { gravity = Gravity.CENTER }
                }
                refreshMic()
            }
            GuidePage.PROFILES -> {
                header.setTitle(if (mode.hasDeviceEngine) R.string.guide_remote_profiles else R.string.guide_profiles)
                if (mode.onDevice) {
                    heading.caption(label(R.string.guide_profile_hint))
                    offerNext(R.string.guide_activate_server)
                }
            }
            GuidePage.RECORDING -> header.setTitle(R.string.guide_speech)
            GuidePage.TEXT -> header.setTitle(R.string.guide_text)
            GuidePage.MORE -> header.setTitle(R.string.guide_more)
            GuidePage.ABOUT -> about()
            GuidePage.TEST -> {
                header.setTitle(R.string.guide_try)
                if (mode.useSavedServer) {
                    heading.caption(host.getString(R.string.mode_remote_hint, profiles.active.displayOrigin()))
                    diagnostics.removeView(serverTest)
                    heading.addView(serverTest)
                } else {
                    heading.item(label(R.string.guide_back)) { navigate(GuidePage.HOME) }
                }
            }
        }
        refreshConnectionActions()
    }

    fun refreshMode() {
        val current = page ?: return
        if (current == GuidePage.TEST && device?.localEnabled == true) {
            navigate(GuidePage.HOME)
        } else if (lastLocalMode != device?.localEnabled || current == GuidePage.HOME) {
            show(current, restoring = true)
        }
    }

    private fun renderMode(mode: GuideMode) {
        if (lastLocalMode == mode.localEnabled) return
        lastLocalMode = mode.localEnabled
        visible(R.id.setupServerTest, mode.showServerTools)
        if (mode.onDevice) updateEditingHint()
        else host.findViewById<TextView>(R.id.txtPostProcessingHint).setText(R.string.settings_postprocessing_hint)
        host.findViewById<View>(R.id.btnTestRecord).isEnabled = mode.showServerTools && editingAllowed()
        val diagnostics = host.findViewById<Button>(R.id.btnDiagnostics)
        diagnostics.setText(if (mode.onDevice) R.string.logs_section_title else R.string.settings_section_diagnostics)
        sections.setExpanded(R.id.btnDiagnostics, host.findViewById<View>(R.id.diagnosticsOptions).isVisible)
    }

    private fun updateEditingHint() {
        host.findViewById<TextView>(R.id.txtPostProcessingHint).text = recipient?.let {
            host.getString(R.string.local_pp_on, it)
        } ?: if (textSettingsReady) label(R.string.local_pp_off) else ""
    }

    private fun openLocal(wizard: Boolean, pickLanguage: Boolean = false, test: Boolean = false, quick: Boolean = false) {
        val engine = device ?: return
        val intent = Intent(host, engine.settingsActivity)
        if (wizard) intent.putExtra("wizard", true)
        if (quick) intent.putExtra(EXTRA_QUICK_START, true)
        if (pickLanguage) intent.putExtra("pick_language", true)
        if (test) intent.putExtra("simple_test", true)
        localSettings.launch(intent)
    }

    fun openModeSetup(local: Boolean) {
        if (device == null || !editingAllowed()) return
        if (local) {
            // Do not discard an open profile form when returning from the model picker.
            openLocal(wizard = true)
        } else if (!editing) {
            if (!advanced && connection?.active?.configuredForFailover != true) chooseServerType()
            else navigate(GuidePage.PROFILES)
        }
    }

    private suspend fun readServerProfiles(): EndpointProfiles? = try {
        readProfiles()
    } catch (_: IOException) {
        Toast.makeText(host, R.string.settings_save_failed, Toast.LENGTH_LONG).show()
        null
    }

    /** Recheck a displayed destination before making it the default for new recordings. */
    private fun modePicker(profiles: EndpointProfiles, mode: GuideMode, model: String?) {
        val engine = device ?: return
        val backup = profiles.checkedBackup(::needsCheck)
        val server = if (mode.serverReady) serverLabel(profiles, backup) else null
        val stacked = host.resources.configuration.run { screenWidthDp / fontScale < 340 }
        val row = LinearLayout(host).apply { if (stacked) orientation = LinearLayout.VERTICAL }
        fun option(local: Boolean, title: Int, detail: String?) {
            val selected = detail != null && local == mode.onDevice
            val name = (if (selected) "✓ " else "") + label(title)
            val subtitle = when {
                local && recipient != null && !mode.onDevice -> host.getString(R.string.local_edit_route, recipient)
                detail == null -> label(R.string.mode_setup)
                local && !advanced && recipient == null && textSettingsReady -> label(R.string.simple_offline)
                else -> detail
            }
            val button = row.item(name, subtitle, primary = selected) {
                if (page != GuidePage.HOME || !editingAllowed() || selected) return@item
                if (detail == null) return@item openModeSetup(local)
                if (local) {
                    if (engine.selectedRoute() == null) return@item openModeSetup(true)
                    engine.localEnabled = true
                    show(GuidePage.HOME, restoring = true)
                } else if (!canContinue()) {
                    openModeSetup(false)
                } else {
                    host.lifecycleScope.launch {
                        val current = readServerProfiles() ?: return@launch
                        if (!row.isAttachedToWindow || !host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
                            page != GuidePage.HOME || !engine.localEnabled) return@launch
                        if (current != profiles || current.checkedBackup(::needsCheck) != backup || !canContinue()) {
                            openModeSetup(false)
                            return@launch
                        }
                        engine.localEnabled = false
                        show(GuidePage.HOME, restoring = true)
                    }
                }
            }
            button.isSelected = selected
            button.setPaddingRelative(dp(6), dp(12), dp(6), dp(12))
            button.layoutParams = if (stacked) LinearLayout.LayoutParams(-1, -2).apply {
                if (local) bottomMargin = dp(8)
            } else LinearLayout.LayoutParams(0, -1, 1f).apply {
                if (local) marginEnd = dp(8)
            }
        }
        option(true, R.string.guide_device, model)
        option(false, R.string.guide_remote, server)
        heading.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        if (mode.onDevice && textSettingsReady && (model != null || recipient != null)) {
            localEditingCard(recipient)
        } else {
            val hint = when {
                mode.onDevice && model != null -> ""
                mode.useSavedServer -> serverHint(profiles, backup)
                else -> label(R.string.guide_not_configured)
            }
            heading.caption(hint).apply {
                gravity = Gravity.CENTER
                (layoutParams as LinearLayout.LayoutParams).apply {
                    topMargin = 0
                    bottomMargin = dp(16)
                }
            }
        }
    }

    /** The same row opens the recipient before and after consent. Only revocation is immediate. */
    private fun localEditingCard(destination: String?) {
        val editing = heading.group()
        val hint = if (destination == null) label(R.string.local_edit_private) else {
            // The compact keyboard label uses a middle dot between audio and text in every locale.
            host.getString(R.string.local_edit_route, destination).replaceFirst(" · ", "\n")
        }
        editing.item(label(R.string.pp_settings_title), hint, icon = R.drawable.ic_fix_text) {
            if (editingAllowed()) host.findViewById<View>(R.id.btnPostProcessing).performClick()
        }
        if (destination == null) return
        editing.item(label(R.string.local_edit_stop)) {
            val result = PostProcessingActivity.stopLocalEditing()
            host.lifecycleScope.launch {
                if (result.await().isFailure) {
                    Toast.makeText(host, R.string.settings_save_failed, Toast.LENGTH_LONG).show()
                }
            }
        }.setTextColor(color(R.color.settings_accent))
    }

    private fun serverLabel(profiles: EndpointProfiles, backup: EndpointProfile?) =
        DictationMode.routeLabel(profiles.active.endpoint, backup?.endpoint) { primary, fallback ->
            host.getString(R.string.guide_backup, primary, fallback)
        }

    private fun serverHint(profiles: EndpointProfiles, backup: EndpointProfile?): String {
        val origin = profiles.active.displayOrigin()
        val recipient = backup?.let { host.getString(R.string.guide_backup, origin, it.displayOrigin()) } ?: origin
        return withEditingHint(host.getString(R.string.mode_remote_hint, recipient))
    }

    private fun withEditingHint(audio: String): String = serverEditing?.let {
        audio + "\n" + host.getString(R.string.guide_text_recipient, it)
    } ?: audio

    private fun LinearLayout.advancedSwitch() {
        addView(MaterialSwitch(host).apply {
            setText(R.string.settings_advanced)
            textSize = 16f
            minHeight = dp(52)
            setTextColor(color(R.color.text_primary))
            isChecked = advanced
            setOnCheckedChangeListener { _, checked ->
                SettingsMode.setAdvanced(host, checked)
                navigate(GuidePage.HOME)
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
    }

    private fun refreshReadiness() {
        val status = readiness ?: return
        when {
            !keyboardEnabled -> status.setText(R.string.keyboard_open_settings)
            !micGranted -> status.setText(R.string.guide_mic)
            else -> status.text = listOf("✓", label(R.string.simple_ready)).joinToString(" ")
        }
        val ready = keyboardEnabled && micGranted
        status.isClickable = !ready
        status.isFocusable = !ready
        status.setTextColor(color(if (ready) R.color.settings_accent else R.color.white))
        status.background = if (ready) null else shape(R.color.mic_idle, 18)
        status.minHeight = dp(if (ready) 32 else 50)
    }

    private fun simpleHome(profiles: EndpointProfiles, mode: GuideMode, model: String?) {
        val configured = mode.useSavedServer || (mode.onDevice && model != null)
        if (mode.hasDeviceEngine) {
            modePicker(profiles, mode, model)
        } else if (mode.useSavedServer) {
            val backup = profiles.checkedBackup(::needsCheck)
            heading.item(label(R.string.guide_remote), serverLabel(profiles, backup), icon = R.drawable.ic_guide_cloud) {
                navigate(GuidePage.PROFILES)
            }
            heading.caption(serverHint(profiles, backup))
        } else {
            heading.item(label(R.string.guide_new), primary = true) { navigate(GuidePage.START) }
        }
        if (configured) {
            readiness = heading.caption("").apply {
                gravity = Gravity.CENTER
                textSize = 16f
                setTypeface(typeface, Typeface.BOLD)
                setOnClickListener {
                    if (!keyboardEnabled) host.findViewById<View>(R.id.btnEnableKeyboard).performClick()
                    else if (!micGranted) requestMic()
                }
            }
            refreshReadiness()
            val local = if (mode.onDevice) device?.shortcuts()?.firstOrNull { it.active } else null
            val code = if (mode.onDevice) local?.code else host.serverLanguage()
            val locale = host.resources.configuration.locales[0]
            val language = if (local?.code == OnDeviceSpeech.TINY_AUTO) {
                label(R.string.tiny_auto) + " · " + LocalLanguageNames.summary(local.candidates.map { it.language })
            } else if (code.isNullOrBlank() || code == "auto") {
                label(R.string.dictation_auto)
            } else if (local != null) LocalLanguageNames.display(locale, code, local.explicitScript)
            else TranscriptionLocale.displayNameIn(code, locale).replaceFirstChar { it.titlecase(locale) }
            heading.item(label(R.string.cd_dictation_language), language, icon = R.drawable.ic_guide_languages) {
                if (mode.onDevice) openLocal(wizard = true, pickLanguage = true)
                else host.chooseServerLanguage()
            }
            heading.item(label(R.string.guide_try), icon = R.drawable.ic_mic, primary = true) {
                if (mode.onDevice) openLocal(wizard = false, test = true)
                else navigate(GuidePage.TEST)
            }
        }
    }

    private fun home(profiles: EndpointProfiles, mode: GuideMode) {
        heading.homeTitle(mode)
        heading.advancedSwitch()
        val localModel = device?.localModelTitle
        if (!advanced) {
            simpleHome(profiles, mode, localModel)
            return
        }
        val active = profiles.active
        if (mode.hasDeviceEngine) {
            modePicker(profiles, mode, localModel)
        } else {
            val backup = profiles.checkedBackup(::needsCheck)
            val origin = backup?.let {
                host.getString(R.string.guide_backup, active.displayOrigin(), it.displayOrigin())
            } ?: active.displayOrigin()
            heading.caption(if (mode.useSavedServer) withEditingHint(
                listOf(label(R.string.guide_remote), origin, active.model)
                    .filter { it.isNotBlank() }.joinToString(" · ")
            ) else label(R.string.guide_not_configured))
        }
        fun display(profile: EndpointProfile) = profile.name.ifBlank { label(R.string.endpoint_profile_default) }
        val route = when {
            mode.onDevice -> null
            !mode.serverReady -> label(R.string.guide_new)
            else -> profiles.checkedBackup(::needsCheck)?.let {
                host.getString(R.string.guide_backup, display(active), display(it))
            } ?: display(active)
        }
        val servers = if (mode.hasDeviceEngine) R.string.guide_remote_profiles else R.string.guide_profiles
        val speech = heading.group()
        if (mode.hasDeviceEngine) {
            val hint = if (mode.onDevice && localModel == null) label(R.string.guide_choose_model) else null
            speech.item(label(R.string.guide_models), hint, icon = R.drawable.ic_guide_languages) {
                openLocal(wizard = false)
            }
        }
        speech.item(label(servers), route, icon = R.drawable.ic_guide_cloud) { navigate(GuidePage.PROFILES) }
        val preferences = heading.group()
        preferences.item(label(R.string.guide_speech), icon = R.drawable.ic_silence_timer) { navigate(GuidePage.RECORDING) }
        preferences.item(label(R.string.settings_section_keyboard), icon = R.drawable.ic_keyboard_switch) { navigate(GuidePage.KEYBOARD) }
        val textHint = if (mode.onDevice && (localModel != null || recipient != null)) R.string.dictionary_section_replacements
            else R.string.pp_settings_title
        preferences.item(label(R.string.guide_text), label(textHint),
            icon = R.drawable.ic_settings_dictionary) { navigate(GuidePage.TEXT) }
        val tools = heading.group()
        val moreHint = listOf(label(R.string.transfer_title), label(R.string.logs_section_title)).joinToString(" · ")
        tools.item(label(R.string.guide_more), moreHint, icon = R.drawable.ic_compact_panel) {
            navigate(GuidePage.MORE)
        }
        if (BuildConfig.COMBINED_KEYBOARD) {
            tools.item(label(R.string.settings_section_about), icon = R.drawable.ic_settings_about) {
                navigate(GuidePage.ABOUT)
            }
        }
        val configured = (mode.onDevice && localModel != null) || mode.useSavedServer
        if (configured) {
            tools.item(label(R.string.guide_open), icon = R.drawable.ic_retry) { navigate(GuidePage.START) }
        } else {
            heading.item(label(R.string.guide_open), icon = R.drawable.ic_retry, primary = true) { navigate(GuidePage.START) }
        }
        if (mode.useSavedServer) {
            heading.item(label(R.string.guide_try), icon = R.drawable.ic_mic, primary = true) {
                navigate(GuidePage.TEST)
            }
        }
        if (!BuildConfig.COMBINED_KEYBOARD) version()
    }

    private fun about() {
        header.setTitle(R.string.settings_section_about)
        if (UpdateChannel.forBuild(BuildConfig.BUILD_TYPE) == UpdateChannel.STABLE) {
            // Reuse the wired 1.x consent switch, disclosure, manual action and project link.
            (updateOptions.parent as? LinearLayout)?.removeView(updateOptions)
            updateOptions.isVisible = true
            footer.addView(updateOptions, LinearLayout.LayoutParams(-1, -2))
            (host.application as? KeyboardNotices)?.let { notices ->
                footer.item(label(notices.licenseLabel) + " · GPLv3", plain = true) {
                    notices.showNotices(host)
                }
            }
            return
        }
        if (BuildConfig.COMBINED_KEYBOARD) {
            // Reuse the manual action. The automatic-check switch stays out of the preview.
            (updateButton.parent as? LinearLayout)?.removeView(updateButton)
            footer.addView(updateButton, LinearLayout.LayoutParams(-1, -2))
            footer.caption(label(R.string.preview_update_hint)).apply {
                gravity = Gravity.CENTER
                textSize = 13f
                setTextColor(color(R.color.status_text))
            }
        }
        version()
    }

    private fun version() {
        val license = if (BuildConfig.COMBINED_KEYBOARD) " · GPLv3" else ""
        footer.caption(label(R.string.app_name) + " · " + BuildConfig.VERSION_NAME + license).apply {
            gravity = Gravity.CENTER
            textSize = 13f
            setTextColor(color(R.color.status_text))
        }
    }

    private fun welcome(mode: GuideMode) {
        header.setTitle(R.string.guide_choose)
        if (mode.useSavedServer) {
            heading.caption(label(R.string.guide_repeat))
            heading.item(label(R.string.guide_keep), primary = true) {
                if (canContinue()) navigate(GuidePage.ENABLE) else navigate(GuidePage.PROFILES)
            }
        }
        val first = mode.hasDeviceEngine && support != LocalSpeechSupport.LIMITED_MEMORY
        if (first) onDeviceOption(primary = !mode.useSavedServer)
        if (!advanced && mode.hasDeviceEngine) {
            heading.item(label(R.string.guide_remote), label(R.string.simple_server_hint),
                icon = R.drawable.ic_guide_cloud, primary = !first && !mode.useSavedServer) { chooseServerType() }
        } else {
            serverOptions(heading, primary = !mode.useSavedServer && !first)
        }
        if (mode.hasDeviceEngine && !first) onDeviceOption(primary = false)
        if (!mode.hasDeviceEngine) {
            val hint = when (support) {
                LocalSpeechSupport.OLD_ANDROID -> R.string.guide_old
                LocalSpeechSupport.UNSUPPORTED_ABI -> R.string.guide_abi
                else -> R.string.guide_local_missing
            }
            heading.caption(label(R.string.guide_device) + "\n" + label(hint))
        }
        footer.item(label(if (advanced) R.string.guide_settings else R.string.guide_later), plain = true) {
            navigate(GuidePage.HOME)
        }
        if (!advanced) footer.advancedSwitch()
    }

    private fun chooseServerType() {
        val options = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(8))
        }
        val dialog = AlertDialog.Builder(host).setTitle(R.string.guide_remote).setView(ScrollView(host).apply { addView(options) })
            .setNegativeButton(android.R.string.cancel, null).create()
        serverOptions(options, primary = false) { dialog.dismiss() }
        dialog.show()
    }

    private fun serverOptions(parent: LinearLayout, primary: Boolean, close: () -> Unit = {}) {
        parent.item(label(R.string.guide_service), label(R.string.guide_service_hint),
            icon = R.drawable.ic_guide_cloud, primary = primary) {
            close()
            navigate(GuidePage.SERVICE)
        }
        parent.item(label(R.string.guide_server), label(R.string.guide_server_hint),
            icon = R.drawable.ic_terminal) {
            close()
            chooseServer()
            navigate(GuidePage.SERVER)
        }
    }

    private fun onDeviceOption(primary: Boolean) {
        val hint = listOfNotNull(
            label(R.string.guide_low).takeIf { support == LocalSpeechSupport.LIMITED_MEMORY },
            recipient?.let { host.getString(R.string.local_edit_route, it) }
        ).joinToString("\n").ifBlank { if (textSettingsReady) label(R.string.guide_on_device_hint) else "" }
        heading.item(label(R.string.guide_device), hint,
            icon = R.drawable.ic_mic, primary = primary) { openLocal(wizard = true) }
    }

    private fun visible(id: Int, visible: Boolean) { host.findViewById<View>(id).isVisible = visible }
    private fun label(id: Int) = host.getString(id)
    private fun dp(value: Int) = (value * host.resources.displayMetrics.density + .5f).toInt()
    private fun color(id: Int) = ContextCompat.getColor(host, id)
    private fun shape(id: Int, radius: Int) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(color(id))
    }

    private fun openSetting(link: SettingLink) {
        if (page != GuidePage.HOME) return
        when (link.target) {
            R.id.btnTransferSettings -> host.findViewById<View>(link.target).performClick()
            R.id.btnVocabulary, R.id.btnPostProcessing, R.id.btnAdvancedSettings -> {
                val destination = when (link.target) {
                    R.id.btnVocabulary -> VocabularyActivity::class.java
                    R.id.btnPostProcessing -> PostProcessingActivity::class.java
                    else -> AdvancedSettingsActivity::class.java
                }
                host.startActivity(Intent(host, destination).putExtra(SettingsMode.EXTRA_SECTION, link.title))
            }
            else -> if (link.page == GuidePage.HOME) {
                when (link.title) {
                    R.string.cd_dictation_language -> openLocal(wizard = true, pickLanguage = true)
                    R.string.guide_try -> openLocal(wizard = false, test = true)
                    else -> openLocal(wizard = false)
                }
            } else {
                go(link.page, test = link.expand == R.id.btnDiagnostics, target = link.target)
                if (link.expand == R.id.btnRecognitionDetails) sections.setExpanded(link.expand, true)
            }
        }
    }

    private fun LinearLayout.homeTitle(mode: GuideMode) {
        val row = LinearLayout(host).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(TextView(host).apply {
            setText(R.string.settings_title)
            textSize = 20f
            setTextColor(color(R.color.text_primary))
            setTypeface(typeface, Typeface.BOLD)
            ViewCompat.setAccessibilityHeading(this, true)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        row.minimumHeight = dp(48)
        row.addView(ImageButton(host).apply {
            setImageResource(R.drawable.ic_action_search)
            val ripple = android.util.TypedValue()
            host.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true)
            setBackgroundResource(ripple.resourceId)
            contentDescription = label(R.string.settings_search_hint)
            ViewCompat.setTooltipText(this, contentDescription)
            setOnClickListener { host.showSettingsSearch(mode, recipient != null, ::openSetting) }
        }, dp(48), dp(48))
        addView(row, -1, -2)
    }

    private fun LinearLayout.group() = SettingsGroup(host).also {
        addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })
    }

    private fun LinearLayout.caption(text: String): TextView {
        val caption = TextView(host).apply {
            this.text = text
            textSize = 14f
            setTextColor(color(R.color.key_text))
            setLineSpacing(dp(2).toFloat(), 1f)
            useReadableActionLabel()
        }
        addView(caption, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6); bottomMargin = dp(10) })
        return caption
    }

    private fun LinearLayout.item(
        name: String, hint: String? = null, icon: Int = 0,
        primary: Boolean = false, plain: Boolean = false, click: () -> Unit
    ): TextView {
        val grouped = this is SettingsGroup
        val card = androidx.appcompat.widget.AppCompatButton(host).apply {
            isAllCaps = false
            useReadableActionLabel()
            gravity = if (icon == 0) Gravity.CENTER else Gravity.CENTER_VERTICAL or Gravity.START
            if (icon != 0) textAlignment = View.TEXT_ALIGNMENT_VIEW_START
            textSize = 16f
            setTextColor(color(if (primary) R.color.white else R.color.text_primary))
            text = if (hint == null) name else android.text.SpannableString("$name\n$hint").apply {
                setSpan(android.text.style.RelativeSizeSpan(.86f), name.length + 1, length, 0)
                if (grouped) {
                    setSpan(ForegroundColorSpan(color(R.color.settings_secondary)), name.length + 1, length, 0)
                } else setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, name.length, 0)
            }
            typeface = Typeface.DEFAULT
            letterSpacing = 0f
            backgroundTintList = null
            val fill = if (primary) R.color.mic_idle else if (plain) R.color.keyboard_bg else R.color.key_bg
            background = RippleDrawable(ContextCompat.getColorStateList(host, R.color.control_key_ripple)!!,
                shape(fill, if (grouped) 0 else 16), null)
            stateListAnimator = null
            minHeight = dp(50)
            val pad = if (plain) dp(4) else dp(16)
            val vertical = dp(if (grouped) 11 else 13)
            setPaddingRelative(pad, vertical, pad, vertical)
            if (icon != 0) {
                val glyph = ContextCompat.getDrawable(host, icon)?.mutate()?.apply {
                    setTint(color(if (primary) R.color.white else R.color.settings_accent))
                    setBounds(0, 0, dp(24), dp(24))
                }
                val arrow = if (page == GuidePage.HOME && !plain)
                    ContextCompat.getDrawable(host, R.drawable.ic_settings_next)?.mutate()?.apply {
                        setTint(color(if (primary) R.color.white else R.color.status_text))
                        setBounds(0, 0, dp(18), dp(18))
                    } else null
                setCompoundDrawablesRelative(glyph, null, arrow, null)
                compoundDrawablePadding = dp(12)
            }
            setOnClickListener { click() }
        }
        if (this is SettingsGroup) addAction(card, icon != 0)
        else addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        return card
    }
}
