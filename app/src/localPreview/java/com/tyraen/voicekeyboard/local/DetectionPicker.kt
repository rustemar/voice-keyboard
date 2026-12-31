package com.tyraen.voicekeyboard.local

import android.graphics.Typeface
import android.os.Bundle
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.text.BidiFormatter
import androidx.core.view.ViewCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.locale.LocalLanguageNames
import com.tyraen.voicekeyboard.core.ui.useReadableActionLabel
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Language

internal const val DETECTION_PICKER = "tinyLanguagePicker"

/** The current language stays available for uncertain recordings. Only add installed alternatives. */
internal fun LocalSetupActivity.showDetectionPicker(
    first: Language, alternatives: List<Language>, saved: List<Language>,
    revision: Long, restored: Bundle?, cancel: () -> Unit, save: (List<Language>) -> Unit
) {
    val bidi = BidiFormatter.getInstance(resources.configuration.locales[0])
    val choices = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(18), dp(20), dp(4))
    }
    // Let the heading scroll out of the way in landscape and at large font sizes.
    choices.addView(TextView(this).apply {
        setText(R.string.tiny_detect)
        textSize = 20f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(getColor(R.color.text_primary))
        setPadding(0, 0, 0, dp(12))
        ViewCompat.setAccessibilityHeading(this, true)
    })
    val fallback = bidi.unicodeWrap(LocalLanguageNames.display(this, first.language))
    choices.addView(TextView(this).apply {
        text = getString(R.string.tiny_languages_hint, fallback)
        textSize = 16f
        setTextColor(getColor(R.color.text_primary))
        setPadding(0, 0, 0, dp(8))
    })
    val actions = LinearLayout(this).apply { setPadding(dp(16), dp(8), dp(16), dp(12)) }
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(ScrollView(context).apply { addView(choices) }, LinearLayout.LayoutParams(-1, -2, 1f))
        addView(actions, LinearLayout.LayoutParams(-1, -2))
    }
    val dialog = AlertDialog.Builder(this).setView(content).setOnCancelListener { cancel() }.create()
    val boxes = alternatives.associateWith { pair ->
        CheckBox(this).apply {
            val name = bidi.unicodeWrap(LocalLanguageNames.display(this@showDetectionPicker, pair.language))
            val model = checkNotNull(TinyLanguages.model(pair))
            text = if (alternatives.count { it.language == pair.language } == 1) name
                else name + " · " + bidi.unicodeWrap(model.title.substringAfter(" · "))
            textSize = 16f
            setTextColor(getColor(R.color.text_primary))
            minHeight = dp(48)
            isChecked = restored?.getBoolean(pair.model + ":" + pair.language) ?: (pair in saved)
            choices.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
    }
    // The standard three-button dialog can stack and clip its last actions on a short screen.
    if (saved.isNotEmpty()) choices.button(getString(R.string.tiny_off), secondary = true) {
        dialog.dismiss()
        save(emptyList())
    }.useReadableActionLabel()
    val dismiss = actions.button(getString(android.R.string.cancel), secondary = true) { dialog.cancel() }
    val confirm = actions.button(getString(R.string.dictionary_save)) {
        dialog.dismiss()
        save(listOf(first) + boxes.filterValues { it.isChecked }.keys)
    }
    for (button in listOf(dismiss, confirm)) button.apply {
        setPadding(dp(4), paddingTop, dp(4), paddingBottom)
        useReadableActionLabel()
    }
    val observer = object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) = dialog.dismiss()
    }
    lifecycle.addObserver(observer)
    // Keep unsaved choices across rotation, without changing any dictation preference.
    savedStateRegistry.registerSavedStateProvider(DETECTION_PICKER) {
        Bundle().apply {
            putLong("revision", revision)
            for ((pair, box) in boxes) putBoolean(pair.model + ":" + pair.language, box.isChecked)
        }
    }
    dialog.setOnDismissListener {
        savedStateRegistry.unregisterSavedStateProvider(DETECTION_PICKER)
        lifecycle.removeObserver(observer)
    }
    dialog.show()
    confirm.isEnabled = boxes.values.any { it.isChecked }
    for ((pair, box) in boxes) box.setOnCheckedChangeListener { _, checked ->
        // Each spoken language can use one script and one pack at a time.
        if (checked) for ((other, option) in boxes) {
            if (pair != other && TinyLanguages.detectorCode(pair.language) == TinyLanguages.detectorCode(other.language))
                option.isChecked = false
        }
        confirm.isEnabled = boxes.values.any { it.isChecked }
    }
}
