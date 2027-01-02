package com.tyraen.voicekeyboard.feature.ime

import android.graphics.Typeface
import android.os.Build
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.children
import androidx.core.widget.doAfterTextChanged
import com.tyraen.voicekeyboard.R

/** A sheet inside the IME window. Neither browsing nor editing changes the destination app. */
internal class ClipboardPanel(
    private val root: FrameLayout,
    private val history: KeyboardClipboard,
    private val keys: QuickCorrectionPanel,
    private val allowed: () -> Boolean,
    private val insert: (String) -> Boolean
) {
    private val context = root.context
    private val textColorValue = ContextCompat.getColor(context, R.color.key_text)
    private val sheetColor = ContextCompat.getColor(context, R.color.keyboard_bg)
    private val previousAccessibility = mutableMapOf<View, Int>()
    private val sheet = LinearLayout(context).apply {
        id = R.id.clipboardHistoryOverlay
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(sheetColor)
        isClickable = true
        elevation = dp(14).toFloat()
        visibility = View.GONE
        setPadding(dp(8), 0, dp(8), dp(6))
    }
    private var returnToKeys = false
    private var generation = 0
    private var confirming = false
    private var filter = ""
    val visible get() = sheet.visibility == View.VISIBLE || keys.isClipboardEdit

    init {
        root.addView(sheet, FrameLayout.LayoutParams(-1, dp(300)))
    }

    fun show() {
        if (!allowed() || visible) return
        returnToKeys = keys.visible
        keys.hide()
        displayList()
    }

    private fun displayList() {
        if (!allowed()) return
        for (child in root.children) {
            if (child === sheet) continue
            previousAccessibility[child] = child.importantForAccessibility
            child.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        sheet.bringToFront()
        sheet.visibility = View.VISIBLE
        history.onChange = { if (!confirming) render() }
        render()
    }

    private fun dismissList() {
        generation++
        history.onChange = null
        sheet.visibility = View.GONE
        sheet.removeAllViews()
        previousAccessibility.forEach { (view, state) -> view.importantForAccessibility = state }
        previousAccessibility.clear()
    }

    fun hide(restore: Boolean = false) {
        if (keys.isClipboardEdit) keys.hide()
        dismissList()
        if (restore && returnToKeys && allowed()) keys.show()
        filter = ""
        returnToKeys = false
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density + .5f).toInt()
    private fun weight() = LinearLayout.LayoutParams(0, -2, 1f)
    private fun row() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun label(string: Int, size: Float = 14f) = TextView(context).apply {
        setText(string)
        textSize = size
        setTextColor(textColorValue)
        setPadding(dp(8), dp(6), dp(8), dp(6))
        gravity = Gravity.CENTER_VERTICAL
        isSaveEnabled = false
    }
    private fun action(string: Int, click: () -> Unit) = label(string).apply {
        gravity = Gravity.CENTER
        minHeight = dp(46)
        setTypeface(typeface, Typeface.BOLD)
        setBackgroundResource(R.drawable.clipboard_bar_bg)
        setOnClickListener { click() }
    }
    private fun icon(drawable: Int, description: Int, click: () -> Unit) = ImageButton(context).apply {
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        setImageResource(drawable)
        imageTintList = ContextCompat.getColorStateList(context, R.color.key_text)
        setBackgroundResource(R.drawable.borderless_ripple)
        contentDescription = context.getString(description)
        setOnClickListener { click() }
    }

    private fun <T> query(action: ClipboardHistoryStore.() -> T, done: (T) -> Unit) {
        val request = generation
        history.run(action) { if (request == generation && visible && allowed()) done(it) }
    }

    fun refreshSavingState() {
        if (sheet.visibility == View.VISIBLE && !confirming) render()
    }

    private fun render() {
        generation++
        confirming = false
        sheet.removeAllViews()
        sheet.addView(row().apply {
            addView(label(R.string.clipboard_history_title, 18f).apply {
                if (filter.isNotEmpty()) text = filter
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTypeface(typeface, Typeface.BOLD)
            }, weight())
            addView(icon(R.drawable.ic_action_search, R.string.clipboard_history_search) { search() }.apply {
                id = R.id.btnSearchClipboard
            })
            addView(action(if (history.enabled) R.string.clipboard_history_pause else R.string.clipboard_history_resume) {
                history.setEnabled(!history.enabled)
            })
            if (filter.isEmpty()) addView(icon(R.drawable.ic_delete, R.string.clipboard_history_clear) { confirm(null) })
            addView(icon(R.drawable.ic_close, android.R.string.cancel) {
                if (filter.isEmpty()) hide(true) else {
                    filter = ""
                    render()
                }
            })
        })
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        sheet.addView(ScrollView(context).apply { addView(list) }, LinearLayout.LayoutParams(-1, 0, 1f))
        list.addView(label(R.string.clipboard_history_tip))
        loadPage(list, null)
    }

    private fun search() {
        dismissList()
        val editor = EditText(context).apply {
            id = R.id.clipboardSearch
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            if (Build.VERSION.SDK_INT >= 26) imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            isSaveEnabled = false
            setHint(R.string.clipboard_history_search)
            setTextColor(textColorValue)
            setHintTextColor(textColorValue)
            setText(filter)
        }
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val results = ScrollView(context).apply { addView(list) }
        val refresh = Runnable {
            if (editor.parent != null && keys.isClipboardEdit && allowed()) {
                results.scrollTo(0, 0)
                loadPage(list, null, searching = true)
            }
        }
        fun update() {
            generation++
            list.removeAllViews()
            editor.removeCallbacks(refresh)
            editor.postDelayed(refresh, 80)
        }
        editor.doAfterTextChanged {
            filter = it.toString()
            update()
        }
        keys.showForInstruction(editor, results = results) {
            generation++
            editor.removeCallbacks(refresh)
            displayList()
        }
        history.onChange = { update() }
        update()
    }

    private fun loadPage(list: LinearLayout, before: Long?, searching: Boolean = false) {
        val term = filter
        query({ page(before, term) }) { entries ->
            if (entries.isEmpty() && before == null) {
                list.addView(label(if (term.isEmpty()) R.string.clipboard_history_empty else R.string.clipboard_history_no_matches))
            }
            for (entry in entries) {
                list.addView(row().apply {
                    addView(label(R.string.clipboard_history_edit, 16f).apply {
                        text = entry.preview
                        minHeight = dp(52)
                        maxLines = if (searching) 1 else 3
                        ellipsize = TextUtils.TruncateAt.END
                        setBackgroundResource(R.drawable.clipboard_bar_bg)
                        setOnClickListener {
                            query({ read(entry.id) }) { text ->
                                if (text != null && insert(text)) hide(true)
                                else notice(R.string.saved_texts_insert_failed)
                            }
                        }
                        setOnLongClickListener {
                            query({ read(entry.id) }) { text -> if (text != null) editClip(entry.id, text) }
                            true
                        }
                    }, weight())
                    if (!searching) addView(icon(R.drawable.ic_delete, R.string.saved_texts_delete) { confirm(entry.id) })
                }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(5) })
            }
            if (entries.size == ClipboardHistoryStore.PAGE_SIZE) {
                val more = action(R.string.clipboard_history_more) {}
                more.setOnClickListener {
                    list.removeView(more)
                    loadPage(list, entries.last().id, searching)
                }
                list.addView(more)
            }
        }
    }

    private fun confirm(id: Long?) {
        generation++
        confirming = true
        sheet.removeAllViews()
        sheet.addView(label(if (id == null) R.string.clipboard_history_confirm else R.string.saved_texts_delete_confirm, 17f))
        sheet.addView(row().apply {
            addView(action(android.R.string.cancel) { render() }, weight())
            addView(action(R.string.saved_texts_delete) {
                query({ if (id == null) clear() else delete(id) }) { render() }
            }, weight())
        })
    }

    private fun editClip(id: Long, original: String) {
        if (keys.isClipboardEdit) keys.hide()
        dismissList()
        val editor = EditText(context).apply {
            this.id = R.id.clipboardEditor
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            if (Build.VERSION.SDK_INT >= 26) imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            contentDescription = context.getString(R.string.clipboard_history_edit)
            isSaveEnabled = false
            setTextColor(textColorValue)
            setText(original)
        }
        keys.showForInstruction(editor, onSave = {
            val text = editor.text.toString()
            when {
                text.isEmpty() -> editor.requestFocus()
                text.length > ClipboardHistoryStore.MAX_CHARS -> notice(R.string.clipboard_history_too_long)
                else -> query({ edit(id, text) }) { saved ->
                    if (saved) {
                        keys.hide()
                        displayList()
                    } else notice(R.string.clipboard_history_error)
                }
            }
        }) { displayList() }
    }

    private fun notice(message: Int) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
}
