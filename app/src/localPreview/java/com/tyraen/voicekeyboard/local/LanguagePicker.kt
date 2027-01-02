package com.tyraen.voicekeyboard.local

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
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Companion.TINY_AUTO
import java.text.Collator

/** Suggestions can reorder a model's choices, but must never add unsupported languages. */
internal class LanguagePickerItems(sorted: List<String>, suggested: List<String>) {
    private val pinned = suggested.distinct().filter { it in sorted }.take(5)
    private val all = pinned + sorted.filterNot { it in pinned }
    val canExpand = pinned.isNotEmpty() && all.size > 7

    fun visible(expanded: Boolean, query: String, matches: (String, String) -> Boolean): List<String> {
        val term = query.trim()
        if (term.isEmpty()) return if (expanded || !canExpand) all else pinned
        val existing = all.filter { matches(it, term) }
        if (existing.isNotEmpty()) return existing.sortedBy { !it.equals(term, ignoreCase = true) }
        // Keep all existing matches in order and never expose a script outside the current pack.
        return listOfNotNull(RegionalLanguageNames.find(term)?.takeIf { it in all })
    }
}

/** Browse without opening the keyboard, including during setup before voice input is available. */
internal fun LocalSetupActivity.showLanguagePicker(
    title: Int, codes: List<String>, current: String, suggested: List<String> = emptyList(),
    onCancel: (() -> Unit)? = null, explicitScript: (String) -> Boolean = { true },
    detail: (String) -> String?, pick: (String) -> Unit
) {
    val locale = resources.configuration.locales[0]
    val collator = Collator.getInstance(locale)
    val bidi = BidiFormatter.getInstance(locale)
    val scripts = codes.filter { LocalLanguageNames.otherScript(it) != null && explicitScript(it) }.toSet()
    val names = codes.associateWith {
        when (it) {
            TINY_AUTO -> getString(R.string.tiny_detect)
            "auto" -> getString(R.string.local_auto)
            else -> LocalLanguageNames.display(this, it, it in scripts)
        }
    }
    val search = names.mapValues { (code, name) ->
        when (code) {
            TINY_AUTO -> LocalLanguageNames.detectionSearchText(name,
                getString(R.string.tiny_auto) + " TinyLID TinyASR " + TINY_AUTO)
            "auto" -> LocalLanguageNames.detectionSearchText(name, "Whisper")
            else -> LocalLanguageNames.searchText(code, name, locale)
        }
    }
    val sorted = codes.sortedWith { a, b -> collator.compare(names.getValue(a), names.getValue(b)) }
    val items = LanguagePickerItems(sorted, suggested)
    val labels = codes.associateWith { code ->
        val name = names.getValue(code)
        val native = if (code == "auto" || code == TINY_AUTO) null else LocalLanguageNames.nativeName(code, code in scripts)
        val secondary = listOfNotNull(native?.takeUnless { it.equals(name, ignoreCase = true) }, detail(code))
        buildSpannedString {
            append(bidi.unicodeWrap(name))
            if (secondary.isNotEmpty()) {
                append('\n')
                scale(.86f) { append(secondary.joinToString(" · ") { bidi.unicodeWrap(it) }) }
            }
        }
    }

    val content = layoutInflater.inflate(R.layout.local_language_picker, null)
    ViewCompat.setAccessibilityPaneTitle(content, getString(title))
    val query = content.findViewById<EditText>(R.id.searchQuery)
    query.setHint(title)
    query.privateImeOptions = SettingsMode.LANGUAGE_SEARCH
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        query.imeOptions = query.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }
    val results = content.findViewById<ListView>(R.id.searchResults)
    val empty = content.findViewById<TextView>(R.id.searchEmpty)
    results.emptyView = empty
    results.choiceMode = ListView.CHOICE_MODE_SINGLE
    val rows = ArrayAdapter<CharSequence>(this, R.layout.settings_choice_option)
    results.adapter = rows
    val dialog = AlertDialog.Builder(this).setView(content)
        .setOnCancelListener { onCancel?.invoke() }.create()
    val closeOnDestroy = object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) = dialog.dismiss()
    }
    lifecycle.addObserver(closeOnDestroy)
    dialog.setOnDismissListener { lifecycle.removeObserver(closeOnDestroy) }
    dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
        WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)
    dialog.show()
    content.findViewById<View>(R.id.dismissLanguages).setOnClickListener { dialog.cancel() }
    val more = content.findViewById<View>(R.id.allLanguages)
    var expanded = false
    var visible = emptyList<String>()
    fun filter() {
        val input = query.text.toString()
        visible = items.visible(expanded, input) { code, term ->
            LocalLanguageNames.matches(search.getValue(code), term)
        }
        more.isVisible = items.canExpand && !expanded && input.isBlank()
        results.layoutParams.height = if (visible.size <= 5)
            ViewGroup.LayoutParams.WRAP_CONTENT else dp(320)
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
