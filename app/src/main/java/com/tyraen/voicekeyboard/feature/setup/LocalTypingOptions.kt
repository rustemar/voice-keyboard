package com.tyraen.voicekeyboard.feature.setup

import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.doOnPreDraw
import androidx.core.view.isVisible
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.config.AdvancedPreferences
import com.tyraen.voicekeyboard.core.config.ClipboardHistoryPreferences

/** The letter panel and its preferences apply to both local and provider dictation. */
internal object LocalTypingOptions {
    fun refreshClipboardHistory(host: SetupActivity) {
        host.findViewById<SwitchCompat>(R.id.switchClipboardHistory)?.let {
            it.isChecked = ClipboardHistoryPreferences(host).enabled
        }
    }

    fun bind(host: SetupActivity, parent: LinearLayout) {
        val prefs = AdvancedPreferences(host)
        parent.isVisible = true
        parent.findViewById<TextView>(R.id.typingLettersHint).text =
            listOf(host.getString(R.string.typing_letters_help), host.getString(R.string.qc_hold_mic)).joinToString(" ")

        fun toggle(id: Int, checked: Boolean, update: (Boolean) -> Unit) =
            parent.findViewById<SwitchCompat>(id).apply {
                // The guide reuses the same controls when returning to this page.
                setOnCheckedChangeListener(null)
                isChecked = checked
                setOnCheckedChangeListener { _, enabled -> update(enabled) }
            }

        val history = ClipboardHistoryPreferences(host)
        toggle(R.id.switchClipboardHistory, history.enabled) { history.enabled = it }

        val children = listOf(
            toggle(R.id.switchGestureTyping, prefs.gestureTyping) { prefs.gestureTyping = it },
            toggle(R.id.switchCapitalizeSentences, prefs.capitalizeSentences) { prefs.capitalizeSentences = it },
            toggle(R.id.switchLettersFirst, prefs.lettersFirst) { prefs.lettersFirst = it }
        )

        val hints = listOf(R.id.typingGlideHint, R.id.typingCapitalizeHint, R.id.typingLettersHint)
        // Keep the choices and their positions visible. Disabling the panel never changes
        // the saved switches, and tapping a dependent option never enables the panel.
        fun showChildrenEnabled(enabled: Boolean) {
            children.forEach { child ->
                child.isEnabled = enabled
                child.setTextColor(host.getColor(if (enabled) R.color.key_text else R.color.status_text))
            }
            val hintColor = host.getColor(if (enabled) R.color.settings_secondary else R.color.status_text)
            hints.forEach { parent.findViewById<TextView>(it).setTextColor(hintColor) }
        }
        showChildrenEnabled(prefs.quickCorrectionEnabled)
        toggle(R.id.switchQuickCorrection, prefs.quickCorrectionEnabled) { enabled ->
            prefs.quickCorrectionEnabled = enabled
            showChildrenEnabled(enabled)
            // The warning above the form only exists when this IME is active and has no
            // letter panel. Keep its change from moving the switch out from under a finger.
            val location = IntArray(2)
            parent.getLocationInWindow(location)
            val top = location[1]
            host.refreshKeyboardStatus()
            parent.doOnPreDraw {
                if (!parent.isShown) return@doOnPreDraw
                parent.getLocationInWindow(location)
                host.findViewById<ScrollView>(R.id.setupScroll).scrollBy(0, location[1] - top)
            }
        }
    }
}
