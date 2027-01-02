package com.tyraen.voicekeyboard.feature.recognition

internal enum class RecognitionPhase { IDLE, CHECKING, RECORDING, TRANSCRIBING, CONSENT, ERROR, REJECTED }

/** Presentation of the primary control in each phase. */
internal enum class RecognitionPrimaryControl { START, CHECKING, STOP, TRANSCRIBING, HIDDEN }

/**
 * State of the external dictation sheet. Stopping is single-shot while the final
 * transcript is pending, and at most one result is accepted for each request.
 */
internal class RecognitionSheetState {
    var phase: RecognitionPhase = RecognitionPhase.IDLE
        private set
    private var resultAccepted = false

    val isActive: Boolean
        get() = phase == RecognitionPhase.CHECKING || phase == RecognitionPhase.RECORDING ||
            phase == RecognitionPhase.TRANSCRIBING

    /** Additional features is offered only while no request is running. */
    val showsSettings: Boolean
        get() = !isActive && phase != RecognitionPhase.REJECTED

    val canStop: Boolean get() = phase == RecognitionPhase.RECORDING

    val primaryControl: RecognitionPrimaryControl
        get() = when (phase) {
            RecognitionPhase.IDLE, RecognitionPhase.ERROR -> RecognitionPrimaryControl.START
            RecognitionPhase.CHECKING -> RecognitionPrimaryControl.CHECKING
            RecognitionPhase.RECORDING -> RecognitionPrimaryControl.STOP
            RecognitionPhase.TRANSCRIBING -> RecognitionPrimaryControl.TRANSCRIBING
            RecognitionPhase.CONSENT, RecognitionPhase.REJECTED -> RecognitionPrimaryControl.HIDDEN
        }

    fun start(): Boolean {
        if (isActive || phase == RecognitionPhase.CONSENT || phase == RecognitionPhase.REJECTED) return false
        resultAccepted = false
        return enter(RecognitionPhase.CHECKING)
    }

    fun allowOnce(): Boolean {
        if (phase != RecognitionPhase.CONSENT) return false
        resultAccepted = false
        return enter(RecognitionPhase.CHECKING)
    }

    fun ready(): Boolean = transition(RecognitionPhase.CHECKING, RecognitionPhase.RECORDING)

    fun stop(): Boolean = transition(RecognitionPhase.RECORDING, RecognitionPhase.TRANSCRIBING)

    fun endOfSpeech(): Boolean = transition(RecognitionPhase.RECORDING, RecognitionPhase.TRANSCRIBING)

    fun needsConsent(): Boolean = transition(RecognitionPhase.CHECKING, RecognitionPhase.CONSENT)

    fun error(): Boolean {
        if (phase == RecognitionPhase.REJECTED) return false
        return enter(RecognitionPhase.ERROR)
    }

    fun reject(): Boolean {
        if (phase == RecognitionPhase.REJECTED) return false
        return enter(RecognitionPhase.REJECTED)
    }

    /** True only once for a request, so duplicate or late callbacks can never deliver twice. */
    fun acceptResult(): Boolean {
        if (resultAccepted || !isActive) return false
        resultAccepted = true
        return true
    }

    fun reset() {
        resultAccepted = false
        enter(RecognitionPhase.IDLE)
    }

    private fun transition(from: RecognitionPhase, to: RecognitionPhase): Boolean =
        if (phase == from) enter(to) else false

    private fun enter(next: RecognitionPhase): Boolean {
        phase = next
        return true
    }
}

/** Holds the last visible live draft. A cleared draft stays frozen while transcribing. */
internal class RecognitionDraftBuffer {
    var text: String? = null
        private set

    /** Applies a streamed value for the current phase. Returns true when the visible text changed. */
    fun accept(value: String?, phase: RecognitionPhase): Boolean {
        val next = when (phase) {
            RecognitionPhase.CHECKING, RecognitionPhase.RECORDING -> value?.takeIf { it.isNotBlank() }
            RecognitionPhase.TRANSCRIBING -> value?.takeIf { it.isNotBlank() } ?: text
            else -> null
        }
        if (next == text) return false
        text = next
        return true
    }

    fun clear(): Boolean {
        if (text == null) return false
        text = null
        return true
    }
}

/**
 * Result payload for the caller's RESULT_OK intent. Empty recognizer results mean no speech
 * and are never delivered, so the caller never inserts a blank transcript.
 */
internal fun recognitionResultPayload(texts: List<String>?): ArrayList<String>? {
    if (texts.isNullOrEmpty()) return null
    return ArrayList(texts)
}
