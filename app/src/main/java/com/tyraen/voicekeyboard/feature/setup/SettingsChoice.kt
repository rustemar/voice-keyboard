package com.tyraen.voicekeyboard.feature.setup

import android.widget.ArrayAdapter
import android.widget.Spinner
import com.tyraen.voicekeyboard.R

/** Keep the native single-choice popup. Only the closed field carries a chevron. */
internal fun Spinner.setChoices(labels: List<String>) {
    adapter = ArrayAdapter(context, R.layout.settings_choice_value, labels).apply {
        setDropDownViewResource(R.layout.settings_choice_option)
    }
}
