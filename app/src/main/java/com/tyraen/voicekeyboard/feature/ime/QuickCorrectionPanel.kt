package com.tyraen.voicekeyboard.feature.ime

import android.annotation.SuppressLint
import android.content.res.Configuration
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.KeyEvent
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.tyraen.voicekeyboard.BuildConfig
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.feature.ime.glide.GlideLayouts
import com.tyraen.voicekeyboard.feature.ime.glide.GlidePack
import com.tyraen.voicekeyboard.feature.ime.glide.GlidePoint
import com.tyraen.voicekeyboard.feature.ime.glide.GlideSurface
import com.tyraen.voicekeyboard.feature.ime.glide.GlideTyping
import com.tyraen.voicekeyboard.core.config.AdvancedPreferences
import com.tyraen.voicekeyboard.core.locale.InterfaceLanguageManager
import kotlin.math.abs
import kotlin.math.min

/** Direct keys live in our IME window, keeping the destination editor connection intact. */
class QuickCorrectionPanel(
    private val root: FrameLayout,
    private val getInputConnection: () -> InputConnection?,
    private val getInputType: () -> Int,
    private val getImeOptions: () -> Int = { 0 },
    private val getDictationLanguages: () -> List<String>,
    private val isTerminalTarget: () -> Boolean,
    private val onEnter: () -> Unit,
    private val onEdit: () -> Unit,
    private val onShown: (Boolean) -> Unit,
    private val onNotice: (String) -> Unit
) {
    private enum class Page { KEYS, LAYOUTS, CHARACTERS }

    private val context = root.context
    private val keystrokes = KeystrokeDispatcher { connection() }
    private val preferences = AdvancedPreferences(context)
    private fun savedLayout(): QuickCorrectionLayout {
        val ui = InterfaceLanguageManager.resolveActive(context)
        if (!BuildConfig.GLIDE_PREVIEW) return QuickCorrectionLayouts.initial(preferences.quickCorrectionLayout, ui)
        return GlideLayouts.resolve(preferences.typingLayouts.currentCode)
            ?: GlideLayouts.resolve(if (GlideLayouts.supports(ui)) ui else "en")!!
    }
    private var layout = savedLayout()
    private val shift = LetterShift()
    private val uppercase get() = shift.uppercase
    private val letterKeys = mutableListOf<Pair<Button, String>>()
    private var shiftKey: ImageButton? = null
    private var paintedShift: Int? = null
    private val updateShift = Runnable { refreshShift() }
    private var symbols = false
    private var page = Page.KEYS
    private var destroyed = false
    private var ownAccessibilityState: Int? = null
    private val accessibilityState = HashMap<View, Int>()
    private var instructionEditor: EditText? = null
    private var instructionConnection: InputConnection? = null
    private var instructionParent: ViewGroup? = null
    private var instructionIndex = -1
    private var instructionParams: ViewGroup.LayoutParams? = null
    private var instructionDone: (() -> Unit)? = null
    private var alternativesPopup: PopupWindow? = null
    private var alternativesAnchor: View? = null
    private var alternativeButtons: List<Button> = emptyList()
    private val instructionHost = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val language = KeyButton(15f)
    private val close = ImageButton(context)
    internal var onClipboard: (() -> Unit)? = null
    internal var clipboardHistoryAvailable: Boolean = false
        set(value) {
            field = value
            updateClipboardButton()
        }
    private val clipboard = ImageButton(context)
    private val saveClip = ImageButton(context)
    private var saveEdit: (() -> Unit)? = null
    private var searchResults: View? = null
    val isClipboardEdit get() = saveEdit != null || searchResults != null
    private val paste = ImageButton(context)
    private val more = ImageButton(context)
    private val header = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val glide: GlideTyping? = if (BuildConfig.GLIDE_PREVIEW) GlideTyping(
        openDictionary = { code -> GlidePack.read(context.assets.open("glide/$code.gld")) },
        openPairs = { code -> GlidePack.read(context.assets.open("glide/$code-pairs.gld")) },
        connection = ::connection,
        getImeOptions = getImeOptions,
        canReadContext = ::canReadContext,
        allowed = ::canInsertGlide,
        showChoices = ::showChoices,
        unavailable = { onNotice(context.getString(R.string.qc_editor_unavailable)) }
    ) else null
    private val choices = LinearLayout(context).apply {
        id = R.id.quickCorrectionSuggestions
        orientation = LinearLayout.HORIZONTAL
        visibility = View.GONE
    }
    private val switchLanguage = KeyButton(14f).apply {
        id = R.id.btnQuickCorrectionSwitchLayout
        setOnLongClickListener { showLayouts(); true }
    }
    val dictationKey: Button = KeyButton(14f).apply {
        id = R.id.btnLetterDictationLanguage
        visibility = View.GONE
        setBackgroundResource(R.drawable.correction_control_key)
    }
    val microphone: View get() = close
    private var voiceCode: String? = null
    private var recording = false
    private val draft = LiveDraftPanel(context, singleLine = true)
    private val recordingLabel = KeyButton(15f).apply {
        setText(R.string.status_recording)
        isClickable = false
        isFocusable = false
        visibility = View.GONE
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val body: LinearLayout = (if (glide != null) {
        GlideSurface(context, ::strokeLayout, onEdit, ::stroke)
    } else LinearLayout(context)).apply {
        id = R.id.quickCorrectionKeys
        orientation = LinearLayout.VERTICAL
        // Physical key positions do not mirror when the interface language is right-to-left.
        layoutDirection = View.LAYOUT_DIRECTION_LTR
    }
    private val footer = FrameLayout(context).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR }
    private val scroll = ScrollView(context).apply {
        isFillViewport = false
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(body, FrameLayout.LayoutParams(-1, -2))
    }
    private val overlay = object : LinearLayout(context) {
        private var touching = false
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> touching = true
                MotionEvent.ACTION_POINTER_DOWN -> if (close.isPressed) return true
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> touching = false
            }
            return super.dispatchTouchEvent(event)
        }

        fun endTouches() {
            if (touching) {
                val cancel = MotionEvent.obtain(0, 0, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
                try { dispatchTouchEvent(cancel) } finally { cancel.recycle() }
            }
            cancelPendingInputEvents()
        }
    }.apply {
        id = R.id.quickCorrectionOverlay
        orientation = LinearLayout.VERTICAL
        setPadding(dp(4), dp(4), dp(4), dp(6))
        setBackgroundColor(ContextCompat.getColor(context, R.color.keyboard_bg))
        visibility = View.GONE
        elevation = dp(12).toFloat()
        isClickable = true
    }

    val visible: Boolean get() = overlay.visibility == View.VISIBLE
    val isInstructionMode: Boolean get() = instructionEditor != null

    private val compactHeight: Boolean
        get() = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE ||
            context.resources.configuration.screenHeightDp in 1..449
    private val keyHeight: Int get() = dp(if (compactHeight) 42 else 48)
    private val omitDigits get() = glide != null && (compactHeight || layout.code == "hi") && !isInstructionMode &&
        !symbols && GlideLayouts.supports(layout.code)
    private val headerHeight: Int get() = dp(if (compactHeight) 42 else 48)
    private val rowGap: Int get() = dp(4)

    init {
        language.apply {
            id = R.id.btnQuickCorrectionLayout
            setBackgroundResource(R.drawable.correction_control_key)
            setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_section_expand, 0)
            compoundDrawablePadding = dp(4)
            setPadding(dp(8), 0, dp(8), 0)
            setOnClickListener { if (page == Page.LAYOUTS) render() else showLayouts() }
        }
        header.addView(recordingLabel, LinearLayout.LayoutParams(0, -1, 1f))
        header.addView(draft, LinearLayout.LayoutParams(0, -1, 1f))
        header.addView(language, LinearLayout.LayoutParams(0, -1, 1f))
        if (glide != null) header.addView(choices, LinearLayout.LayoutParams(0, -1, 1f))
        configureHeaderIcon(more, R.id.btnQuickCorrectionCharacters, R.drawable.ic_correction_more,
            R.string.qc_more_characters) { if (page == Page.CHARACTERS) render() else showCharacters() }
        if (glide != null) {
            switchLanguage.setBackgroundResource(R.drawable.correction_control_key)
            header.addView(switchLanguage, LinearLayout.LayoutParams(dp(48), -1).apply { marginStart = dp(4) })
        }
        // Only the weighted layout picker (or suggestions) yields space. Keep the
        // language shortcut next to the microphone and the other keys in place.
        configureHeaderIcon(clipboard, R.id.btnTypingClipboard, R.drawable.ic_paste,
            R.string.clipboard_history_title) { onClipboard?.invoke() }
        if (glide != null) {
            header.addView(dictationKey, LinearLayout.LayoutParams(dp(48), -1).apply { marginStart = dp(8) })
        }
        configureHeaderIcon(saveClip, R.id.btnSaveClip, R.drawable.ic_save,
            R.string.dictionary_save) { saveEdit?.invoke() }
        configureHeaderIcon(paste, R.id.btnQuickCorrectionPaste, R.drawable.ic_paste,
            android.R.string.paste) {
            if (!isInstructionMode) onEdit()
            keystrokes.pasteFromClipboard(context, !isInstructionMode && isTerminalTarget())
        }
        configureHeaderIcon(close, R.id.btnQuickCorrectionClose, R.drawable.ic_close,
            R.string.qc_return_to_voice) { finishEditing() }
        overlay.addView(header, LinearLayout.LayoutParams(-1, headerHeight).apply { bottomMargin = rowGap })
        overlay.addView(instructionHost, LinearLayout.LayoutParams(-1, -2))
        overlay.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        overlay.addView(footer, LinearLayout.LayoutParams(-1, keyHeight))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -2))
        render()
    }

    private fun configureHeaderIcon(button: ImageButton, viewId: Int, drawable: Int, label: Int, action: () -> Unit) {
        button.apply {
            id = viewId
            setImageResource(drawable)
            imageTintList = ContextCompat.getColorStateList(context, R.color.key_text)
            backgroundTintList = null
            setBackgroundResource(R.drawable.correction_control_key)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(12), dp(10), dp(12), dp(10))
            contentDescription = context.getString(label)
            ViewCompat.setTooltipText(this, contentDescription)
            setOnClickListener { action() }
        }
        header.addView(button, LinearLayout.LayoutParams(dp(48), -1).apply { marginStart = dp(4) })
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density + .5f).toInt()

    fun toggle() { if (visible) hide() else show() }

    /** A held key belongs to the editor that received its initial touch. */
    fun stopRepeatingKeys() {
        overlay.endTouches()
        keystrokes.stopBackspaceRepeat()
        dismissAlternatives()
        resetGlide()
    }

    /** A transcript in the same editor must keep active touches and queued gestures. */
    fun finishComposition(): Boolean = glide?.finishComposition() != false

    fun resetGlide() {
        (body as? GlideSurface)?.cancelStroke()
        glide?.reset()
    }

    fun onSelection(start: Int, end: Int, from: Int, to: Int) {
        glide?.selection(start, end, from, to)
        if (visible && !isInstructionMode) scheduleShift()
    }

    /** Input may restart without dismissing this view, including on a password field. */
    fun onEditorReady() {
        shift.reset()
        if (visible) refreshShift()
    }

    private fun canReadContext(): Boolean = visible && glide != null && !isInstructionMode &&
        SentenceCapitalization.allowed(getInputType(), getImeOptions(), isTerminalTarget())

    private fun autoCase() = layout.hasCase && layout.code != "zh" &&
        canReadContext() && preferences.capitalizeSentences

    private fun sentenceStart(): Boolean = try {
        SentenceCapitalization.shouldCapitalize(
            connection()?.getTextBeforeCursor(SentenceCapitalization.WINDOW, 0)
        )
    } catch (_: RuntimeException) {
        false
    }

    private fun scheduleShift() {
        if (glide == null || !visible || page != Page.KEYS || symbols || !shift.automatic) return
        overlay.removeCallbacks(updateShift)
        overlay.post(updateShift)
    }

    private fun refreshShift() {
        if (!visible || page != Page.KEYS || symbols) return
        if (shift.automatic) shift.sentenceStart = autoCase() && sentenceStart()
        paintShift()
    }

    // Never rebuild the panel on a cursor callback: another finger may already be down.
    private fun paintShift() {
        val button = shiftKey ?: return
        val icon = if (shift.locked) R.drawable.ic_correction_caps_lock else R.drawable.ic_correction_shift
        if (button.isSelected == uppercase && paintedShift == icon) return
        paintedShift = icon
        button.setImageResource(icon)
        button.isSelected = uppercase
        button.imageTintList = ContextCompat.getColorStateList(context, if (uppercase) R.color.white else R.color.key_text)
        for ((key, raw) in letterKeys) {
            val label = QuickCorrectionLayouts.label(layout.letter(raw, uppercase))
            if (key.text != label) key.text = label
        }
    }

    private fun consumeShift() {
        shift.consume()
        if (page == Page.KEYS && !symbols) paintShift()
    }

    private fun canInsertGlide() = visible && !isInstructionMode && preferences.gestureTyping &&
        GlideTyping.accepts(getInputType(), isTerminalTarget())

    private fun canGlide() = page == Page.KEYS && !symbols &&
        GlideLayouts.supports(layout.code) && canInsertGlide()

    private fun strokeLayout(): QuickCorrectionLayout? = layout.takeIf {
        canGlide() && alternativesPopup == null &&
            !scroll.canScrollVertically(-1) && !scroll.canScrollVertically(1)
    }

    private fun stroke(points: List<GlidePoint>) {
        if (!canGlide()) return
        glide?.stroke(layout, points, shift.forcedUpper, shift.locked,
            autoCase = shift.automatic && autoCase(), forceLower = shift.forcedLower)
        consumeShift()
    }

    fun setDictationKey(code: String?, description: String) {
        voiceCode = code
        dictationKey.text = code?.uppercase()
        dictationKey.contentDescription = description
        updateDictationControls()
        if (visible) footer.findViewById<Button>(R.id.btnQuickCorrectionSpace)?.let(::bindSpaceSwitch)
    }

    private fun updateDictationControls() {
        val show = voiceCode != null && !isInstructionMode
        dictationKey.visibility = if (show) View.VISIBLE else View.GONE
        updateLayoutPicker()
        if (glide == null || !visible || isInstructionMode) return
        // Language preferences can arrive after the initial render. Refresh the target with its label.
        val next = GlideLayouts.quickSwitch(layout.code, preferences.typingLayouts.previousCode,
            getDictationLanguages(), InterfaceLanguageManager.resolveActive(context))
        switchLanguage.setOnClickListener {
            if (next != null) selectLayout(next)
            else if (page == Page.LAYOUTS) render() else showLayouts()
        }
        switchLanguage.contentDescription = if (next == null) context.getString(R.string.qc_choose_layout, layout.nativeName)
            else context.getString(R.string.qc_layouts) + " · " + next.nativeName
        // Don't put two unrelated two-letter abbreviations next to one another.
        if (show || next == null) {
            switchLanguage.text = ""
            switchLanguage.setBackgroundResource(R.drawable.layout_switch_key)
        } else {
            switchLanguage.text = next.code.uppercase()
            switchLanguage.setBackgroundResource(R.drawable.correction_control_key)
        }
    }

    private var transcribing = false

    fun showQueue(count: Int) {
        transcribing = count > 0
        if (!recording && !isInstructionMode && BuildConfig.COMBINED_KEYBOARD) {
            close.imageTintList = ContextCompat.getColorStateList(context,
                if (transcribing) R.color.mic_transcribing else R.color.key_text)
        }
    }

    private var hintGrant: String? = null
    internal var heldRecipient: String? = null
        private set

    /** A tap returns to voice. Only a hold records, so use the existing header during that delay. */
    internal fun showRecipientHint(modes: DictationModes) {
        if (!visible || recording || isInstructionMode) return
        val recipient = modes.localRecipient ?: return
        val grant = modes.editingGrant ?: return
        hintGrant = grant
        heldRecipient = null
        language.visibility = View.GONE
        more.visibility = View.GONE
        choices.visibility = View.GONE
        switchLanguage.visibility = View.GONE
        dictationKey.visibility = View.GONE
        val label = context.getString(R.string.local_edit_target, recipient)
        recordingLabel.text = label
        recordingLabel.visibility = View.VISIBLE
        recordingLabel.doOnPreDraw {
            if (hintGrant == grant && !recording && recordingLabel.fullyShows(label)) heldRecipient = grant
        }
    }

    internal fun clearRecipientHint() {
        if (hintGrant == null) return
        hintGrant = null
        heldRecipient = null
        switchLanguage.visibility = View.VISIBLE
        updateDictationControls()
        if (!recording) {
            recordingLabel.visibility = View.GONE
            restoreHeader()
        }
    }

    private fun restoreHeader(suggestions: Boolean = choices.childCount > 0) {
        choices.visibility = if (suggestions) View.VISIBLE else View.GONE
        language.visibility = if (suggestions) View.GONE else View.VISIBLE
        more.visibility = if (!suggestions && !symbols && layout.extraCharacters.isNotEmpty()) View.VISIBLE else View.GONE
    }

    // Reuse the recording status on short screens so a draft cannot push
    // the bottom row under the space bar or move the held microphone.
    fun showDraft(value: String?): Boolean {
        if (!compactHeight || !visible || !recording) return false
        draft.render(value)
        recordingLabel.visibility = if (draft.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        return true
    }

    fun showRecording(active: Boolean) {
        if (recording == active || !visible || isInstructionMode || !BuildConfig.GLIDE_PREVIEW) return
        recording = active
        clearRecipientHint()
        if (active) recordingLabel.setText(R.string.status_recording) else draft.render(null)
        recordingLabel.visibility = if (active) View.VISIBLE else View.GONE
        dictationKey.isEnabled = !active
        close.setBackgroundResource(if (active) R.drawable.mic_button_recording else R.drawable.correction_control_key)
        close.imageTintList = ContextCompat.getColorStateList(context, when {
            active -> R.color.white
            transcribing -> R.color.mic_transcribing
            else -> R.color.key_text
        })
        if (active) {
            language.visibility = View.GONE
            more.visibility = View.GONE
            choices.visibility = View.GONE
        } else {
            restoreHeader()
        }
    }

    private fun showChoices(words: List<String>) {
        choices.removeAllViews()
        if (recording) return
        if (hintGrant == null) restoreHeader(words.isNotEmpty())
        // Long alternatives should remain readable even when the language selector takes space.
        val clipboardWidth = if (clipboard.visibility == View.VISIBLE) {
            (clipboard.layoutParams as LinearLayout.LayoutParams).run { width + marginStart }
        } else 0
        val cell = (header.width - close.width - switchLanguage.width - clipboardWidth -
            (if (voiceCode == null) 0 else dictationKey.width) - dp(22)) / 3
        if (words.isEmpty()) return
        val measure = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = dp(14).toFloat() }
        // Follow the typing language even when the interface and the letter keys use different scripts.
        choices.layoutDirection = if (GlideLayouts.rightToLeft(layout.code)) View.LAYOUT_DIRECTION_RTL
            else View.LAYOUT_DIRECTION_LTR
        val scrolling = layout.code == "zh" || words.any { measure.measureText(it) > cell }
        val strip = if (scrolling) LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL } else choices
        measure.textSize = dp(18).toFloat()
        for (index in GlideLayouts.suggestionOrder(words.size, scrolling)) {
            val word = words[index]
            val button = keyButton(word, size = if (scrolling) 18f else 16f, control = index == 0) {
                onEdit()
                glide?.replace(word)
            }
            if (index == 0) button.setTypeface(button.typeface, Typeface.BOLD)
            val params = if (scrolling) {
                val width = (dp(20) + measure.measureText(word).toInt()).coerceAtLeast(dp(54))
                LinearLayout.LayoutParams(width, -1).apply { marginEnd = dp(3) }
            } else LinearLayout.LayoutParams(0, -1, 1f).apply { marginEnd = dp(2) }
            strip.addView(button, params)
        }
        if (scrolling) {
            choices.addView(LogicalStartHorizontalScrollView(context).apply {
                addView(strip, FrameLayout.LayoutParams(-2, -1))
            }, LinearLayout.LayoutParams(-1, -1))
        }
    }

    fun show() {
        if (destroyed || visible) return
        // The panel can outlive a settings import.
        layout = savedLayout()
        ownAccessibilityState = overlay.importantForAccessibility
        overlay.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        for (index in 0 until root.childCount) {
            val child = root.getChildAt(index)
            if (child === overlay) continue
            accessibilityState[child] = child.importantForAccessibility
            child.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        overlay.visibility = View.VISIBLE
        shift.reset()
        render()
        overlay.bringToFront()
        root.requestLayout()
        onShown(true)
        language.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
    }

    private fun instructionHeight(): Int = instructionEditor?.let { editor ->
        if (searchResults != null) dp(48) else maxOf(dp(80), editor.lineHeight * 2 + editor.compoundPaddingTop + editor.compoundPaddingBottom)
    } ?: 0

    private fun resize() {
        header.layoutParams.height = headerHeight
        instructionEditor?.layoutParams?.height = instructionHeight()
        // The host measures this foreground sheet by its own content, not the previous panel.
        // Keep the bottom action row pinned while the alphabet scrolls in short windows.
        val displayHeight = context.resources.displayMetrics.heightPixels.coerceAtLeast(1)
        val configuredHeight = context.resources.configuration.screenHeightDp
            .takeIf { it > 0 }?.let(::dp) ?: displayHeight
        // A scrollable alphabet cannot accept swipes. Fit all rows, including the five Hindi rows,
        // when they can keep their minimum key height. Taller pages can still scroll.
        val fit = compactHeight && page == Page.KEYS && !symbols && !isInstructionMode &&
            omitDigits && body.childCount == layout.rows.size
        val available = CorrectionKeyboardGeometry.availableHeight(
            viewport = minOf(displayHeight, configuredHeight),
            constrained = compactHeight,
            editorReserve = dp(if (fit) 64 else 96)
        )
        val resultsHeight = if (searchResults == null) 0 else {
            (available - headerHeight - instructionHeight() - keyHeight * 3).coerceIn(0, dp(116))
        }
        searchResults?.layoutParams?.height = resultsHeight
        val padding = overlay.paddingTop + overlay.paddingBottom
        val fittedHeight = if (fit) CorrectionKeyboardGeometry.fitAlphabetKeys(
            available, padding + headerHeight + (layout.rows.size + 1) * rowGap, keyHeight, dp(34), layout.rows.size
        ) else keyHeight
        if (fit) for (index in 0 until body.childCount) {
            val row = body.getChildAt(index)
            row.layoutParams = row.layoutParams.apply { height = fittedHeight + rowGap }
        }
        footer.layoutParams = footer.layoutParams.apply { height = fittedHeight }
        footer.getChildAt(0)?.let { row ->
            row.layoutParams = row.layoutParams.apply { height = fittedHeight }
        }
        val rows = when {
            glide != null && page == Page.LAYOUTS -> GlideLayouts.count
            symbols -> QuickCorrectionLayouts.symbols.size
            else -> layout.rows.size + if (omitDigits) 0 else 1
        }
        overlay.layoutParams = FrameLayout.LayoutParams(-1, CorrectionKeyboardGeometry.sheetHeight(
            header = headerHeight + rowGap,
            instruction = instructionHeight() + resultsHeight,
            keyRows = rows,
            keyHeight = fittedHeight,
            rowGap = rowGap,
            padding = padding + fittedHeight,
            available = available
        ))
        root.requestLayout()
    }

    /** Temporarily use the same keys for an instruction field without switching Android IMEs. */
    fun showForInstruction(
        editor: EditText,
        onSave: (() -> Unit)? = null,
        results: View? = null,
        onDone: () -> Unit
    ) {
        if (destroyed) return
        hide()
        saveEdit = onSave
        searchResults = results
        instructionEditor = editor
        instructionParent = editor.parent as? ViewGroup
        instructionIndex = instructionParent?.indexOfChild(editor) ?: -1
        instructionParams = editor.layoutParams
        instructionParent?.removeView(editor)
        editor.showSoftInputOnFocus = false
        instructionHost.addView(editor, LinearLayout.LayoutParams(-1, instructionHeight()).apply {
            marginStart = dp(6)
            marginEnd = dp(6)
        })
        if (results != null) instructionHost.addView(results, LinearLayout.LayoutParams(-1, 0))
        instructionDone = onDone
        editor.requestFocus()
        val local = editor.onCreateInputConnection(EditorInfo().apply {
            inputType = editor.inputType
        })
        // A key event sent via the IME window can miss its embedded editor. Dispatch
        // Backspace directly so selection, Unicode deletion and key repeat stay local.
        instructionConnection = if (isClipboardEdit && local != null) {
            object : InputConnectionWrapper(local, false) {
                override fun sendKeyEvent(event: KeyEvent): Boolean =
                    if (event.keyCode == KeyEvent.KEYCODE_DEL) editor.dispatchKeyEvent(event)
                    else super.sendKeyEvent(event)
            }
        } else local
        show()
        editor.setSelection(editor.text.length)
    }

    private fun connection(): InputConnection? =
        if (instructionEditor != null) instructionConnection else getInputConnection()

    private fun finishEditing() {
        val callback = instructionDone
        hide()
        callback?.invoke()
    }

    fun hide() {
        overlay.removeCallbacks(updateShift)
        clearRecipientHint()
        showRecording(false)
        resetGlide()
        val wasVisible = visible
        keystrokes.stopBackspaceRepeat()
        dismissAlternatives()
        overlay.visibility = View.GONE
        ownAccessibilityState?.let { overlay.importantForAccessibility = it }
        ownAccessibilityState = null
        accessibilityState.forEach { (view, state) -> view.importantForAccessibility = state }
        accessibilityState.clear()
        instructionEditor?.let { editor ->
            instructionHost.removeView(editor)
            instructionParent?.let { parent ->
                parent.addView(editor, instructionIndex.coerceIn(0, parent.childCount), instructionParams)
            }
        }
        searchResults?.let { instructionHost.removeView(it) }
        searchResults = null
        saveEdit = null
        instructionEditor = null
        instructionConnection = null
        instructionParent = null
        instructionParams = null
        instructionDone = null
        page = Page.KEYS
        if (wasVisible) onShown(false)
        root.requestLayout()
    }

    fun destroy() {
        hide()
        destroyed = true
        glide?.destroy()
        root.removeView(overlay)
    }

    private fun updateClipboardButton() {
        clipboard.visibility = if (!isInstructionMode && clipboardHistoryAvailable) View.VISIBLE else View.GONE
        updateLayoutPicker()
    }

    private fun updateLayoutPicker() {
        // At 320 dp the five fixed keys leave just 48 dp for the layout name.
        val compact = clipboard.visibility == View.VISIBLE && dictationKey.visibility == View.VISIBLE &&
            context.resources.configuration.screenWidthDp < 384
        if (compact == (language.compoundDrawablesRelative[2] == null)) return
        language.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0,
            if (compact) 0 else R.drawable.ic_section_expand, 0)
        val padding = dp(if (compact) 2 else 8)
        language.setPadding(padding, 0, padding, 0)
    }

    private fun render() {
        letterKeys.clear()
        shiftKey = null
        paintedShift = null
        keystrokes.stopBackspaceRepeat()
        dismissAlternatives()
        page = Page.KEYS
        if (glide != null) {
            updateDictationControls()
            switchLanguage.visibility = if (isInstructionMode) View.GONE else View.VISIBLE
            close.setImageResource(if (isInstructionMode) R.drawable.ic_close else R.drawable.ic_mic)
            if (visible && !symbols && !isInstructionMode && preferences.gestureTyping && GlideLayouts.supports(layout.code)) glide.prepare(layout)
        }
        updateClipboardButton()
        saveClip.visibility = if (saveEdit != null) View.VISIBLE else View.GONE
        paste.visibility = if (isInstructionMode) View.VISIBLE else View.GONE
        more.visibility = if (!symbols && layout.extraCharacters.isNotEmpty()) View.VISIBLE else View.GONE
        close.contentDescription = context.getString(when {
            isClipboardEdit -> android.R.string.cancel
            isInstructionMode -> R.string.qc_done
            BuildConfig.COMBINED_KEYBOARD -> R.string.qc_hold_mic
            else -> R.string.qc_return_to_voice
        })
        // Long press belongs to recording. Accessibility still exposes the full description.
        if (BuildConfig.COMBINED_KEYBOARD) ViewCompat.setTooltipText(close, null)
        else ViewCompat.setTooltipText(close, close.contentDescription)
        language.text = layout.nativeName.substringBefore(" ·")
        language.contentDescription = context.getString(R.string.qc_choose_layout, layout.nativeName)
        body.removeAllViews()
        footer.removeAllViews()

        if (symbols) {
            val rows = QuickCorrectionLayouts.symbols
            rows.forEachIndexed { index, values ->
                addBodyRow(values.map { value -> keyButton(value, size = if (index == 0) 19f else 22f,
                    references = values) { commit(value) } }, 10,
                    rowId = if (index == 0) R.id.quickCorrectionNumberRow else R.id.quickCorrectionLetterRow)
            }
        } else {
            if (!omitDigits) {
                // Keep ASCII digits on the symbols page for addresses and numeric codes.
                val digits = if (layout.code == "fa") QuickCorrectionLayouts.persianDigits
                    else QuickCorrectionLayouts.symbols.first()
                addBodyRow(digits.map { digit -> keyButton(digit, size = 19f, references = digits) { commit(digit) } },
                    10, rowId = R.id.quickCorrectionNumberRow)
            }
            val flankFinalRow = layout.rows.size <= 3
            val columns = CorrectionKeyboardGeometry.columns(layout.rows, flankFinalRow)
            val references = layout.rows.flatten().flatMap { listOf(it, layout.letter(it, true)) }
            layout.rows.forEachIndexed { index, letters ->
                val keys = letters.map { value ->
                    val letter = layout.letter(value, uppercase)
                    keyButton(QuickCorrectionLayouts.label(letter), references = references) { commit(value) }.apply {
                        letterKeys.add(this to value)
                        if (QuickCorrectionAlternatives.forKey(this@QuickCorrectionPanel.layout, value, false).isNotEmpty()) {
                            setOnLongClickListener {
                                showAlternatives(this, QuickCorrectionAlternatives.forKey(
                                    this@QuickCorrectionPanel.layout, value, uppercase))
                                true
                            }
                            setOnTouchListener { view, event -> handleAlternativeTouch(view, event) }
                            ViewCompat.replaceAccessibilityAction(
                                this, AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK,
                                context.getString(R.string.qc_more_characters)
                            ) { view, _ -> view.performLongClick() }
                        }
                    }
                }
                if (flankFinalRow && index == layout.rows.lastIndex) {
                    val side = CorrectionKeyboardGeometry.sideUnits(columns, letters.size)
                    val start = if (layout.hasCase) shiftButton() else moreButton()
                    val backspace = backspaceButton().apply {
                        if (compactHeight) {
                            id = R.id.btnQuickCorrectionInlineBackspace
                            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                        }
                    }
                    addBodyRow(listOf(start) + keys + backspace, columns,
                        listOf(side) + List(keys.size) { 1f } + side)
                } else addBodyRow(keys, columns)
            }
        }
        renderFooter()
        refreshShift()
        resize()
        scroll.scrollTo(0, 0)
    }

    private fun bindSpaceSwitch(space: Button) {
        val languages = getDictationLanguages()
        val next = if (glide != null) GlideLayouts.nextForDictation(layout.code, languages)
            else QuickCorrectionLayouts.nextForDictation(layout.code, languages)
        if (next != null) {
            space.contentDescription = context.getString(R.string.qc_space_switch_hint)
            ViewCompat.setTooltipText(space, space.contentDescription)
            space.setOnLongClickListener {
                selectLayout(next)
                true
            }
        } else {
            space.contentDescription = context.getString(R.string.qc_space)
            ViewCompat.setTooltipText(space, null)
            space.setOnLongClickListener(null)
            space.isLongClickable = false
        }
    }

    private fun renderFooter() {
        val toggle = if (symbols) iconButton(R.drawable.ic_quick_correction, R.string.qc_letters) {
            symbols = false
            render()
        } else keyButton("?123", R.string.qc_symbols, size = 16f, control = true) {
            glide?.leaveLayout()
            symbols = true
            render()
        }
        toggle.id = R.id.btnQuickCorrectionSymbols
        val space = keyButton(layout.nativeName.substringBefore(" ·"), R.string.qc_space, size = 14f) {
            commit(" ")
        }.apply {
            id = R.id.btnQuickCorrectionSpace
            bindSpaceSwitch(this)
        }
        val enter = iconButton(
            if (isInstructionMode && saveEdit == null) R.drawable.ic_action_done else R.drawable.ic_enter,
            if (isInstructionMode && saveEdit == null) R.string.qc_done else R.string.qc_enter
        ) {
            when {
                saveEdit != null -> commit("\n")
                instructionEditor != null -> finishEditing()
                else -> {
                    onEdit()
                    if (glide != null) glide.tap(onEnter) else onEnter()
                }
            }
        }.apply {
            id = R.id.btnQuickCorrectionEnter
            setBackgroundResource(R.drawable.correction_enter_key)
            imageTintList = ContextCompat.getColorStateList(context, R.color.white)
        }
        val commaText = when {
            layout.code == "fa" -> "،"
            glide == null -> ","
            layout.code == "zh" -> "，"
            layout.code == "ar" -> "،"
            else -> ","
        }
        val periodText = when {
            glide == null -> "."
            layout.code == "zh" -> "。"
            layout.code == "hi" -> "।"
            else -> "."
        }
        val comma = keyButton(commaText, size = 20f) { commit(commaText) }
        val period = keyButton(periodText, size = 20f) { commit(periodText) }
        val needsBackspace = symbols || layout.rows.size > 3 || compactHeight
        val keys = mutableListOf<View>(toggle, comma, space)
        val units = mutableListOf(1.5f, 1f, 5f)
        if (layout.code == "fa" && !symbols) {
            // The Persian half-space is a zero-width non-joiner, e.g. می‌روم.
            keys.add(keyButton("نیم‌فاصله", size = 13f) { commit("\u200C") })
            units.add(1.75f)
            units[2] -= 1.75f
        }
        keys.add(period)
        units.add(1f)
        if (needsBackspace) {
            keys.add(backspaceButton())
            units.add(1.25f)
            units[2] -= 1.25f
        }
        keys.add(enter)
        units.add(1.5f)
        footer.addView(KeyboardRow(keys, 10, units, 0).apply { id = R.id.quickCorrectionBottomRow },
            FrameLayout.LayoutParams(-1, keyHeight))
    }

    private fun shiftButton(): ImageButton = iconButton(
        if (shift.locked) R.drawable.ic_correction_caps_lock else R.drawable.ic_correction_shift,
        R.string.qc_shift
    ) {
        shift.tap()
        paintShift()
    }.apply {
        id = R.id.btnQuickCorrectionShift
        shiftKey = this
        isSelected = uppercase
        imageTintList = ContextCompat.getColorStateList(context, if (uppercase) R.color.white else R.color.key_text)
        setOnLongClickListener {
            shift.hold()
            paintShift()
            true
        }
    }

    private fun moreButton() = iconButton(R.drawable.ic_correction_more, R.string.qc_more_characters) {
        showCharacters()
    }

    private fun backspaceButton(): ImageButton = iconButton(R.drawable.ic_backspace, R.string.qc_backspace) {
        keystrokes.deleteBack()
    }.apply {
        id = R.id.btnQuickCorrectionBackspace
        var handledTouch = false
        setOnClickListener { if (!handledTouch && !undoGlide()) keystrokes.deleteBack() }
        setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.isPressed = true
                    keystrokes.startBackspaceRepeat(deleteImmediately = !undoGlide())
                    true
                }
                MotionEvent.ACTION_UP -> {
                    view.isPressed = false
                    keystrokes.stopBackspaceRepeat()
                    handledTouch = true
                    try { view.performClick() } finally { handledTouch = false }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    view.isPressed = false
                    keystrokes.stopBackspaceRepeat()
                    true
                }
                else -> false
            }
        }
    }

    /** Show only characters related to the held key without moving focus out of the editor. */
    private fun showAlternatives(anchor: View, values: List<String>) {
        dismissAlternatives()
        if (!anchor.isAttachedToWindow || values.isEmpty()) return
        val availableWidth = (root.width - dp(8)).coerceAtLeast(dp(32))
        val itemWidth = min(dp(48), (availableWidth / values.size).coerceAtLeast(1))
        val popupWidth = itemWidth * values.size
        val popupHeight = dp(52)
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setBackgroundColor(ContextCompat.getColor(context, R.color.keyboard_bg))
        }
        val labels = values.map(QuickCorrectionLayouts::label)
        val buttons = values.map { value ->
            keyButton(QuickCorrectionLayouts.label(value), references = labels) {
                dismissAlternatives()
                commit(value)
            }.also { row.addView(it, LinearLayout.LayoutParams(itemWidth, popupHeight)) }
        }
        val popup = PopupWindow(row, popupWidth, popupHeight, false).apply {
            setBackgroundDrawable(ColorDrawable(ContextCompat.getColor(context, R.color.keyboard_bg)))
            isOutsideTouchable = true
            isClippingEnabled = true
            elevation = dp(8).toFloat()
        }
        alternativesPopup = popup
        alternativesAnchor = anchor
        alternativeButtons = buttons
        popup.setOnDismissListener {
            anchor.parent?.requestDisallowInterceptTouchEvent(false)
            if (alternativesPopup === popup) {
                alternativesPopup = null
                alternativesAnchor = null
                alternativeButtons = emptyList()
            }
        }
        val anchorLocation = IntArray(2)
        val rootLocation = IntArray(2)
        anchor.getLocationOnScreen(anchorLocation)
        root.getLocationOnScreen(rootLocation)
        val anchorLeft = anchorLocation[0] - rootLocation[0]
        val popupLeft = (anchorLeft + (anchor.width - popupWidth) / 2)
            .coerceIn(0, (root.width - popupWidth).coerceAtLeast(0))
        anchor.parent?.requestDisallowInterceptTouchEvent(true)
        popup.showAsDropDown(anchor, popupLeft - anchorLeft, -anchor.height - popupHeight)
        row.sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
        row.announceForAccessibility(context.getString(R.string.qc_more_characters))
    }

    private fun dismissAlternatives() {
        alternativesPopup?.dismiss()
        alternativesPopup = null
        alternativesAnchor = null
        alternativeButtons = emptyList()
    }

    /** A held key can be released and an option tapped, or the finger can slide to it. */
    private fun handleAlternativeTouch(view: View, event: MotionEvent): Boolean {
        if (alternativesAnchor !== view || alternativesPopup?.isShowing != true) return false
        val target = alternativeButtons.firstOrNull { button ->
            val location = IntArray(2)
            button.getLocationOnScreen(location)
            event.rawX >= location[0] && event.rawX < location[0] + button.width &&
                event.rawY >= location[1] && event.rawY < location[1] + button.height
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> alternativeButtons.forEach { it.isPressed = it === target }
            MotionEvent.ACTION_UP -> {
                view.isPressed = false
                alternativeButtons.forEach { it.isPressed = false }
                view.parent?.requestDisallowInterceptTouchEvent(false)
                target?.performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                view.isPressed = false
                dismissAlternatives()
                return true
            }
        }
        return false
    }

    private fun undoGlide(): Boolean {
        if (!isInstructionMode) onEdit()
        return glide?.undo() == true
    }

    private fun selectLayout(candidate: QuickCorrectionLayout) {
        leaveKeys()
        preferences.typingLayouts = preferences.typingLayouts.select(layout.code, candidate.code)
        layout = if (glide != null) GlideLayouts.resolve(candidate.code)!! else candidate
        shift.reset()
        symbols = false
        render()
    }

    private fun leaveKeys() {
        keystrokes.stopBackspaceRepeat()
        dismissAlternatives()
        (body as? GlideSurface)?.cancelStroke()
        glide?.leaveLayout()
    }

    private fun showLayouts() {
        leaveKeys()
        page = Page.LAYOUTS
        language.text = context.getString(R.string.qc_layouts)
        body.removeAllViews()
        footer.removeAllViews()
        val layouts = if (glide != null) GlideLayouts.ordered(getDictationLanguages())
            else QuickCorrectionLayouts.orderedForDictation(getDictationLanguages())
        layouts.forEach { candidate ->
            val name = if (glide != null && preferences.gestureTyping && GlideLayouts.supports(candidate.code))
                "${candidate.nativeName}  ↝" else candidate.nativeName
            val button = keyButton(name, size = 16f) {
                selectLayout(candidate)
            }
            body.addView(button, LinearLayout.LayoutParams(-1, if (glide != null) keyHeight else dp(50)).apply {
                marginStart = dp(2); marginEnd = dp(2); bottomMargin = rowGap
            })
        }
        body.addView(TextView(context).apply {
            text = context.getString(R.string.qc_layout_limits)
            textSize = 13f
            setTextColor(ContextCompat.getColor(context, R.color.status_text))
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }, LinearLayout.LayoutParams(-1, -2))
        renderReturnFooter()
        resize()
        scroll.scrollTo(0, 0)
    }

    private fun showCharacters() {
        leaveKeys()
        page = Page.CHARACTERS
        body.removeAllViews()
        footer.removeAllViews()
        language.text = context.getString(R.string.qc_more_characters)
        val references = layout.extraCharacters.map { QuickCorrectionLayouts.label(layout.letter(it, uppercase)) }
        layout.extraCharacters.chunked(7).forEach { values ->
            addBodyRow(values.map { key ->
                val value = layout.letter(key, uppercase)
                keyButton(QuickCorrectionLayouts.label(value), references = references) { commit(value); render() }
            }, 7)
        }
        renderReturnFooter()
        resize()
        scroll.scrollTo(0, 0)
    }

    private fun renderReturnFooter() {
        footer.addView(keyButton(context.getString(R.string.qc_letters), size = 16f, control = true) {
            symbols = false
            render()
        },
            FrameLayout.LayoutParams(-1, keyHeight).apply { marginStart = dp(2); marginEnd = dp(2) })
    }

    private fun commit(value: String) {
        if (!isInstructionMode) onEdit()
        val keys = layout
        val letter = !symbols && value.any { it.lowercaseChar() != it.uppercaseChar() }
        val forced = letter && shift.forcedUpper
        val automatic = letter && shift.automatic && autoCase()
        val insert = { text: String ->
            // Resolve automatic case in input order, including taps queued behind a cold gesture.
            val upper = forced || (automatic && !text.startsWith(' ') && canReadContext() && sentenceStart())
            val inserted = try {
                connection()?.commitText(keys.letter(text, upper), 1) == true
            } catch (_: RuntimeException) { false }
            if (!inserted) onNotice(context.getString(R.string.qc_editor_unavailable))
            if (!letter || !inserted) scheduleShift()
        }
        if (glide == null) insert(value) else glide.tap(value, insert, spaceAfterGlide = canReadContext())
        if (letter) consumeShift()
    }

    private fun keyButton(
        label: String, description: Int? = null, size: Float = 22f,
        control: Boolean = false, references: List<String> = listOf(label), onClick: () -> Unit
    ): Button = KeyButton(size, references).apply {
        text = label
        setBackgroundResource(if (control) R.drawable.correction_control_key else R.drawable.correction_letter_key)
        if (description != null) contentDescription = context.getString(description)
        setOnClickListener { onClick() }
    }

    /**
     * The IME uses native widgets with explicit theme colors. Native Button autosizing is
     * unavailable on API 24, so measured font fitting is shared across all supported versions.
     */
    @SuppressLint("AppCompatCustomView")
    private inner class KeyButton(private val desiredSp: Float, private val references: List<String> = emptyList()) :
        Button(context, null, 0) {
        init {
            isAllCaps = false
            transformationMethod = null
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            letterSpacing = 0f
            gravity = Gravity.CENTER
            setSingleLine()
            minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
            setPadding(dp(2), dp(2), dp(2), dp(2))
            backgroundTintList = null
            stateListAnimator = null
            setTextColor(ContextCompat.getColor(context, R.color.key_text))
            textDirection = View.TEXT_DIRECTION_FIRST_STRONG
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight
            val height = MeasureSpec.getSize(heightMeasureSpec) - compoundPaddingTop - compoundPaddingBottom
            val desired = desiredSp * resources.displayMetrics.scaledDensity
            val sample = Paint(paint).apply { textSize = desired }
            val values = references.ifEmpty { listOf(text.toString()) }
            val widest = values.maxOfOrNull { sample.measureText(it) }?.coerceAtLeast(1f) ?: 1f
            val font = sample.fontMetrics
            var fitted = min(desired, desired * width.coerceAtLeast(0) / widest)
            fitted = min(fitted, desired * height.coerceAtLeast(0) / (font.bottom - font.top).coerceAtLeast(1f))
            if (fitted > 0 && abs(textSize - fitted) > .1f) {
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, fitted)
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    private fun iconButton(icon: Int, description: Int, onClick: () -> Unit): ImageButton =
        ImageButton(context).apply {
            setImageResource(icon)
            imageTintList = ContextCompat.getColorStateList(context, R.color.key_text)
            backgroundTintList = null
            stateListAnimator = null
            setBackgroundResource(R.drawable.correction_control_key)
            contentDescription = context.getString(description)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(4), dp(10), dp(4), dp(10))
            setOnClickListener { onClick() }
        }

    private fun addBodyRow(
        keys: List<View>, columns: Int, units: List<Float> = List(keys.size) { 1f },
        rowId: Int = R.id.quickCorrectionLetterRow
    ) {
        body.addView(KeyboardRow(keys, columns, units, rowGap).apply { id = rowId },
            LinearLayout.LayoutParams(-1, keyHeight + rowGap))
    }

    private inner class KeyboardRow(
        keys: List<View>, private val columns: Int, private val units: List<Float>, private val after: Int
    ) : ViewGroup(context) {
        private var bounds = emptyList<CorrectionKeyboardGeometry.KeyBounds>()
        // Only body rows have a trailing gap. Exclude the footer and flanking action buttons.
        private val letters = if (after > 0) {
            keys.indexOfFirst { it is KeyButton }..keys.indexOfLast { it is KeyButton }
        } else IntRange.EMPTY
        init { keys.forEach { addView(it) }; layoutDirection = View.LAYOUT_DIRECTION_LTR }

        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            // Let Android own each pointer, long press and cancellation. The parent sees the
            // original trace for swipe typing, even when the first contact falls in a gap.
            if (bounds.isNotEmpty() && (event.actionMasked == MotionEvent.ACTION_DOWN ||
                    event.actionMasked == MotionEvent.ACTION_POINTER_DOWN)) {
                val x = event.getX(event.actionIndex)
                val target = CorrectionKeyboardGeometry.gapTapX(bounds, x, letters)
                if (target != x) {
                    val press = pressAt(event, target)
                    return try { super.dispatchTouchEvent(press) } finally { press.recycle() }
                }
            }
            return super.dispatchTouchEvent(event)
        }

        private fun pressAt(event: MotionEvent, targetX: Float): MotionEvent {
            if (event.pointerCount == 1) {
                return MotionEvent.obtain(event).apply { offsetLocation(targetX - event.x, 0f) }
            }
            // offsetLocation alone would also move fingers already down on this row.
            val properties = Array(event.pointerCount) { index ->
                MotionEvent.PointerProperties().also { event.getPointerProperties(index, it) }
            }
            val points = Array(event.pointerCount) { index ->
                MotionEvent.PointerCoords().also { event.getPointerCoords(index, it) }
            }
            points[event.actionIndex].x = targetX
            return MotionEvent.obtain(event.downTime, event.eventTime, event.action, event.pointerCount,
                properties, points, event.metaState, event.buttonState, event.xPrecision, event.yPrecision,
                event.deviceId, event.edgeFlags, event.source, event.flags)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val height = MeasureSpec.getSize(heightMeasureSpec)
            bounds = CorrectionKeyboardGeometry.row(width, columns, units, dp(2), dp(4)).keys
            for (index in 0 until childCount) {
                getChildAt(index).measure(MeasureSpec.makeMeasureSpec(bounds[index].width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec((height - after).coerceAtLeast(0), MeasureSpec.EXACTLY))
            }
            setMeasuredDimension(width, height)
        }
        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            for (index in 0 until childCount) {
                val key = bounds[index]
                getChildAt(index).layout(key.left, 0, key.right, getChildAt(index).measuredHeight)
            }
        }
    }
}
