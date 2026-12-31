package com.tyraen.voicekeyboard.feature.ime

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.children
import androidx.core.view.doOnLayout
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.config.SavedActionsPosition
import com.tyraen.voicekeyboard.core.logging.DiagnosticLog
import com.tyraen.voicekeyboard.core.ui.useReadableActionLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The store publishes in capture order. Show the latest dictation above older, full-length cards. */
internal fun List<PendingTranscript>.inPanelOrder(): List<PendingTranscript> = asReversed()

/** Saved results stay inside the keyboard window, so opening them never changes editor focus. */
class PendingTranscriptsPanel(
    private val root: FrameLayout,
    private val store: PendingTranscriptStore,
    private val savedActionsPosition: Flow<SavedActionsPosition>,
    private val isTerminalTarget: () -> Boolean,
    private val onOpening: () -> Unit,
    private val onInsert: (PendingTranscript) -> Boolean,
    private val onNotice: (String) -> Unit
) {
    companion object {
        // UI callbacks and these claims are Main-confined. A view replacement must not make a
        // result insertable again while the preceding view is still committing its removal.
        private val claimedIds = MutableStateFlow<Set<String>>(emptySet())
        private val removalScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }

    private val context = root.context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val frame: FrameLayout = root.findViewById(R.id.pendingTextsFrame)
    private val button: ImageButton = root.findViewById(R.id.btnPendingTexts)
    private val badge: TextView = root.findViewById(R.id.pendingTextsBadge)
    private val title = TextView(context)
    private val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(context).apply {
        isFillViewport = false
        addView(list, FrameLayout.LayoutParams(-1, -2))
    }
    private val overlay = LinearLayout(context).apply {
        id = R.id.pendingTextsOverlay
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(ContextCompat.getColor(context, R.color.keyboard_bg))
        visibility = View.GONE
        elevation = dp(8).toFloat()
        isClickable = true
    }
    private var transcripts = emptyList<PendingTranscript>()
    private var reviewId: String? = null
    private var confirmingDelete: String? = null
    private var actionsPosition = SavedActionsPosition.AUTO
    private val accessibilityState = HashMap<View, Int>()
    private var destroyed = false

    init {
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPaddingRelative(dp(12), 0, 0, 0)
        }
        title.apply {
            textSize = 17f
            setTextColor(ContextCompat.getColor(context, R.color.key_text))
            minHeight = dp(48)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            ViewCompat.setAccessibilityHeading(this, true)
        }
        val close = ImageButton(context).apply {
            id = R.id.btnPendingClose
            setImageResource(R.drawable.ic_close)
            imageTintList = ContextCompat.getColorStateList(context, R.color.key_text)
            setBackgroundResource(R.drawable.borderless_ripple)
            contentDescription = context.getString(R.string.saved_texts_close)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            setOnClickListener { hide() }
        }
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f).apply {
            gravity = Gravity.CENTER_VERTICAL
        })
        title.gravity = Gravity.CENTER_VERTICAL
        header.addView(close, LinearLayout.LayoutParams(dp(48), dp(48)))
        overlay.addView(header, LinearLayout.LayoutParams(-1, -2))
        overlay.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        button.setOnClickListener { show() }
        // A failed initial disk read must not disconnect the badge from later successful saves.
        // Observation lives independently of loading, which the queue can retry when it saves.
        scope.launch {
            store.transcripts.collect { saved ->
                transcripts = saved
                updateBadge()
                if (overlay.visibility == View.VISIBLE) render()
            }
        }
        scope.launch {
            // A damaged preferences file must leave the saved texts accessible.
            savedActionsPosition.catch { emit(SavedActionsPosition.AUTO) }.collect { position ->
                if (actionsPosition != position) {
                    actionsPosition = position
                    if (overlay.visibility == View.VISIBLE) render()
                }
            }
        }
        scope.launch {
            claimedIds.collect {
                if (overlay.visibility == View.VISIBLE) render()
            }
        }
        scope.launch {
            try {
                store.ensureLoaded()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                DiagnosticLog.recordFailure("SavedTexts", "Could not load saved texts", error)
                if (!destroyed) onNotice(context.getString(R.string.saved_texts_action_failed))
            }
        }
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density + 0.5f).toInt()

    private fun updateBadge() {
        val count = transcripts.size
        frame.visibility = if (count == 0) View.GONE else View.VISIBLE
        badge.text = if (count > 99) "99+" else count.toString()
        button.contentDescription = context.getString(R.string.saved_texts_count, count)
        ViewCompat.setTooltipText(button, button.contentDescription)
    }

    /** A new command must never replace a preview already under the user's finger. */
    fun reviewCommand(id: String) {
        if (destroyed || overlay.visibility == View.VISIBLE) return
        transcripts = store.transcripts.value
        if (transcripts.none { it.id == id && it.terminal }) return
        reviewId = id
        show()
    }

    private fun show() {
        if (destroyed || overlay.visibility == View.VISIBLE) return
        onOpening()
        confirmingDelete = null
        for (index in 0 until root.childCount) {
            val child = root.getChildAt(index)
            if (child === overlay) continue
            accessibilityState[child] = child.importantForAccessibility
            child.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        render()
        // Reset only on open. Rebuilding the actions on a card must not jump to the top.
        scroll.scrollTo(0, 0)
        // Compact controls are too short for a scrollable text card plus accessible actions.
        // Expand only this sheet; making it GONE restores the ordinary compact height. An
        // explicit height also keeps MATCH_PARENT from consuming the whole available screen.
        val minimumHeight = dp(240).coerceAtMost(context.resources.displayMetrics.heightPixels)
        overlay.layoutParams = FrameLayout.LayoutParams(-1, maxOf(root.height, minimumHeight))
        overlay.visibility = View.VISIBLE
        overlay.bringToFront()
        title.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
    }

    /** Also used when the keyboard hides: reopening it starts with the dictation controls. */
    fun hide() {
        overlay.visibility = View.GONE
        confirmingDelete = null
        reviewId = null
        accessibilityState.forEach { (view, value) -> view.importantForAccessibility = value }
        accessibilityState.clear()
    }

    private fun render() {
        val review = reviewId
        val visibleItems = if (review == null) transcripts.inPanelOrder() else transcripts.filter { it.id == review }
        if (review != null && visibleItems.isEmpty()) {
            hide()
            return
        }
        title.text = if (review != null) context.getString(R.string.terminal_review)
            else context.getString(R.string.saved_texts_count, transcripts.size)
        // A result can arrive while someone is reading an older card. Keep that card in place
        // if they scrolled down, but let a reader at the top see the new result immediately.
        val anchor = if (overlay.visibility == View.VISIBLE && scroll.scrollY > 0) {
            list.children.firstOrNull { it.bottom > scroll.scrollY }
        } else null
        list.removeAllViews()
        list.setPadding(dp(8), 0, dp(8), dp(8))
        if (transcripts.isEmpty()) {
            list.addView(TextView(context).apply {
                text = context.getString(R.string.saved_texts_empty)
                textSize = 16f
                setPadding(dp(8), dp(12), dp(8), dp(12))
                setTextColor(ContextCompat.getColor(context, R.color.status_text))
            })
            return
        }
        val terminalTarget = isTerminalTarget()
        visibleItems.forEach { transcript ->
            val insertAllowed = transcript.canInsertInto(terminalTarget)
            val card = LinearLayout(context).apply {
                tag = transcript.id
                if (anchor != null && anchor.tag == transcript.id) {
                    val offset = scroll.scrollY - anchor.top
                    doOnLayout { scroll.scrollTo(0, it.top + offset) }
                }
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8), dp(8), dp(8), dp(12))
                setBackgroundResource(R.drawable.key_bg)
            }
            val preview = TextView(context).apply {
                id = R.id.pendingTranscriptText
                if (terminalTarget || transcript.terminal) {
                    typeface = android.graphics.Typeface.MONOSPACE
                    textDirection = View.TEXT_DIRECTION_LTR
                }
                text = transcript.text
                textSize = 16f
                setTextIsSelectable(true)
                setTextColor(ContextCompat.getColor(context, R.color.key_text))
                setPadding(dp(4), 0, dp(4), dp(4))
            }
            card.addView(preview, LinearLayout.LayoutParams(-1, -2))
            if (!insertAllowed) {
                card.addView(TextView(context).apply {
                    setText(R.string.terminal_insert_blocked)
                    setTextColor(ContextCompat.getColor(context, R.color.key_text))
                    setPadding(dp(4), dp(8), dp(4), 0)
                })
            }
            if (confirmingDelete == transcript.id) {
                card.addView(TextView(context).apply {
                    id = R.id.pendingDeletePrompt
                    text = context.getString(R.string.saved_texts_delete_confirm)
                    setTextColor(ContextCompat.getColor(context, R.color.key_text))
                    setPadding(dp(4), dp(8), dp(4), 0)
                })
            }
            val actions = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = when (actionsPosition) {
                    SavedActionsPosition.AUTO -> Gravity.END
                    SavedActionsPosition.LEFT -> Gravity.LEFT
                    SavedActionsPosition.RIGHT -> Gravity.RIGHT
                }
                setPadding(0, dp(8), 0, 0)
            }
            if (confirmingDelete == transcript.id) {
                actions.addView(action(android.R.string.cancel, View.NO_ID, transcript) {
                    confirmingDelete = null
                    render()
                }, actionParams())
                actions.addView(action(R.string.saved_texts_delete, R.id.btnPendingDelete, transcript) {
                    remove(transcript)
                }, actionParams())
            } else {
                val insertButton = if (review != null) {
                    action(R.string.saved_texts_insert, R.id.btnPendingInsert, transcript) { insert(transcript) }
                } else {
                    iconAction(R.string.saved_texts_insert, R.drawable.ic_paste, R.id.btnPendingInsert, transcript) {
                        insert(transcript)
                    }
                }
                if (!insertAllowed) insertButton.isEnabled = false
                actions.addView(insertButton, if (review != null) actionParams() else iconActionParams())
                actions.addView(iconAction(R.string.saved_texts_copy, R.drawable.ic_copy, R.id.btnPendingCopy, transcript) {
                    copy(transcript)
                }, iconActionParams(gapBefore = true))
                actions.addView(iconAction(R.string.saved_texts_delete, R.drawable.ic_delete, R.id.btnPendingDelete, transcript) {
                    confirmingDelete = transcript.id
                    render()
                }, iconActionParams(gapBefore = true))
            }
            card.addView(actions, LinearLayout.LayoutParams(-1, -2))
            list.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
    }

    private fun actionParams() = LinearLayout.LayoutParams(0, -2, 1f).apply {
        marginStart = dp(3)
        marginEnd = dp(3)
    }

    private fun iconActionParams(gapBefore: Boolean = false) =
        LinearLayout.LayoutParams(dp(48), dp(48)).apply {
            if (gapBefore) marginStart = dp(6)
        }

    private fun iconAction(label: Int, icon: Int, viewId: Int, transcript: PendingTranscript, click: () -> Unit) =
        ImageButton(context).apply {
            id = viewId
            contentDescription = context.getString(label)
            ViewCompat.setTooltipText(this, contentDescription)
            setImageResource(icon)
            imageTintList = ContextCompat.getColorStateList(context, R.color.control_key_text)
            backgroundTintList = null
            setBackgroundResource(R.drawable.control_key_bg)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            setPadding(dp(14), dp(14), dp(14), dp(14))
            isEnabled = transcript.id !in claimedIds.value
            setOnClickListener { click() }
        }

    private fun action(label: Int, viewId: Int, transcript: PendingTranscript, click: () -> Unit) =
        Button(context).apply {
            id = viewId
            setText(label)
            isAllCaps = false
            textSize = 14f
            useReadableActionLabel()
            minHeight = dp(48)
            minimumHeight = dp(48)
            minWidth = 0
            minimumWidth = 0
            backgroundTintList = null
            setBackgroundResource(R.drawable.control_key_bg)
            setTextColor(ContextCompat.getColorStateList(context, R.color.control_key_text))
            setPadding(dp(8), dp(8), dp(8), dp(8))
            isEnabled = transcript.id !in claimedIds.value
            setOnClickListener { click() }
        }

    private fun insert(transcript: PendingTranscript) {
        if (overlay.visibility != View.VISIBLE || (reviewId != null && reviewId != transcript.id)) return
        if (!transcript.canInsertInto(isTerminalTarget())) {
            onNotice(context.getString(R.string.terminal_insert_blocked))
            return
        }
        if (!claim(transcript)) return
        val inserted = try {
            onInsert(transcript)
        } catch (error: RuntimeException) {
            release(transcript.id)
            DiagnosticLog.recordFailure("SavedTexts", "Could not insert saved text", error)
            if (!destroyed) onNotice(context.getString(R.string.saved_texts_action_failed))
            return
        }
        if (!inserted) {
            release(transcript.id)
            if (!destroyed) onNotice(context.getString(R.string.saved_texts_insert_failed))
            return
        }
        hide()
        removeClaimed(transcript)
    }

    private fun copy(transcript: PendingTranscript) {
        try {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.saved_texts_title), transcript.text))
            onNotice(context.getString(R.string.saved_texts_copied))
        } catch (error: RuntimeException) {
            DiagnosticLog.recordFailure("SavedTexts", "Could not copy saved text", error)
            onNotice(context.getString(R.string.saved_texts_action_failed))
        }
    }

    private fun remove(transcript: PendingTranscript) {
        if (!claim(transcript)) return
        removeClaimed(transcript)
    }

    private fun claim(transcript: PendingTranscript): Boolean {
        if (destroyed || transcript.id in claimedIds.value) return false
        // StateFlow collectors may still be rendering a just-removed item. Never act on that
        // stale card after another panel has already completed its durable consumption.
        if (store.transcripts.value.none { it.id == transcript.id }) return false
        claimedIds.value = claimedIds.value + transcript.id
        return true
    }

    private fun release(id: String) {
        claimedIds.value = claimedIds.value - id
    }

    private fun removeClaimed(transcript: PendingTranscript) {
        removalScope.launch {
            try {
                // Main.immediate enters this block before the click handler yields. Once an
                // insertion/deletion is accepted, an IME teardown must not resurrect the result.
                withContext(NonCancellable) { store.remove(transcript.id) }
                if (confirmingDelete == transcript.id) confirmingDelete = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                DiagnosticLog.recordFailure("SavedTexts", "Could not remove saved text", error)
                if (!destroyed) onNotice(context.getString(R.string.saved_texts_action_failed))
            } finally {
                release(transcript.id)
                if (!destroyed && overlay.visibility == View.VISIBLE) render()
            }
        }
    }

    fun destroy() {
        destroyed = true
        hide()
        button.setOnClickListener(null)
        scope.cancel()
        root.removeView(overlay)
    }
}
