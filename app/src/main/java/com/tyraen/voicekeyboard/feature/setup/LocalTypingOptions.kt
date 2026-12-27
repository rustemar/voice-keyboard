package com.tyraen.voicekeyboard.feature.setup

import android.content.Context
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.materialswitch.MaterialSwitch
import com.tyraen.voicekeyboard.R
import com.tyraen.voicekeyboard.core.config.AdvancedPreferences
import kotlin.math.roundToInt

/** These switches configure the same IME for both local and provider dictation. */
internal object LocalTypingOptions {
    fun bind(host: Context, parent: LinearLayout) {
        val prefs = AdvancedPreferences(host)
        fun dp(value: Int) = (value * host.resources.displayMetrics.density).roundToInt()
        val refresh = mutableListOf<() -> Unit>()
        var binding = false
        fun toggle(label: Int, help: Int, value: () -> Boolean, update: (Boolean) -> Unit) {
            val control = MaterialSwitch(host).apply {
                setText(label)
                textSize = 16f
                setTextColor(host.getColor(R.color.text_primary))
                minHeight = dp(50)
                isChecked = prefs.quickCorrectionEnabled && value()
                refresh += { isChecked = prefs.quickCorrectionEnabled && value() }
                setOnCheckedChangeListener { _, enabled ->
                    if (binding) return@setOnCheckedChangeListener
                    if (enabled) prefs.quickCorrectionEnabled = true
                    update(enabled)
                    // Re-enabling the letter panel restores its other saved option too.
                    binding = true
                    refresh.forEach { it() }
                    binding = false
                }
            }
            parent.addView(control, LinearLayout.LayoutParams(-1, -2))
            parent.addView(TextView(host).apply {
                text = if (help == R.string.typing_letters_help)
                    host.getString(help) + " " + host.getString(R.string.qc_hold_mic)
                else host.getString(help)
                textSize = 14f
                setTextColor(host.getColor(R.color.key_text))
                setPadding(0, 0, 0, dp(8))
            })
        }
        toggle(R.string.typing_glide, R.string.typing_glide_help, { prefs.gestureTyping }) { prefs.gestureTyping = it }
        toggle(R.string.typing_capitalize, R.string.typing_capitalize_help,
            { prefs.capitalizeSentences }) { prefs.capitalizeSentences = it }
        toggle(R.string.typing_letters, R.string.typing_letters_help, { prefs.lettersFirst }) { prefs.lettersFirst = it }
    }
}
