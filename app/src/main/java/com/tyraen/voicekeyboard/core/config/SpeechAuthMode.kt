package com.tyraen.voicekeyboard.core.config

import com.tyraen.voicekeyboard.core.network.ApiEndpoint

enum class SpeechAuthMode {
    API_KEY, NONE;

    fun isConfigured(endpoint: String, apiKey: String): Boolean = when (this) {
        API_KEY -> apiKey.isNotBlank()
        NONE -> ApiEndpoint.supportsKeylessSpeech(endpoint)
    }

    companion object {
        fun fromStorage(value: String?): SpeechAuthMode = if (value == NONE.name) NONE else API_KEY
    }
}
