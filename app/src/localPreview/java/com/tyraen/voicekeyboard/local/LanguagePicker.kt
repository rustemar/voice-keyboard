package com.tyraen.voicekeyboard.local

import android.content.DialogInterface
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.text.BidiFormatter
import androidx.core.text.buildSpannedString
import androidx.core.text.scale
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.locale.LocalLanguageNames
import com.tyraen.voicekeyboard.feature.setup.SettingsMode
import java.text.Collator

/** Suggestions can reorder a model's choices, but must never add unsupported languages. */
internal class LanguagePickerItems(sorted: List<String>, suggested: List<String>) {
    private val pinned = suggested.distinct().filter { it in sorted }.take(5)
    private val all = pinned + sorted.filterNot { it in pinned }
    val canExpand = pinned.isNotEmpty() && all.size > 7

    fun visible(expanded: Boolean, query: String, matches: (String, String) -> Boolean): List<String> {
        val term = query.trim()
        if (term.isEmpty()) return if (expanded || !canExpand) all else pinned
        return all.filter { matches(it, term) }.sortedBy { !it.equals(term, ignoreCase = true) }
    }
}

/** Browse without opening the keyboard, including during setup before voice input is available. */
internal fun LocalSetupActivity.showLanguagePicker(
    title: Int, codes: List<String>, current: String, suggested: List<String> = emptyList(),
    onCancel: (() -> Unit)? = null, detail: (String) -> String?, pick: (String) -> Unit
) {
    val locale = resources.configuration.locales[0]
    val collator = Collator.getInstance(locale)
    val bidi = BidiFormatter.getInstance(locale)
    val names = codes.associateWith {
        if (it == "auto") getString(R.string.local_auto) else LocalLanguageNames.display(this, it)
    }
    val search = names.mapValues { (code, name) ->
        if (code == "auto") name else LocalLanguageNames.searchText(code, name)
    }
    val sorted = codes.sortedWith { a, b -> collator.compare(names.getValue(a), names.getValue(b)) }
    val items = LanguagePickerItems(sorted, suggested)
    val labels = codes.associateWith { code ->
        val name = names.getValue(code)
        val native = if (code == "auto") null else LocalLanguageNames.nativeName(code)
        val secondary = listOfNotNull(native?.takeUnless { it.equals(name, ignoreCase = true) }, detail(code))
        buildSpannedString {
            append(bidi.unicodeWrap(name))
            if (secondary.isNotEmpty()) {
                append('\n')
                scale(.86f) { append(secondary.joinToString(" · ") { bidi.unicodeWrap(it) }) }
            }
        }
    }

    val content = layoutInflater.inflate(R.layout.settings_search, null)
    ViewCompat.setAccessibilityPaneTitle(content, getString(title))
    val query = content.findViewById<EditText>(R.id.searchQuery)
    query.setHint(title)
    // As in the quick setup editor, opening our own IME must not start a recording.
    query.privateImeOptions = SettingsMode.QUICK_EDITOR
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        query.imeOptions = query.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        query.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
    }
    val results = content.findViewById<ListView>(R.id.searchResults)
    val fullHeight = results.layoutParams.height
    val empty = content.findViewById<TextView>(R.id.searchEmpty)
    empty.setText(R.string.local_language_empty)
    results.emptyView = empty
    results.choiceMode = ListView.CHOICE_MODE_SINGLE
    val rows = ArrayAdapter<CharSequence>(this, R.layout.settings_choice_option)
    results.adapter = rows
    val dialog = AlertDialog.Builder(this).setView(content)
        .setNegativeButton(android.R.string.cancel) { d, _ -> d.cancel() }
        .setNeutralButton(R.string.local_all_languages, null)
        .setOnCancelListener { onCancel?.invoke() }.create()
    val closeOnDestroy = object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) = dialog.dismiss()
    }
    lifecycle.addObserver(closeOnDestroy)
    dialog.setOnDismissListener { lifecycle.removeObserver(closeOnDestroy) }
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
        WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)
    dialog.show()
    val more = dialog.getButton(DialogInterface.BUTTON_NEUTRAL)
    var expanded = false
    var visible = emptyList<String>()
    fun filter() {
        val input = query.text.toString()
        visible = items.visible(expanded, input) { code, term ->
            if (code == "auto") names.getValue(code).contains(term, ignoreCase = true)
            else LocalLanguageNames.matches(search.getValue(code), term)
        }
        more.isVisible = items.canExpand && !expanded && input.isBlank()
        results.layoutParams.height = if (visible.size <= 5)
            ViewGroup.LayoutParams.WRAP_CONTENT else fullHeight
        results.clearChoices()
        rows.setNotifyOnChange(false)
        rows.clear()
        rows.addAll(visible.map(labels::getValue))
        rows.notifyDataSetChanged()
        val checked = visible.indexOf(current)
        if (checked >= 0) results.setItemChecked(checked, true)
        results.setSelection(0)
    }
    more.setOnClickListener {
        expanded = true
        filter()
    }
    results.setOnItemClickListener { _, _, index, _ ->
        val code = visible.getOrNull(index) ?: return@setOnItemClickListener
        dialog.dismiss()
        pick(code)
    }
    query.doAfterTextChanged { filter() }
    filter()
}
