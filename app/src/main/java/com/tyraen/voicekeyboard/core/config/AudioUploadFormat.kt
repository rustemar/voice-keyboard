package com.tyraen.voicekeyboard.core.config

enum class AudioUploadFormat(val storageValue: String) {
    AUTO("auto"),
    WAV("wav");

    companion object {
        fun fromStorage(value: String?): AudioUploadFormat =
            entries.firstOrNull { it.storageValue == value } ?: AUTO
    }
}
