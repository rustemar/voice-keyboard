package com.tyraen.voicekeyboard.core.ui

import android.widget.EditText
import androidx.core.widget.doAfterTextChanged
import com.tyraen.voicekeyboard.core.network.ApiEndpoint

/** Tie each typed or loaded key to the resolved address shown at the time of input. */
internal class ApiKeyField(private val field: EditText, private val destination: () -> String) {
    private var boundEndpoint = ""

    init {
        // Never allow Android to restore a password independently of its server.
        field.isSaveEnabled = false
        field.doAfterTextChanged { boundEndpoint = if (it.isNullOrEmpty()) "" else destination() }
    }

    fun load(key: String, endpoint: String) {
        field.setText(key)
        boundEndpoint = endpoint
        clearIfChanged()
    }

    fun clearIfChanged(endpoint: String = destination()) {
        if (field.text.isNotEmpty() && !ApiEndpoint.sameOrigin(boundEndpoint, endpoint)) {
            field.text.clear()
        }
    }

    /** Check again at the point of use, even if a spinner change callback is still pending. */
    fun valueFor(endpoint: String = destination()): String {
        clearIfChanged(endpoint)
        return field.text.toString()
    }
}
