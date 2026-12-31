package com.tyraen.voicekeyboard.local

import android.os.Bundle
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.text.BidiFormatter
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.locale.LocalLanguageNames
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
        setPadding(dp(20), dp(12), dp(20), dp(4))
    }
    val fallback = bidi.unicodeWrap(LocalLanguageNames.display(this, first.language))
    choices.addView(TextView(this).apply {
        text = getString(R.string.tiny_languages_hint, fallback)
        textSize = 16f
        setTextColor(getColor(R.color.text_primary))
        setPadding(0, 0, 0, dp(8))
    })
    val dialog = AlertDialog.Builder(this).setTitle(R.string.tiny_detect)
        .setView(ScrollView(this).apply { addView(choices) })
        .setNegativeButton(android.R.string.cancel) { _, _ -> cancel() }
        .setOnCancelListener { cancel() }
        .apply { if (saved.isNotEmpty()) setNeutralButton(R.string.tiny_off) { _, _ -> save(emptyList()) } }
        .setPositiveButton(R.string.dictionary_save, null).create()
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
    val confirm = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
    confirm.isEnabled = boxes.values.any { it.isChecked }
    for ((pair, box) in boxes) box.setOnCheckedChangeListener { _, checked ->
        // Each spoken language can use one script and one pack at a time.
        if (checked) for ((other, option) in boxes) {
            if (pair != other && TinyLanguages.detectorCode(pair.language) == TinyLanguages.detectorCode(other.language))
                option.isChecked = false
        }
        confirm.isEnabled = boxes.values.any { it.isChecked }
    }
    confirm.setOnClickListener {
        dialog.dismiss()
        save(listOf(first) + boxes.filterValues { it.isChecked }.keys)
    }
}
