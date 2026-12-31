package com.tyraen.voicekeyboard.local

import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.text.BidiFormatter
import androidx.core.view.ViewCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.locale.LocalLanguageNames
import com.tyraen.voicekeyboard.core.ui.useReadableActionLabel
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech.Language
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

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
        text = buildString {
            append(getString(R.string.tiny_languages_hint, fallback))
            if (alternatives.any { TinyPhrases.supports(listOf(first, it)) }) {
                append(" ")
                append(getString(R.string.tiny_bilingual_hint))
            }
        }
        textSize = 16f
        setTextColor(getColor(R.color.text_primary))
        setPadding(0, 0, 0, dp(8))
    })
    val detector = TinyCatalog.detector
    val needsDownload = !LocalModels.installed(this, detector)
    val size = kotlin.math.ceil(detector.size / 1_000_000.0).toInt()
    if (needsDownload) choices.addView(TextView(this).apply {
        text = getString(R.string.tiny_download_hint, getString(R.string.local_size, size))
        textSize = 15f
        setTextColor(getColor(R.color.text_primary))
        setPadding(0, 0, 0, dp(8))
    })
    val actions = LinearLayout(this).apply {
        isBaselineAligned = false
        gravity = android.view.Gravity.CENTER_VERTICAL
        setPadding(dp(16), dp(8), dp(16), dp(12))
    }
    val status = TextView(this).apply {
        visibility = View.GONE
        setPadding(dp(20), dp(4), dp(20), 0)
        setTextColor(getColor(R.color.text_primary))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(ScrollView(context).apply { addView(choices) }, LinearLayout.LayoutParams(-1, -2, 1f))
        addView(status, LinearLayout.LayoutParams(-1, -2))
        addView(actions, LinearLayout.LayoutParams(-1, -2))
    }
    val dialog = AlertDialog.Builder(this).setView(content).setOnCancelListener { cancel() }.create()
    val boxes = alternatives.associateWith { pair ->
        CheckBox(this).apply {
            val name = bidi.unicodeWrap(LocalLanguageNames.display(this@showDetectionPicker, pair.language))
            val pack = TinyLanguages.packHint(pair, alternatives)
            text = if (pack == null) name else name + " · " + bidi.unicodeWrap(pack)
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
    var transfer: Job? = null
    fun applyLanguages() {
        dialog.dismiss()
        save(listOf(first) + boxes.filterValues { it.isChecked }.keys)
    }
    val import = if (needsDownload) choices.button(getString(R.string.tiny_import_enable),
        secondary = true) { pick(detector) }.apply { useReadableActionLabel() } else null
    val dismiss = actions.button(getString(android.R.string.cancel), secondary = true) {
        transfer?.cancel()
        dialog.cancel()
    }
    val title = if (needsDownload) R.string.tiny_download_enable else R.string.dictionary_save
    val confirm = actions.button(getString(title)) {}
    if (needsDownload) (confirm.layoutParams as LinearLayout.LayoutParams).weight = 1.65f
    fun updateActions() {
        val enabled = transfer == null && boxes.values.any { it.isChecked }
        confirm.isEnabled = enabled
        import?.isEnabled = enabled
    }
    fun install(uri: Uri?) {
        if (transfer != null || !dialog.isShowing || !confirm.isEnabled) return
        status.visibility = View.VISIBLE
        status.setText(R.string.local_preparing)
        boxes.values.forEach { it.isEnabled = false }
        val report: (Int) -> Unit = { percent ->
            status.post {
                if (transfer != null) status.text = if (percent == 100) getString(R.string.local_verifying)
                    else getString(R.string.local_percent, percent, size)
            }
        }
        transfer = lifecycleScope.launch {
            try {
                if (uri == null) LocalModels.download(applicationContext, detector, report)
                else LocalModels.importModel(applicationContext, detector, uri, report)
                if (dialog.isShowing) applyLanguages()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status.text = when (e) {
                    is LocalModels.NoSpace -> getString(R.string.local_no_space)
                    is LocalModels.InvalidModel -> getString(R.string.local_invalid, detector.filename)
                    else -> getString(if (uri == null) R.string.local_network else R.string.local_io)
                }
                transfer = null
                boxes.values.forEach { it.isEnabled = true }
                updateActions()
            }
        }
        updateActions()
    }
    if (needsDownload) onDetectorImport = { uri -> install(uri) }
    confirm.setOnClickListener { if (needsDownload) install(null) else applyLanguages() }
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
        transfer?.cancel()
        onDetectorImport = null
        savedStateRegistry.unregisterSavedStateProvider(DETECTION_PICKER)
        lifecycle.removeObserver(observer)
    }
    dialog.show()
    updateActions()
    for ((pair, box) in boxes) box.setOnCheckedChangeListener { _, checked ->
        // Each spoken language can use one script and one pack at a time.
        if (checked) for ((other, option) in boxes) {
            if (pair != other && TinyLanguages.detectorCode(pair.language) == TinyLanguages.detectorCode(other.language))
                option.isChecked = false
        }
        updateActions()
    }
}
