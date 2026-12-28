package com.tyraen.voicekeyboard.local

/** The offer is passive. Only a verified download or an explicit Continue can start setup. */
internal class QuickStart(val revision: Long) {
    enum class Step { OFFER, MIC, ENABLE, SELECT, READY, CHANGED }

    // Don't reopen a dismissed picker or repeatedly retry a failed activation.
    private var promptPicker = false
    private var tryActivation = true

    fun start() {
        promptPicker = true
        tryActivation = true
    }

    fun next(
        currentRevision: Long, acceptedOffer: Boolean, installed: Boolean,
        disclosed: Boolean, mic: Boolean, enabled: Boolean, selected: Boolean
    ) = when {
        currentRevision < 0 || currentRevision != revision -> Step.CHANGED
        !acceptedOffer || !installed -> Step.OFFER
        !disclosed || !mic -> Step.MIC
        !enabled -> Step.ENABLE
        !selected -> Step.SELECT
        else -> Step.READY
    }

    fun takePrompt(step: Step): Boolean = when (step) {
        Step.SELECT -> promptPicker.also { promptPicker = false }
        Step.READY -> tryActivation.also { tryActivation = false }
        else -> false
    }
}
