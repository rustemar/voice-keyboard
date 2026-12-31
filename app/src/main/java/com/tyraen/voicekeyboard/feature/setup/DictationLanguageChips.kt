package com.tyraen.voicekeyboard.feature.setup

import android.text.InputType
import android.text.TextUtils
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.doOnAttach
import androidx.core.view.doOnDetach
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.locale.TranscriptionLocale
import java.util.Locale

internal object DictationLanguages {
    // Providers can support more languages than the built-in prompt catalog.
    private val otherNames by lazy {
        Locale.getISOLanguages().filter {
            it.length == 2 && TranscriptionLocale.resolve(it) == null && it !in listOf("iw", "in", "ji")
        }.associateWith { code ->
            val locale = Locale.forLanguageTag(code)
            locale.getDisplayLanguage(locale).ifBlank { code }
        }
    }

    /** Pin saved codes (including custom ones), then the interface language and the app's catalog. */
    fun choices(selected: List<String>, uiLanguage: String): List<String> {
        val catalog = TranscriptionLocale.entries.map { it.code }
        val others = otherNames.keys.sortedBy { otherNames[it] }
        return (selected + catalog.sortedBy { it != uiLanguage } + others).distinct()
    }

    fun name(code: String) = TranscriptionLocale.resolve(code)?.displayName ?: otherNames[code] ?: code

    /** Preserve keyboard cycling order, even when items are checked out of list order. */
    fun edit(raw: String, codes: String, add: Boolean): String {
        val before = TranscriptionLocale.parseCodes(raw)
        val changed = TranscriptionLocale.parseCodes(codes)
        val after = if (add) (before + changed).distinct() else before - changed.toSet()
        return if (before == after) raw else TranscriptionLocale.formatCodes(after)
    }
}

/** The existing text field owns the draft, including restore, discard and profile validation. */
internal class DictationLanguageChips(private val field: EditText, private val hint: TextView) {
    private val context = field.context
    private val group = ChipGroup(context).apply {
        isSaveFromParentEnabled = false
        chipSpacingVertical = 0
    }
    private var dialog: AlertDialog? = null

    init {
        val parent = field.parent as LinearLayout
        field.isVisible = false
        val params = field.layoutParams as LinearLayout.LayoutParams
        parent.addView(group, parent.indexOfChild(field), LinearLayout.LayoutParams(params))
        group.doOnAttach { it.doOnDetach { dialog?.dismiss() } }
        field.doAfterTextChanged { render() }
        render()
    }

    private fun edit(codes: String, add: Boolean) {
        if (!field.isEnabled) return
        val raw = field.text.toString()
        val updated = DictationLanguages.edit(raw, codes, add)
        if (updated != raw) field.setText(updated)
    }

    private fun chip(label: String) = Chip(context).apply {
        text = label
        isCheckable = false
        ellipsize = TextUtils.TruncateAt.END
        setEnsureMinTouchTargetSize(true)
        setChipBackgroundColorResource(R.color.key_bg)
        setChipStrokeColorResource(R.color.control_key_stroke)
        setTextColor(context.getColor(R.color.text_primary))
    }

    private fun render() {
        val selected = TranscriptionLocale.parseCodes(field.text.toString())
        hint.setText(if (selected.isEmpty()) R.string.dictation_auto else R.string.dictation_switch_hint)
        group.removeAllViews()
        selected.forEach { code ->
            val name = DictationLanguages.name(code)
            group.addView(chip(name).apply {
                // One touch target and one accessibility action for the whole chip, including ×.
                setCloseIconResource(R.drawable.ic_close)
                setCloseIconTintResource(R.color.settings_accent)
                isCloseIconVisible = true
                contentDescription = context.getString(R.string.dictation_remove, name)
                setOnClickListener { edit(code, add = false) }
            })
        }
        group.addView(chip(context.getString(R.string.dictation_add)).apply {
            id = R.id.dictationLanguageAdd
            setTextColor(context.getColor(R.color.settings_accent))
            setChipStrokeColorResource(R.color.settings_accent)
            setOnClickListener { if (field.isEnabled) choose() }
        })
    }

    private fun choose() {
        val selected = TranscriptionLocale.parseCodes(field.text.toString())
        val choices = DictationLanguages.choices(selected, context.resources.configuration.locales[0].language)
        val labels = choices.map { code ->
            val name = DictationLanguages.name(code)
            if (name == code) code else "$name ($code)"
        }
        val checked = BooleanArray(choices.size) { choices[it] in selected }
        dialog = AlertDialog.Builder(context)
            .setTitle(R.string.settings_language)
            .setMultiChoiceItems(labels.toTypedArray(), checked) { _, index, add ->
                // Apply each tap to the draft so rotation before Done keeps the selection.
                edit(choices[index], add)
            }
            .setNeutralButton(R.string.dictation_code) { _, _ -> custom() }
            .setPositiveButton(R.string.cd_action_done, null)
            .show()
    }

    private fun custom() {
        val input = EditText(context).apply {
            privateImeOptions = SettingsMode.SETUP_INPUT
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            hint = context.getString(R.string.dictation_code_example)
        }
        val padding = (24 * context.resources.displayMetrics.density).toInt()
        dialog = AlertDialog.Builder(context)
            .setTitle(R.string.dictation_code)
            .setView(LinearLayout(context).apply {
                setPaddingRelative(padding, 0, padding, 0)
                addView(input, LinearLayout.LayoutParams(-1, -2))
            })
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.vocabulary_add) { _, _ -> edit(input.text.toString(), add = true) }
            .show()
    }
}
