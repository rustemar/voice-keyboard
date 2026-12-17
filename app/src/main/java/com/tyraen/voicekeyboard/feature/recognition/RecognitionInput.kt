package com.tyraen.voicekeyboard.feature.recognition

import android.content.Intent
import android.os.ParcelFileDescriptor
import android.speech.RecognizerIntent

// These keys are also sent by callers on Android versions older than API 33.
private const val AUDIO_SOURCE = "android.speech.extra.AUDIO_SOURCE"
private const val AUDIO_INJECT_SOURCE = "android.speech.extra.AUDIO_INJECT_SOURCE"
private const val SEGMENTED_SESSION = "android.speech.extra.SEGMENTED_SESSION"

/** Only the window can translate a timing hint into a fresh, single-result request. */
internal enum class RecognitionInput(val allowedInWindow: Boolean, val allowedInService: Boolean = false) {
    MICROPHONE(true, true),
    TIMING_HINT(true),
    SEGMENTATION_OFF(true),
    EXTERNAL_AUDIO(false),
    UNSUPPORTED_MODE(false),
    MALFORMED(false)
}

/** Called once per incoming intent, even if permission or integration is disabled. */
@Suppress("DEPRECATION")
internal fun Intent.readRecognitionInput(): RecognitionInput = recognitionInput(::hasExtra) { key ->
    if (key == AUDIO_SOURCE) getParcelableExtra<android.os.Parcelable>(key) else extras?.get(key)
}

internal fun recognitionInput(has: (String) -> Boolean, read: (String) -> Any?): RecognitionInput = try {
    when {
        has(AUDIO_SOURCE) -> {
            // Close our parcelled copy. The caller owns its separate descriptor.
            (read(AUDIO_SOURCE) as? ParcelFileDescriptor)?.close()
            RecognitionInput.EXTERNAL_AUDIO
        }
        has(AUDIO_INJECT_SOURCE) -> RecognitionInput.EXTERNAL_AUDIO
        has(SEGMENTED_SESSION) -> segmentedInput(read(SEGMENTED_SESSION))
        else -> RecognitionInput.MICROPHONE
    }
} catch (_: Exception) {
    RecognitionInput.MALFORMED
}

// SEGMENTED_SESSION names another extra. A source selector without a descriptor
// still asks for external audio. Never substitute the microphone in that case.
private fun segmentedInput(mode: Any?): RecognitionInput = when (mode) {
    is String -> when (mode) {
        RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
        RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS -> RecognitionInput.TIMING_HINT
        AUDIO_SOURCE, AUDIO_INJECT_SOURCE -> RecognitionInput.EXTERNAL_AUDIO
        "false" -> RecognitionInput.SEGMENTATION_OFF
        else -> RecognitionInput.UNSUPPORTED_MODE
    }
    is Boolean -> if (mode) RecognitionInput.UNSUPPORTED_MODE else RecognitionInput.SEGMENTATION_OFF
    else -> RecognitionInput.UNSUPPORTED_MODE
}
