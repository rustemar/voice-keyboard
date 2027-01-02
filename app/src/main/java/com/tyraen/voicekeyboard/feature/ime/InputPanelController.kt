package com.tyraen.voicekeyboard.feature.ime

import android.content.res.ColorStateList
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ImageSpan
import android.view.View
import androidx.annotation.StringRes
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale

/** Check the text Android actually laid out, including the narrow and compact variants. */
internal fun TextView.fullyShows(label: String): Boolean {
    val lines = layout ?: return false
    return isShown && width > compoundPaddingLeft + compoundPaddingRight && height > 0 &&
        text.toString() == label && lines.text.toString() == label && lines.lineCount > 0 &&
        (0 until lines.lineCount).none { lines.getEllipsisCount(it) > 0 }
}

class InputPanelController(rootView: View) {

    /** What a transient notice is for, so a check can ask for its own notice and no other. */
    enum class Notice { RECIPIENT, DISCARD_CONFIRM, PASSWORD_FIELD, SPEECH_RESULT }

    private val statusText: TextView = rootView.findViewById(R.id.statusText)
    val modeKey: ImageButton = rootView.findViewById(R.id.btnDictationMode)
    private var modes: DictationModes? = null
    private var recipientLabel: String? = null
    // A notice or the queue can replace a label already seen in this window. A different
    // grant or a different window must show its own recipient before any remote edit.
    internal var displayedConsent: String? = null
        private set

    internal val needsRecipient: Boolean
        get() = displayedConsent == null && modes?.localRecipient != null

    internal fun onKeyboardHidden() {
        displayedConsent = null
        clearNotice()
        speechStatus.clearResult()
    }

    internal fun checkVisibleRecipient() {
        if (!needsRecipient || voiceBlocked || currentPhase !is InputPhase.Ready) return
        val label = recipientLabel ?: return
        if (!statusText.fullyShows(label)) return
        displayedConsent = modes?.editingGrant
        if (currentQueueCount > 0) {
            // Avoid flashing the destination for a single frame when returning to a busy queue.
            showNotice(label, durationMs = 1600L, kind = Notice.RECIPIENT)
        }
    }

    private val btnMic: ImageButton = rootView.findViewById(R.id.btnMic)
    private val btnCancel: ImageButton = rootView.findViewById(R.id.btnCancel)
    private val btnSend: ImageButton = rootView.findViewById(R.id.btnSend)
    private val progressBar: ProgressBar = rootView.findViewById(R.id.progressBar)
    private val queueBadge: TextView = rootView.findViewById(R.id.queueBadge)
    val retryFrame: View = rootView.findViewById(R.id.retryFrame)
    private val retryBadge: TextView = rootView.findViewById(R.id.retryBadge)
    val clipboardBar: View = rootView.findViewById(R.id.clipboardBar)
    private val clipboardText = rootView.findViewById<TextView>(R.id.clipboardText).apply { isSaveEnabled = false }
    val btnSilenceAutoStop: ImageButton = rootView.findViewById(R.id.btnSilenceAutoStop)

    // Post-processing toggle UI
    val ppToggleRow: View = rootView.findViewById(R.id.ppToggleRow)
    val btnPpFix: ImageButton = rootView.findViewById(R.id.btnPpFix)
    val btnPpShorten: ImageButton = rootView.findViewById(R.id.btnPpShorten)
    val btnPpEmoji: ImageButton = rootView.findViewById(R.id.btnPpEmoji)
    val btnPpRhyme: ImageButton = rootView.findViewById(R.id.btnPpRhyme)
    val btnPpTerminal: ImageButton = rootView.findViewById(R.id.btnPpTerminal)
    private val ppTerminalSpacer: View = rootView.findViewById(R.id.ppTerminalSpacer)
    val btnPpTranslate: Button = rootView.findViewById(R.id.btnPpTranslate)

    // Dictation language key (bottom row, left of space) — only shown when the user configured
    // more than one language to dictate in.
    val btnQuestion: Button = rootView.findViewById(R.id.btnQuestion)
    val btnLanguage: Button = rootView.findViewById(R.id.btnLanguage)
    private val languageSpacer: View = rootView.findViewById(R.id.languageSpacer)
    private val btnEnter: ImageButton = rootView.findViewById(R.id.btnEnter)
    private var voiceBlocked = false
    private var captureLoading = false

    val animator = InputPanelAnimator(
        wave1 = rootView.findViewById(R.id.ripple1),
        wave2 = rootView.findViewById(R.id.ripple2)
    )

    var currentPhase: InputPhase = InputPhase.Ready
        private set

    private var currentQueueCount: Int = 0
    private var cancellableWork = false
    private var currentProcessingPhase: ProcessingQueue.ProcessingPhase = ProcessingQueue.ProcessingPhase.TRANSCRIBING
    private val speechStatus = SpeechRouteStatus()

    init {
        ViewCompat.setAccessibilityDelegate(btnSilenceAutoStop, object : AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = ToggleButton::class.java.name
                info.isCheckable = true
                info.isChecked = host.isSelected
            }
        })
        // The same status view moves between the full panel and the compact terminal row.
        statusText.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) refreshIdleStatus()
        }
        renderSilenceAutoStop(false)
    }

    private var displayedSeconds = -1L

    // PCM already reports at regular intervals, including silence. A separate repeating
    // callback could outlive this keyboard or overwrite a queue message after Stop.
    fun onAmplitude(level: Int) {
        val phase = currentPhase as? InputPhase.Capturing ?: return
        animator.adjustForAmplitude(level)
        if (noticeReset != null) return
        val seconds = phase.secondsAt(SystemClock.elapsedRealtime())
        if (seconds != displayedSeconds) renderRecording(phase, seconds)
    }

    private fun renderRecording(phase: InputPhase.Capturing, seconds: Long) {
        displayedSeconds = seconds
        val status = statusText.context.getString(R.string.status_recording)
        val label = phase.label(status, seconds, statusText.resources.configuration.locales[0])
        val width = statusText.width - statusText.compoundPaddingLeft - statusText.compoundPaddingRight
        // Never add a row or shift a control when minutes gain another digit.
        val next = if (width > 0 && statusText.paint.measureText(label) <= width) label else status
        if (statusText.text.toString() != next) statusText.text = next
    }

    fun transitionTo(phase: InputPhase) {
        currentPhase = phase
        updateModeAvailability()
        // Expose the next action on the microphone itself. Keep queue updates out of live regions.
        btnMic.contentDescription = btnMic.context.getString(
            if (phase is InputPhase.Capturing) R.string.test_stop else R.string.cd_record
        )
        btnMic.setImageResource(if (phase is InputPhase.Capturing) R.drawable.ic_stop_recording else R.drawable.ic_mic)
        if (phase !is InputPhase.Ready) speechStatus.clearResult()
        when (phase) {
            is InputPhase.Ready, is InputPhase.Failed -> {
                applyMicAlpha()
                btnMic.setBackgroundResource(R.drawable.mic_button_bg)
                btnMic.visibility = View.VISIBLE
                animator.haltPulse()
                if (phase is InputPhase.Failed) displayError(phase.reasonRes) else applyQueueState()
            }
            is InputPhase.Capturing -> {
                applyMicAlpha()
                clearNotice()
                renderRecording(phase, phase.secondsAt(SystemClock.elapsedRealtime()))
                btnMic.setBackgroundResource(R.drawable.mic_button_recording)
                btnMic.visibility = View.VISIBLE
                progressBar.visibility = View.GONE
                animator.beginPulse()
            }
        }
        applyCancelVisibility()
    }

    /** The queue includes parked work and recordings waiting for their settings to load. */
    fun updateCancellableWork(available: Boolean) {
        cancellableWork = available
        applyCancelVisibility()
    }

    private fun applyCancelVisibility() {
        btnCancel.visibility = if (currentPhase is InputPhase.Capturing || cancellableWork) {
            View.VISIBLE
        } else View.GONE
    }

    fun updateQueueCount(count: Int) {
        currentQueueCount = count
        // Update badge
        if (count > 0) {
            queueBadge.text = count.toString()
            queueBadge.visibility = View.VISIBLE
        } else {
            queueBadge.visibility = View.GONE
        }
        val result = speechStatus.onQueueCountChanged(count)
        if (currentPhase is InputPhase.Ready) {
            applyQueueState(result)
        }
    }

    /** Show/hide the "resend failed recordings" button and its count badge. */
    fun updateFailedCount(count: Int) {
        if (count > 0) {
            retryBadge.text = count.toString()
            retryFrame.visibility = View.VISIBLE
        } else {
            retryFrame.visibility = View.GONE
        }
    }

    fun updateProcessingPhase(phase: ProcessingQueue.ProcessingPhase) {
        currentProcessingPhase = phase
        if (currentPhase is InputPhase.Ready && currentQueueCount > 0) {
            applyQueueState()
        }
    }

    fun updateSpeechRoute(route: SpeechRoute?) {
        if (speechStatus.route == route) return
        speechStatus.route = route?.takeUnless { it.completed && (currentPhase !is InputPhase.Ready || voiceBlocked) }
        // A successful delivery precedes the final queue count. Wait for it before showing a result.
        if (route?.completed != true && currentPhase is InputPhase.Ready &&
            currentQueueCount > 0 && noticeReset == null
        ) applyQueueState()
    }

    fun showEmptyLocalDictation() {
        if (voiceBlocked || currentPhase !is InputPhase.Ready || !statusText.isShown || noticeReset != null) return
        showNotice(statusText.context.getString(R.string.status_no_text_recognized),
            durationMs = 1800L, kind = Notice.SPEECH_RESULT)
    }

    fun clearSpeechResult() {
        speechStatus.clearResult()
        if (noticeShowing(Notice.SPEECH_RESULT)) {
            clearNotice()
            if (currentPhase is InputPhase.Ready) applyQueueState()
        }
    }

    internal fun renderDictationMode(options: DictationModes) {
        if (modes == options) return
        modes = options
        recipientLabel = null
        if (options.localRecipient == null || options.editingGrant != displayedConsent) {
            displayedConsent = null
            if (noticeKind == Notice.RECIPIENT) clearNotice()
        }
        // A language shortcut can change the model without changing the mode.
        if (currentPhase is InputPhase.Ready && noticeReset == null) applyQueueState()
        modeKey.visibility = if (options.canSwitch) View.VISIBLE else View.GONE
        if (!options.canSwitch) return

        // The icon always describes the current destination. Only the menu can change it.
        val context = modeKey.context
        val title = context.getString(if (options.local) R.string.guide_device else R.string.guide_remote)
        val current = if (options.local) options.model else options.server
        val detail = current ?: if (options.loading) "…" else context.getString(R.string.mode_setup)
        modeKey.setImageResource(if (options.local) R.drawable.ic_dictation_phone else R.drawable.ic_guide_cloud)
        val editing = options.textRecipient?.takeIf { options.local }?.let {
            context.getString(R.string.local_edit_route, it) + ". "
        }.orEmpty()
        modeKey.contentDescription = "$title · $detail. " + editing + context.getString(R.string.guide_change)
        ViewCompat.setTooltipText(modeKey, modeKey.contentDescription)
        updateModeAvailability()
    }

    private fun updateModeAvailability() {
        modeKey.isEnabled = modes?.loading == false && currentPhase !is InputPhase.Capturing && !voiceBlocked
        modeKey.alpha = if (modeKey.isEnabled) 1f else .45f
    }

    private fun applyQueueState(result: SpeechRoute? = null) {
        progressBar.visibility = if (currentQueueCount > 0) View.VISIBLE else View.GONE
        // A route change must not interrupt a confirmation or a password hint.
        if ((speechStatus.route != null || result != null) && noticeReset != null &&
            noticeKind != Notice.SPEECH_RESULT
        ) return
        if (currentQueueCount == 0 && (noticeShowing(Notice.DISCARD_CONFIRM) ||
            noticeShowing(Notice.PASSWORD_FIELD) || (!voiceBlocked && noticeShowing(Notice.SPEECH_RESULT)))
        ) return
        clearNotice()
        if (currentQueueCount > 0 && needsRecipient && !voiceBlocked) {
            // A reopened keyboard can still be processing the previous recording.
            // Keep the queue badge and progress active while showing the next destination.
            showIdleLabel()
        } else if (currentQueueCount > 0) {
            val route = speechStatus.attempt(currentProcessingPhase, voiceBlocked)
            if (route != null) statusText.text = routeText(route)
            else statusText.setText(when (currentProcessingPhase) {
                ProcessingQueue.ProcessingPhase.TRANSCRIBING -> R.string.status_transcribing
                ProcessingQueue.ProcessingPhase.POST_PROCESSING -> R.string.status_postprocessing
            })
        } else if (result != null && !voiceBlocked && statusText.isShown) {
            showNotice(routeText(result), durationMs = 1800L, kind = Notice.SPEECH_RESULT)
        } else if (voiceBlocked) {
            statusText.setText(R.string.status_password_field)
        } else {
            showIdleLabel()
        }
    }

    internal fun refreshIdleStatus() {
        if (currentPhase is InputPhase.Ready && !voiceBlocked && noticeReset == null &&
            (currentQueueCount == 0 || needsRecipient)
        ) {
            showIdleLabel()
        }
    }

    private fun showIdleLabel() {
        val options = modes ?: return statusText.setText(R.string.status_idle)
        val width = statusText.width - statusText.compoundPaddingLeft - statusText.compoundPaddingRight
        val label = options.idleLabel(statusText.context::getString, statusText.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
            width <= 0 || statusText.paint.measureText(it) <= width
        }
        if (statusText.text.toString() != label) statusText.text = label

        recipientLabel = label.takeIf { options.localRecipient != null }
    }

    /** Keep the icon next to its translated label even in the centred, compact and RTL layouts. */
    private fun routeText(route: SpeechRoute): CharSequence {
        val context = statusText.context
        val label = context.getString(if (route.isBackup) R.string.speech_route_backup else R.string.speech_route_primary)
        val text = if (route.completed) label else "$label · ${context.getString(R.string.status_transcribing)}"
        val iconId = if (route.isBackup) R.drawable.ic_speech_backup else R.drawable.ic_speech_primary
        val icon = ContextCompat.getDrawable(context, iconId) ?: return text
        val size = (statusText.textSize * 0.9f).toInt()
        icon.setBounds(0, 0, size, size)
        return SpannableString(" \u00A0$text").apply {
            setSpan(ImageSpan(icon, ImageSpan.ALIGN_BASELINE), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /**
     * In a password field the mic is dimmed and the idle line says why. A recording that was
     * already running keeps its normal look, so it can still be stopped.
     */
    fun setVoiceBlocked(blocked: Boolean) {
        if (voiceBlocked == blocked) return
        voiceBlocked = blocked
        updateModeAvailability()
        applyMicAlpha()
        if (blocked) speechStatus.clearResult()
        if (currentPhase is InputPhase.Ready) {
            if (noticeKind == Notice.PASSWORD_FIELD || noticeKind == Notice.SPEECH_RESULT) clearNotice()
            if (noticeReset == null) applyQueueState()
        }
    }

    fun setCaptureLoading(loading: Boolean) {
        captureLoading = loading
        applyMicAlpha()
    }

    private fun applyMicAlpha() {
        val capturing = currentPhase is InputPhase.Capturing
        btnMic.isEnabled = !captureLoading || capturing
        btnMic.alpha = if ((voiceBlocked || captureLoading) && !capturing) 0.4f else 1f
    }

    fun updateSendAvailability(sendVisible: Boolean, enterVisible: Boolean) {
        btnSend.isEnabled = sendVisible
        btnSend.visibility = if (sendVisible) View.VISIBLE else View.INVISIBLE
        btnEnter.isEnabled = enterVisible
        btnEnter.visibility = if (enterVisible) View.VISIBLE else View.INVISIBLE
    }

    /**
     * The Enter key shows what it will do in this field (see [EditorField.enter]). Where it runs an
     * action in a multi-line field, long-press types the new line instead, and TalkBack says so.
     */
    fun updateEnterKey(enter: EditorField.Enter, newLineOnLongPress: Boolean) {
        val context = btnEnter.context
        val (icon, description) = when {
            enter !is EditorField.Enter.Action -> R.drawable.ic_enter to context.getString(R.string.cd_enter)
            enter.label != null -> R.drawable.ic_action_go to enter.label.toString()
            else -> when (enter.id) {
                EditorInfo.IME_ACTION_GO -> R.drawable.ic_action_go to context.getString(R.string.cd_action_go)
                EditorInfo.IME_ACTION_SEARCH -> R.drawable.ic_action_search to context.getString(R.string.cd_action_search)
                EditorInfo.IME_ACTION_SEND -> R.drawable.ic_send to context.getString(R.string.cd_send)
                EditorInfo.IME_ACTION_NEXT -> R.drawable.ic_action_next to context.getString(R.string.cd_action_next)
                EditorInfo.IME_ACTION_PREVIOUS -> R.drawable.ic_action_previous to context.getString(R.string.cd_action_previous)
                EditorInfo.IME_ACTION_DONE -> R.drawable.ic_action_done to context.getString(R.string.cd_action_done)
                else -> R.drawable.ic_enter to context.getString(R.string.cd_enter)
            }
        }
        btnEnter.setImageResource(icon)
        btnEnter.contentDescription = description
        btnEnter.isLongClickable = newLineOnLongPress
        ViewCompat.replaceAccessibilityAction(
            btnEnter, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK,
            if (newLineOnLongPress) context.getString(R.string.cd_new_line) else null, null
        )
    }

    fun displayError(@StringRes reasonRes: Int) {
        clearNotice()
        val context = statusText.context
        statusText.text = context.getString(R.string.status_error, context.getString(reasonRes))
    }

    private var noticeReset: Runnable? = null
    private var noticeKind: Notice? = null

    /** Any other status write ends the notice, so [noticeShowing] means the text is really on screen. */
    private fun clearNotice() {
        noticeReset?.let { statusText.removeCallbacks(it) }
        noticeReset = null
        noticeKind = null
    }

    /**
     * Show a transient line in the status area (confirmations, hints) and fall back to the
     * regular status after [durationMs], unless a recording started meanwhile. [kind] marks the
     * notices that something later asks about.
     */
    fun showNotice(text: CharSequence, durationMs: Long = 4000L, kind: Notice? = null) {
        clearNotice()
        statusText.text = text
        val reset = Runnable {
            noticeReset = null
            noticeKind = null
            if (currentPhase is InputPhase.Ready) applyQueueState()
        }
        noticeReset = reset
        noticeKind = kind
        statusText.postDelayed(reset, durationMs)
    }

    /**
     * Whether that particular notice is on screen. Two-step confirmations ask for their own
     * notice, so an unrelated one (the password hint, say) can never arm them.
     */
    fun noticeShowing(kind: Notice): Boolean = noticeReset != null && noticeKind == kind

    fun showPasswordFieldNotice() {
        showNotice(statusText.context.getString(R.string.status_password_field), kind = Notice.PASSWORD_FIELD)
    }

    fun showPostProcessingButtons(show: Boolean) {
        ppToggleRow.visibility = if (show) View.VISIBLE else View.GONE
    }

    fun updateToggleAppearance(button: ImageButton, active: Boolean) {
        val context = button.context
        if (active) {
            button.setBackgroundResource(R.drawable.toggle_key_bg_active)
            button.imageTintList = ContextCompat.getColorStateList(context, R.color.white)
        } else {
            button.setBackgroundResource(R.drawable.toggle_key_bg)
            button.imageTintList = ContextCompat.getColorStateList(context, R.color.key_text)
        }
    }

    /** The timer only toggles endpointing; its pause duration belongs in settings. */
    fun renderSilenceAutoStop(enabled: Boolean) {
        btnSilenceAutoStop.isSelected = enabled
        updateToggleAppearance(btnSilenceAutoStop, enabled)
        btnSilenceAutoStop.setContentDescription(btnSilenceAutoStop.context.getString(
            if (enabled) R.string.cd_silence_auto_stop_on else R.string.cd_silence_auto_stop_off
        ))
        ViewCompat.setTooltipText(btnSilenceAutoStop, btnSilenceAutoStop.contentDescription)
    }

    fun showTerminalButton(show: Boolean) {
        val visibility = if (show) View.VISIBLE else View.GONE
        btnPpTerminal.visibility = visibility
        ppTerminalSpacer.visibility = visibility
    }

    fun updateClipboard(text: String?) {
        if (text.isNullOrBlank()) {
            clipboardBar.visibility = View.GONE
            clipboardText.text = ""
        } else {
            clipboardText.text = text
            clipboardBar.visibility = View.VISIBLE

            // Reset bar to full width first so we can measure the maximum available space,
            // then shrink to content width if the text is short enough.
            val barParams = clipboardBar.layoutParams as ConstraintLayout.LayoutParams
            val textParams = clipboardText.layoutParams as LinearLayout.LayoutParams
            barParams.width = 0 // match constraints = full available width
            textParams.width = 0
            textParams.weight = 1f
            clipboardBar.layoutParams = barParams
            clipboardText.layoutParams = textParams

            clipboardBar.post {
                // Never retain an old editor's clipboard text in a pending layout callback.
                if (clipboardBar.visibility != View.VISIBLE) return@post
                val current = clipboardText.text
                val textWidth = clipboardText.paint.measureText(current, 0, current.length)
                val density = clipboardBar.resources.displayMetrics.density
                val iconWidth = 18 * density // 18dp icon
                val textMargin = 8 * density // 8dp marginStart on text
                val paddingH = clipboardBar.paddingStart + clipboardBar.paddingEnd
                val contentWidth = (iconWidth + textMargin + textWidth + paddingH).toInt()

                val bp = clipboardBar.layoutParams as ConstraintLayout.LayoutParams
                val tp = clipboardText.layoutParams as LinearLayout.LayoutParams
                if (contentWidth < clipboardBar.width) {
                    // Content fits — shrink bar and center it
                    bp.width = ConstraintLayout.LayoutParams.WRAP_CONTENT
                    tp.width = ViewGroup.LayoutParams.WRAP_CONTENT
                    tp.weight = 0f
                } else {
                    // Content overflows — fill available space, ellipsize
                    bp.width = 0 // match constraints
                    tp.width = 0
                    tp.weight = 1f
                }
                clipboardBar.layoutParams = bp
                clipboardText.layoutParams = tp
            }
        }
    }

    /**
     * Shows the dictation-language key labelled with [code]. Hidden entirely when [visible] is
     * false (a single configured language) so the space bar keeps its full width.
     */
    fun updateLanguageKey(code: String, visible: Boolean) {
        val visibility = if (visible) View.VISIBLE else View.GONE
        btnLanguage.visibility = visibility
        languageSpacer.visibility = visibility
        btnQuestion.text = TranscriptionLocale.questionMark(code)
        if (visible) btnLanguage.text = TranscriptionLocale.shortLabel(code)
    }

    /**
     * Labels the toggle "→EN": the arrow (a drawable, so it mirrors in RTL) marks a target
     * language, unlike the language key's bare "RU", which is the language being dictated.
     * Long-press and TalkBack both say "Translate into English".
     */
    fun updateTranslateToggle(active: Boolean, langCode: String) {
        btnPpTranslate.text = TranscriptionLocale.shortLabel(langCode)
        val context = btnPpTranslate.context
        val description = context.getString(
            R.string.pp_translate_into,
            TranscriptionLocale.displayNameIn(langCode, context.resources.configuration.locales[0])
        )
        btnPpTranslate.contentDescription = description
        ViewCompat.setTooltipText(btnPpTranslate, description)
        val textColor: Int
        if (active) {
            btnPpTranslate.setBackgroundResource(R.drawable.toggle_key_bg_active)
            textColor = ContextCompat.getColor(context, R.color.white)
        } else {
            btnPpTranslate.setBackgroundResource(R.drawable.toggle_key_bg)
            textColor = ContextCompat.getColor(context, R.color.key_text)
        }
        btnPpTranslate.setTextColor(textColor)
        btnPpTranslate.compoundDrawableTintList = ColorStateList.valueOf(textColor)
    }
}

/** Only the last successfully delivered item may briefly replace the idle hint. */
internal class SpeechRouteStatus {
    var route: SpeechRoute? = null

    fun attempt(phase: ProcessingQueue.ProcessingPhase, voiceBlocked: Boolean): SpeechRoute? =
        route?.takeIf { !it.completed && !voiceBlocked && phase == ProcessingQueue.ProcessingPhase.TRANSCRIBING }

    fun onQueueCountChanged(count: Int): SpeechRoute? {
        val current = route ?: return null
        if (count == 0 || current.completed) route = null
        return current.takeIf { count == 0 && it.completed }
    }

    fun clearResult() {
        if (route?.completed == true) route = null
    }
}
