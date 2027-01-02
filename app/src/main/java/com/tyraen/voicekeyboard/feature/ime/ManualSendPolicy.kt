package com.tyraen.voicekeyboard.feature.ime

import android.view.inputmethod.EditorInfo

internal object ManualSendPolicy {
    // The queue counts finalized reservations before the microphone returns to Ready.
    fun isBusy(capturing: Boolean, pendingCount: Int): Boolean = capturing || pendingCount > 0

    fun sends(enter: EditorField.Enter, imeOptions: Int): Boolean =
        enter is EditorField.Enter.Action &&
            (enter.id == EditorInfo.IME_ACTION_SEND ||
                imeOptions and EditorInfo.IME_MASK_ACTION == EditorInfo.IME_ACTION_SEND)

    fun enterDuringDictation(enter: EditorField.Enter, imeOptions: Int, inputType: Int): EditorField.Enter? {
        if (!sends(enter, imeOptions)) return enter
        return EditorField.Enter.NewLine.takeIf { EditorField.isMultiLine(inputType) }
    }
}
